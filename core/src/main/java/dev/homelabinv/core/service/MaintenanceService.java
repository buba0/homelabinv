package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import dev.homelabinv.core.util.Json;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Maintenance plans and logs (SPEC 8.3). */
public final class MaintenanceService {
  public static final List<String> ACTIONS =
      List.of(
          "firmware_update",
          "cleaning",
          "part_replaced",
          "battery_replaced",
          "repair",
          "inspection",
          "test",
          "other");

  /** A plan on one item or on a whole category. */
  public record Plan(
      UUID id,
      UUID itemId,
      String itemTag,
      UUID categoryId,
      String categoryName,
      String title,
      int intervalDays,
      LocalDate nextDue,
      int remindDays,
      boolean active,
      int version) {}

  /** One row of the due list: a plan expanded for one item. */
  public record Due(
      UUID planId,
      String title,
      UUID itemId,
      String assetTag,
      String itemName,
      LocalDate dueOn,
      int remindDays,
      int intervalDays) {}

  /** A part used: an item or consumable and how many. */
  public record Part(UUID itemId, BigDecimal qty) {}

  /** A log row. */
  public record Log(
      UUID id,
      UUID itemId,
      UUID planId,
      String planTitle,
      LocalDate performedOn,
      String action,
      String summary,
      BigDecimal cost,
      String currency,
      String partsJson,
      String notes) {}

  private final Database db;

  public MaintenanceService(Database db) {
    this.db = db;
  }

  static final String PLAN_SQL =
      "SELECT p.id, p.item_id, i.asset_tag, p.category_id, c.name, p.title, p.interval_days, p.next_due, p.remind_days_before, p.active, p.version"
          + " FROM maintenance_plans p LEFT JOIN items i ON i.id = p.item_id LEFT JOIN categories c ON c.id = p.category_id"
          + " WHERE p.deleted_at IS NULL ";

  static Plan mapPlan(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new Plan(
        UuidArgumentFactory.fromBytes(rs.getBytes(1)),
        UuidArgumentFactory.fromBytes(rs.getBytes(2)),
        rs.getString(3),
        UuidArgumentFactory.fromBytes(rs.getBytes(4)),
        rs.getString(5),
        rs.getString(6),
        rs.getInt(7),
        rs.getDate(8).toLocalDate(),
        rs.getInt(9),
        rs.getBoolean(10),
        rs.getInt(11));
  }

  public List<Plan> plans() {
    return db.jdbi()
        .withHandle(
            h -> h.createQuery(PLAN_SQL + "ORDER BY p.title").map((rs, c) -> mapPlan(rs)).list());
  }

  /** Plans that apply to an item: its own and its category's (incl. parent categories). */
  public List<Plan> plansFor(UUID itemId) {
    return db.jdbi()
        .withHandle(
            h -> {
              UUID cat =
                  h.createQuery("SELECT category_id FROM items WHERE id = :i")
                      .bind("i", itemId)
                      .mapTo(UUID.class)
                      .one();
              List<UUID> cats = categoryChain(h, cat);
              return h.createQuery(
                      PLAN_SQL
                          + "AND (p.item_id = :i OR p.category_id IN (<cats>)) ORDER BY p.next_due")
                  .bind("i", itemId)
                  .bindList("cats", cats)
                  .map((rs, c) -> mapPlan(rs))
                  .list();
            });
  }

  static List<UUID> categoryChain(Handle h, UUID cat) {
    List<UUID> out = new ArrayList<>();
    UUID c = cat;
    while (c != null && !out.contains(c)) {
      out.add(c);
      c =
          h.createQuery("SELECT parent_id FROM categories WHERE id = :c")
              .bind("c", c)
              .mapTo(UUID.class)
              .findOne()
              .orElse(null);
    }
    return out;
  }

