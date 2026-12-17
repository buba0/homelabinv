package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.ConditionDef;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.ConditionDao;
import dev.homelabinv.core.repo.Ids;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jdbi.v3.core.Handle;

/**
 * Condition states (FIXES F-03): editors add and rename, admins delete unused ones or merge one
 * into another. The six seeded conditions can be renamed but not deleted or merged away, because
 * they back the older {@code item_condition} column until the contract migration.
 */
public final class ConditionService {
  private static final Pattern COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");

  private final Database db;

  public ConditionService(Database db) {
    this.db = db;
  }

  /** All conditions, in order; also refreshes the process-wide label cache. */
  public List<ConditionDef> list() {
    List<ConditionDef> all = db.jdbi().withExtension(ConditionDao.class, ConditionDao::list);
    ConditionDef.catalog(all);
    return all;
  }

  /** The condition a typed code or label stands for; unknown or inactive ones are refused. */
  public static Condition resolve(Handle h, Object raw, String field) {
    if (raw == null) {
      return defaultCondition(h);
    }
    String typed = raw instanceof Condition c ? c.code() : raw.toString();
    String code = Condition.slug(typed);
    for (ConditionDef d : h.attach(ConditionDao.class).list()) {
      if (d.code().equals(code) || Condition.slug(d.label()).equals(code)) {
        return d.condition();
      }
    }
    throw new ValidationException(
        "condition_invalid", field, "Unknown condition '" + typed + "' (" + codes(h) + ")");
  }

  public static Condition defaultCondition(Handle h) {
    return h.attach(ConditionDao.class).list().stream()
        .filter(ConditionDef::isDefault)
        .findFirst()
        .map(ConditionDef::condition)
        .orElse(Condition.GOOD);
  }

  public static boolean faulty(Handle h, Condition c) {
    return c != null
        && h.attach(ConditionDao.class).byCode(c.code()).map(ConditionDef::faulty).orElse(false);
  }

  /** Active condition codes, for choice lists. */
  public static List<String> activeCodes(Handle h) {
    return h.attach(ConditionDao.class).list().stream()
        .filter(ConditionDef::active)
        .map(ConditionDef::code)
        .toList();
  }

  private static String codes(Handle h) {
    return String.join(", ", activeCodes(h));
  }

  /** Adds a condition (editors). Its legacy code follows "counts as faulty" and never changes. */
  public ConditionDef create(
      Actor actor, String label, String color, boolean faulty, boolean isDefault) {
    Permissions.require(actor, Action.ADD_CUSTOM_FIELDS);
    return db.tx(
        h -> {
          String l = label(label);
          String code = Condition.slug(l);
          ConditionDao dao = h.attach(ConditionDao.class);
          if (code.isEmpty() || code.length() > 40) {
            throw new ValidationException("condition_label_invalid", "label", "Use letters.");
          }
          if (dao.list().stream()
              .anyMatch(d -> d.code().equals(code) || d.label().equalsIgnoreCase(l))) {
            throw new ValidationException(
                "condition_taken", "label", "There is a condition " + l + " already.");
          }
          UUID id = Ids.newId();
          int sort = dao.list().stream().mapToInt(ConditionDef::sortOrder).max().orElse(0) + 10;
          dao.insert(
              id, code, l, color(color), sort, faulty, false, true, faulty ? "faulty" : "good");
          if (isDefault) {
            dao.makeDefault(id);
          }
          HistoryRecorder.record(h, actor, "condition", id, "create", Map.of("label", l));
          return dao.byId(id).orElseThrow();
        });
  }

  /** Renames, recolours, reorders; sets counts-as-faulty, default and active (editors). */
  public ConditionDef update(Actor actor, ConditionDef c) {
    Permissions.require(actor, Action.ADD_CUSTOM_FIELDS);
    return db.tx(
        h -> {
          ConditionDao dao = h.attach(ConditionDao.class);
          ConditionDef old =
              dao.byId(c.id()).orElseThrow(() -> new NotFoundException("No condition"));
          String l = label(c.label());
          if (dao.list().stream()
              .anyMatch(d -> !d.id().equals(c.id()) && d.label().equalsIgnoreCase(l))) {
            throw new ValidationException(
                "condition_taken", "label", "There is a condition " + l + " already.");
          }
          if (old.isDefault() && !c.active()) {
            throw new ValidationException(
                "condition_default_inactive", "active", "The default condition stays active.");
          }
          dao.update(c.id(), l, color(c.color()), c.sortOrder(), c.faulty(), c.active());
          if (c.isDefault() && !old.isDefault()) {
            dao.makeDefault(c.id());
          }
          HistoryRecorder.record(
              h,
              actor,
              "condition",
              c.id(),
              "update",
              HistoryRecorder.diff(
                  "label",
                  old.label(),
                  l,
                  "color",
                  old.color(),
                  c.color(),
                  "counts_as_faulty",
                  old.faulty(),
                  c.faulty(),
                  "active",
                  old.active(),
                  c.active()));
          return dao.byId(c.id()).orElseThrow();
        });
  }