  /** Creates or updates a plan. Exactly one of item / category. */
  public Plan save(Actor actor, Plan p) {
    Permissions.require(actor, Action.EDIT_MAINTENANCE);
    if ((p.itemId() == null) == (p.categoryId() == null)) {
      throw new ValidationException(
          "plan_target", "item_id", "A plan is for one item or one category.");
    }
    if (p.title() == null || p.title().isBlank()) {
      throw new ValidationException("title_required", "title", "Title is required.");
    }
    if (p.intervalDays() < 1) {
      throw new ValidationException(
          "interval_invalid", "interval_days", "Interval: at least 1 day.");
    }
    LocalDate next = p.nextDue() == null ? LocalDate.now().plusDays(p.intervalDays()) : p.nextDue();
    return db.tx(
        h -> {
          UUID id = p.id();
          Map<String, Object> ch = new LinkedHashMap<>();
          if (id == null) {
            id = Ids.newId();
            h.createUpdate(
                    "INSERT INTO maintenance_plans (id, item_id, category_id, title, interval_days, next_due, remind_days_before, active, created_by, updated_by)"
                        + " VALUES (:id, :i, :c, :t, :d, :n, :r, :a, :by, :by)")
                .bind("id", id)
                .bind("i", p.itemId())
                .bind("c", p.categoryId())
                .bind("t", p.title().trim())
                .bind("d", p.intervalDays())
                .bind("n", next)
                .bind("r", p.remindDays())
                .bind("a", p.active())
                .bind("by", actor.userId())
                .execute();
            ch.put("title", Arrays.asList(null, p.title().trim()));
            HistoryRecorder.record(h, actor, "maintenance_plan", id, "create", ch);
          } else {
            int n =
                h.createUpdate(
                        "UPDATE maintenance_plans SET title = :t, interval_days = :d, next_due = :n, remind_days_before = :r, active = :a,"
                            + " updated_by = :by, version = version + 1 WHERE id = :id AND version = :v AND deleted_at IS NULL")
                    .bind("id", id)
                    .bind("v", p.version())
                    .bind("t", p.title().trim())
                    .bind("d", p.intervalDays())
                    .bind("n", next)
                    .bind("r", p.remindDays())
                    .bind("a", p.active())
                    .bind("by", actor.userId())
                    .execute();
            if (n == 0) {
              throw new dev.homelabinv.core.error.StaleDataException(
                  "Someone else changed this plan. Reload and try again.");
            }
            ch.put("title", p.title());
            ch.put("interval_days", p.intervalDays());
            ch.put("active", p.active());
            HistoryRecorder.record(h, actor, "maintenance_plan", id, "update", ch);
          }
          UUID fid = id;
          return h.createQuery(PLAN_SQL + "AND p.id = :id")
              .bind("id", fid)
              .map((rs, c) -> mapPlan(rs))
              .one();
        });
  }

  public void delete(Actor actor, UUID planId) {
    Permissions.require(actor, Action.EDIT_MAINTENANCE);
    db.useTransaction(
        h -> {
          h.createUpdate(
                  "UPDATE maintenance_plans SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by WHERE id = :id")
              .bind("id", planId)
              .bind("by", actor.userId())
              .execute();
          HistoryRecorder.record(h, actor, "maintenance_plan", planId, "delete", Map.of());
        });
  }

  /**
   * SPEC 8.3 example plans, added as disabled templates on categories that exist (no migration
   * needed). Returns how many were added; existing titles are skipped.
   */
  public int addExamples(Actor actor) {
    Permissions.require(actor, Action.EDIT_MAINTENANCE);
    record Ex(String cat, String title, int days) {}
    List<Ex> ex =
        List.of(
            new Ex("UPS", "UPS: replace battery", 1095),
            new Ex("UPS", "UPS: self-test", 90),
            new Ex("Server", "Server: clean dust filters and fans", 180),
            new Ex("Server", "Server: check firmware", 90),
            new Ex("Network switch", "Switch: check firmware", 90),
            new Ex("NAS", "NAS: ZFS scrub check", 30),
            new Ex("Other", "Fire extinguisher (rack room): check", 365));
    CategoryService cats = new CategoryService(db);
    int added = 0;
    List<Plan> existing = plans();
    for (Ex e : ex) {
      Category c;
      try {
        c = cats.byName(e.cat());
      } catch (NotFoundException nf) {
        continue;
      }
      if (existing.stream().anyMatch(p -> p.title().equals(e.title()))) {
        continue;
      }
      save(
          actor,
          new Plan(
              null,
              null,
              null,
              c.id(),
              c.name(),
              e.title(),
              e.days(),
              LocalDate.now().plusDays(e.days()),
              7,
              false,
              0));
      added++;
    }
    return added;
  }

  /**
   * The due list (8.3): active plans expanded per item, due within {@code days} (overdue included).
   */
  public List<Due> due(int days) {
    return db.jdbi().withHandle(h -> due(h, LocalDate.now(), days));
  }

  public static List<Due> due(Handle h, LocalDate today, int days) {
    List<Due> out = new ArrayList<>();
    List<Plan> plans =
        h.createQuery(PLAN_SQL + "AND p.active = TRUE").map((rs, c) -> mapPlan(rs)).list();
    for (Plan p : plans) {
      if (p.itemId() != null) {
        var it =
            h.createQuery(
                    "SELECT asset_tag, name FROM items WHERE id = :i AND deleted_at IS NULL AND status NOT IN ('sold','disposed','lost','retired')")
                .bind("i", p.itemId())
                .map((rs, c) -> new String[] {rs.getString(1), rs.getString(2)})
                .findOne();
        if (it.isPresent() && !p.nextDue().isAfter(today.plusDays(days))) {
          out.add(
              new Due(
                  p.id(),
                  p.title(),
                  p.itemId(),
                  it.get()[0],
                  it.get()[1],
                  p.nextDue(),
                  p.remindDays(),
                  p.intervalDays()));
        }
        continue;
      }
      List<UUID> cats =
          CategoryService.withDescendants(
              h.createQuery(
                      "SELECT " + "id, name, parent_id FROM categories WHERE deleted_at IS NULL")
                  .map(
                      (rs, c) ->
                          new Category(
                              UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                              rs.getString(2),
                              UuidArgumentFactory.fromBytes(rs.getBytes(3)),
                              null,
                              null,
                              null,
                              false,
                              false,
                              null,
                              null,
                              0))
                  .list(),
              p.categoryId());
      var items =
          h.createQuery(
                  "SELECT i.id, i.asset_tag, i.name, (SELECT MAX(l.performed_on) FROM maintenance_logs l WHERE l.item_id = i.id AND l.plan_id = :p AND l.deleted_at IS NULL)"
                      + " FROM items i WHERE i.deleted_at IS NULL AND i.category_id IN (<cats>) AND i.status NOT IN ('sold','disposed','lost','retired','ordered')")
              .bind("p", p.id())
              .bindList("cats", cats)
              .map(
                  (rs, c) ->
                      new Object[] {
                        UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getDate(4)
                      })
              .list();
      for (Object[] r : items) {
        java.sql.Date last = (java.sql.Date) r[3];
        LocalDate dueOn =
            last == null ? p.nextDue() : last.toLocalDate().plusDays(p.intervalDays());
        if (!dueOn.isAfter(today.plusDays(days))) {
          out.add(
              new Due(
                  p.id(),
                  p.title(),
                  (UUID) r[0],
                  (String) r[1],
                  (String) r[2],
                  dueOn,
                  p.remindDays(),
                  p.intervalDays()));
        }
      }
    }
    out.sort(Comparator.comparing(Due::dueOn).thenComparing(Due::assetTag));
    return out;
  }