  /** Deletes an unused, non-seeded condition (admins). */
  public void delete(Actor actor, UUID id) {
    Permissions.require(actor, Action.MANAGE_CATEGORIES);
    db.useTransaction(
        h -> {
          ConditionDao dao = h.attach(ConditionDao.class);
          ConditionDef c = dao.byId(id).orElseThrow(() -> new NotFoundException("No condition"));
          guardSeeded(c, "deleted");
          int n = dao.useCount(id, c.code());
          if (n > 0) {
            throw new ValidationException(
                "condition_in_use",
                "condition",
                c.label() + " is used by " + n + " item(s) or loan(s). Merge it instead.");
          }
          if (c.isDefault()) {
            throw new ValidationException(
                "condition_default", "condition", "Pick another default condition first.");
          }
          dao.delete(id);
          HistoryRecorder.record(h, actor, "condition", id, "delete", Map.of("label", c.label()));
        });
  }

  /** Moves every item and loan from {@code from} to {@code into}, then deletes {@code from}. */
  public int merge(Actor actor, UUID from, UUID into) {
    Permissions.require(actor, Action.MANAGE_CATEGORIES);
    return db.tx(
        h -> {
          ConditionDao dao = h.attach(ConditionDao.class);
          ConditionDef a = dao.byId(from).orElseThrow(() -> new NotFoundException("No condition"));
          ConditionDef b = dao.byId(into).orElseThrow(() -> new NotFoundException("No condition"));
          guardSeeded(a, "merged away");
          if (a.id().equals(b.id())) {
            throw new ValidationException("condition_merge_self", "condition", "Pick another.");
          }
          String eff = ConditionDao.effective("i.condition_id", "i.item_condition");
          int moved =
              h.createUpdate(
                      "UPDATE items i SET i.condition_id = :to, i.item_condition = :legacy"
                          + " WHERE "
                          + eff
                          + " = :code")
                  .bind("to", b.id())
                  .bind("legacy", b.legacyCode())
                  .bind("code", a.code())
                  .execute();
          h.createUpdate(
                  "UPDATE loans SET condition_out_id = :to, condition_out = :legacy"
                      + " WHERE condition_out_id = :from")
              .bind("to", b.id())
              .bind("legacy", b.legacyCode())
              .bind("from", a.id())
              .execute();
          h.createUpdate(
                  "UPDATE loans SET condition_in_id = :to, condition_in = :legacy"
                      + " WHERE condition_in_id = :from")
              .bind("to", b.id())
              .bind("legacy", b.legacyCode())
              .bind("from", a.id())
              .execute();
          if (a.isDefault()) {
            dao.makeDefault(b.id());
          }
          dao.delete(a.id());
          HistoryRecorder.record(
              h,
              actor,
              "condition",
              a.id(),
              "merge",
              Map.of("from", a.label(), "into", b.label(), "items", moved));
          return moved;
        });
  }

  private static void guardSeeded(ConditionDef c, String what) {
    if (c.seeded()) {
      throw new ValidationException(
          "condition_seeded",
          "condition",
          c.label() + " is built in and can't be " + what + " (it can be renamed or hidden).");
    }
  }

  private static String label(String s) {
    String l = s == null ? "" : s.trim();
    if (l.isEmpty() || l.length() > 60) {
      throw new ValidationException("condition_label_invalid", "label", "Label: 1–60 characters.");
    }
    return l;
  }

  private static String color(String s) {
    String c = s == null || s.isBlank() ? "#6b7280" : s.trim();
    if (!COLOR.matcher(c).matches()) {
      throw new ValidationException("color_invalid", "color", "Colour: #rrggbb.");
    }
    return c;
  }
}