  /** "Log done": saves the log, books consumables used, moves the plan's next due date. */
  public Log log(
      Actor actor,
      UUID itemId,
      UUID planId,
      LocalDate performedOn,
      String action,
      String summary,
      BigDecimal cost,
      String currency,
      List<Part> parts,
      String notes) {
    Permissions.require(actor, Action.EDIT_MAINTENANCE);
    if (summary == null || summary.isBlank()) {
      throw new ValidationException("summary_required", "summary", "Summary is required.");
    }
    String act = action == null || action.isBlank() ? "other" : action;
    if (!ACTIONS.contains(act)) {
      throw new ValidationException(
          "action_invalid", "action", "Action: " + String.join(", ", ACTIONS) + ".");
    }
    LocalDate on = performedOn == null ? LocalDate.now() : performedOn;
    List<Part> ps = parts == null ? List.of() : parts;
    return db.tx(
        h -> {
          UUID id = Ids.newId();
          String cur =
              cost == null
                  ? null
                  : (currency != null
                      ? currency
                      : SettingsService.getString(
                          h, "currency", dev.homelabinv.core.service.LocalDefaults.currency()));
          List<Map<String, Object>> pj = new ArrayList<>();
          for (Part p : ps) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("item_id", p.itemId().toString());
            m.put("qty", p.qty());
            pj.add(m);
            boolean consumable =
                h.createQuery("SELECT is_consumable FROM items WHERE id = :i")
                    .bind("i", p.itemId())
                    .mapTo(Boolean.class)
                    .findOne()
                    .orElse(false);
            if (consumable) {
              StockService.move(
                  h, actor, p.itemId(), p.qty().negate(), "used", "maintenance: " + summary.trim());
            }
          }
          h.createUpdate(
                  "INSERT INTO maintenance_logs (id, item_id, plan_id, performed_on, action, summary, cost, currency, parts_used, notes, created_by, updated_by)"
                      + " VALUES (:id, :i, :p, :d, :a, :s, :c, :cur, CAST(:parts AS JSON), :n, :by, :by)")
              .bind("id", id)
              .bind("i", itemId)
              .bind("p", planId)
              .bind("d", on)
              .bind("a", act)
              .bind("s", summary.trim())
              .bind("c", cost)
              .bind("cur", cur)
              .bind("parts", Json.write(pj))
              .bind("n", notes)
              .bind("by", actor.userId())
              .execute();
          if (planId != null) {
            // item plans: next_due = performed_on + interval; category plans are per item, from the
            // logs
            h.createUpdate(
                    "UPDATE maintenance_plans SET next_due = DATE_ADD(:d, INTERVAL interval_days DAY), version = version + 1"
                        + " WHERE id = :p AND item_id IS NOT NULL")
                .bind("d", on)
                .bind("p", planId)
                .execute();
          }
          Map<String, Object> ch = new LinkedHashMap<>();
          ch.put("maintenance", summary.trim());
          ch.put("action", act);
          ch.put("performed_on", on.toString());
          if (cost != null) {
            ch.put("cost", cost.toPlainString() + " " + cur);
          }
          HistoryRecorder.record(h, actor, "item", itemId, "update", ch);
          return logs(h, itemId).stream().filter(l -> l.id().equals(id)).findFirst().orElseThrow();
        });
  }

  public List<Log> logs(UUID itemId) {
    return db.jdbi().withHandle(h -> logs(h, itemId));
  }

  static List<Log> logs(Handle h, UUID itemId) {
    return h.createQuery(
            "SELECT l.id, l.item_id, l.plan_id, p.title, l.performed_on, l.action, l.summary, l.cost, l.currency, CAST(l.parts_used AS CHAR), l.notes"
                + " FROM maintenance_logs l LEFT JOIN maintenance_plans p ON p.id = l.plan_id WHERE l.item_id = :i AND l.deleted_at IS NULL"
                + " ORDER BY l.performed_on DESC, l.id DESC")
        .bind("i", itemId)
        .map(
            (rs, c) ->
                new Log(
                    UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                    UuidArgumentFactory.fromBytes(rs.getBytes(2)),
                    UuidArgumentFactory.fromBytes(rs.getBytes(3)),
                    rs.getString(4),
                    rs.getDate(5).toLocalDate(),
                    rs.getString(6),
                    rs.getString(7),
                    rs.getBigDecimal(8),
                    rs.getString(9),
                    rs.getString(10),
                    rs.getString(11)))
        .list();
  }

  /** Sum of maintenance costs of an item (for the total cost of ownership). */
  public static BigDecimal costs(Handle h, UUID itemId) {
    BigDecimal b =
        h.createQuery(
                "SELECT SUM(cost) FROM maintenance_logs WHERE item_id = :i AND deleted_at IS NULL")
            .bind("i", itemId)
            .mapTo(BigDecimal.class)
            .findOne()
            .orElse(null);
    return b == null ? BigDecimal.ZERO : b;
  }
}
