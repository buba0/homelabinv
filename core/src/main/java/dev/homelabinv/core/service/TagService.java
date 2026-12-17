package dev.homelabinv.core.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.repo.LabelTemplateDao;
import dev.homelabinv.core.repo.LocationDao;
import dev.homelabinv.core.repo.SequenceDao;
import dev.homelabinv.core.repo.TagHistoryDao;
import dev.homelabinv.core.repo.TagPoolDao;
import dev.homelabinv.core.util.AssetTags;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;

/**
 * Reassigning printed labels (LABEL-REASSIGN.md): the state of a code, the plan and the transaction
 * for move, swap, claim_existing, adopt and reuse, undo, code history and label state.
 *
 * <p>The code on the sticker moves; everything else stays with its item. Every change of owner is
 * one transaction and is written to {@code asset_tag_history}.
 */
public final class TagService {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration UNDO_WINDOW = Duration.ofHours(24);

  /** Whether a device's sticker matches its code (2.3). */
  public enum LabelState {
    NONE,
    PRINTED,
    OUTDATED;

    public String db() {
      return name().toLowerCase(Locale.ROOT);
    }

    public static LabelState fromDb(String s) {
      return s == null ? NONE : valueOf(s.toUpperCase(Locale.ROOT));
    }
  }

  /** What a code is right now (7.1). */
  public sealed interface CodeState {
    String code();
  }

  /** An item has the code. {@code deleted}: soft-deleted (still restorable). */
  public record Owned(String code, Item item, boolean deleted) implements CodeState {
    /** Active = any status except sold, disposed, lost, and not deleted. */
    public boolean active() {
      return !deleted && !item.archived();
    }
  }

  /** A pre-printed blank tag nobody has claimed. */
  public record Unclaimed(String code, TagPoolDao.Entry entry, String returnedFrom)
      implements CodeState {}

  /**
   * Its owner gave it up in a reassignment. {@code lastOwner}: the last owner's history row; {@code
   * lastOwnerCodeNow}: that item's current code (null when purged).
   */
  public record Retired(
      String code, Instant retiredAt, TagHistoryDao.Row lastOwner, String lastOwnerCodeNow)
      implements CodeState {}

  /** A pool tag marked as thrown away. */
  public record Voided(String code, Instant voidedAt) implements CodeState {}

  /** HomelabInv format, but no item, pool row or history ever had it. */
  public record NeverIssued(String code) implements CodeState {}

  /**
   * Not an item label: a location code, a connection label, a serial number or MAC, or nothing
   * known. {@code kind}: location, connection, serial, unknown. {@code match}: the item a serial
   * belongs to.
   */
  public record NotAnItemCode(String code, String kind, String message, Item match)
      implements CodeState {}

  /** Label state of one item (2.3). */
  public record LabelInfo(
      UUID itemId, LabelState state, UUID templateId, String templateName, Instant printedAt) {}

  /** What a reassignment did. */
  public record ReassignResult(UUID reassignmentId, ReassignPlan plan, Item from, Item to) {}

  /** What an undo did. {@code createdItem}: B, when the reassignment created it (9.1). */
  public record UndoResult(UUID reassignmentId, List<Item> items, Item createdItem) {}

  private final Database db;

  public TagService(Database db) {
    this.db = db;
  }

  // ==================================================================== state of a code

  /** What {@code raw} is now (7.1 order; non-tag text is classified as location, cable, serial). */
  public CodeState stateOf(String raw) {
    return db.jdbi().withHandle(h -> stateOf(h, raw));
  }

  public static CodeState stateOf(Handle h, String raw) {
    String text = raw == null ? "" : raw.strip();
    Optional<String> tag = AssetTags.normalise(text, ItemService.tagDigits(h));
    if (tag.isEmpty()) {
      return classifyOther(h, text);
    }
    String code = tag.get();
    // 1: an item (deleted included)
    Optional<UUID> ownerId =
        h.createQuery("SELECT id FROM items WHERE asset_tag = :t")
            .bind("t", code)
            .mapTo(UUID.class)
            .findOne();
    if (ownerId.isPresent()) {
      Item it = new ItemDao(h).findAnyById(ownerId.get()).orElseThrow();
      return new Owned(code, it, it.deletedAt() != null);
    }
    Optional<TagPoolDao.Entry> pool = h.attach(TagPoolDao.class).find(code);
    if (pool.isPresent()) {
      TagPoolDao.Entry e = pool.get();
      Map<String, Object> extra = poolExtra(h, code);
      if (!e.voided() && e.claimedItemId() == null) {
        return new Unclaimed(code, e, (String) extra.get("returned_from_name"));
      }
      if (e.voided() && "retired".equals(extra.get("voided_reason"))) {
        return retired(h, code, (Instant) extra.get("voided_at"));
      }
      if (e.voided()) {
        return new Voided(code, (Instant) extra.get("voided_at"));
      }
    }
    if (TagHistoryDao.hasHistory(h, code)) {
      return retired(h, code, null);
    }
    // a location whose code happens to look like a tag
    if (h.attach(LocationDao.class).findByCode(text).isPresent()) {
      return classifyOther(h, text);
    }
    return new NeverIssued(code);
  }

  private static Retired retired(Handle h, String code, Instant voidedAt) {
    Optional<TagHistoryDao.Row> last = TagHistoryDao.lastClosed(h, code);
    String now =
        last.flatMap(r -> new ItemDao(h).findAnyById(r.itemId())).map(Item::assetTag).orElse(null);
    Instant when = last.map(TagHistoryDao.Row::unassignedAt).orElse(voidedAt);
    return new Retired(code, when, last.orElse(null), now);
  }

  private static CodeState classifyOther(Handle h, String text) {
    if (text.isEmpty()) {
      return new NotAnItemCode(text, "unknown", "Not a HomelabInv label.", null);
    }
    if (h.attach(LocationDao.class).findByCode(text).isPresent()) {
      return new NotAnItemCode(
          text,
          "location",
          "Location labels follow their location. To use this label elsewhere, move or rename the"
              + " location.",
          null);
    }
    if (text.toUpperCase(Locale.ROOT).matches("^C:[0-9A-F]{8}$")) {
      return new NotAnItemCode(
          text,
          "connection",
          "Cable labels belong to a connection. Print a new one for the new connection.",
          null);
    }
    try {
      Optional<Item> it = ItemService.find(h, text);
      if (it.isPresent()) {
        Item i = it.get();
        return new NotAnItemCode(
            text,
            "serial",
            "That's the serial number of "
                + i.name()
                + ", not a HomelabInv label. Scan the label, or pick "
                + i.name()
                + " and use Reassign Label from its menu.",
            i);
      }
    } catch (ConflictException e) {
      return new NotAnItemCode(
          text, "serial", "That serial number is on several items. Scan the label.", null);
    }
    return new NotAnItemCode(text, "unknown", "Not a HomelabInv label.", null);
  }

  private static Map<String, Object> poolExtra(Handle h, String code) {
    return h.createQuery(
            "SELECT p.voided_reason, p.voided_at, p.template_id, p.returned_at,"
                + " i.name AS returned_from_name FROM tag_pool p"
                + " LEFT JOIN items i ON i.id = p.returned_from_item_id WHERE p.asset_tag = :t")
        .bind("t", code)
        .map(
            (rs, ctx) -> {
              Map<String, Object> m = new HashMap<>();
              m.put("voided_reason", rs.getString("voided_reason"));
              java.sql.Timestamp v = rs.getTimestamp("voided_at");
              m.put("voided_at", v == null ? null : v.toInstant());
              byte[] tpl = rs.getBytes("template_id");
              m.put(
                  "template_id",
                  tpl == null
                      ? null
                      : dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(tpl));
              m.put("returned_from_name", rs.getString("returned_from_name"));
              return m;
            })
        .findOne()
        .orElse(new HashMap<>());
  }

  // ==================================================================== plan and run

  /** The plan for {@code req}, without changing anything (the transaction is rolled back). */
  public ReassignPlan plan(Actor actor, ReassignRequest req) {
    return db.jdbi()
        .inTransaction(
            TransactionIsolationLevel.READ_COMMITTED,
            h -> {
              try {
                return new Run(h, actor, req, true).execute().plan;
              } finally {
                h.rollback();
              }
            });
  }

  /** Runs {@code req} in one transaction (7.3). */
  public ReassignResult reassign(Actor actor, ReassignRequest req) {
    return db.tx(
        h -> {
          Run r = new Run(h, actor, req, false).execute();
          ItemDao d = new ItemDao(h);
          Item from = r.a == null ? null : d.findAnyById(r.a.id()).orElse(null);
          Item to = d.findAnyById(r.bId).orElse(null);
          return new ReassignResult(r.rid, r.plan, from, to);
        });
  }

  /** One reassignment, dry or real. */
  private final class Run {
    final Handle h;
    final Actor actor;
    final ReassignRequest req;
    final boolean dry;
    final UUID rid = Ids.newId();
    ReassignPlan plan;
    Item a;
    UUID bId;

    // plan fields
    String mode;
    String code;
    CodeState state;
    Item b;
    boolean bNew;
    String aNewCode;
    String bOldCode;
    String fate;
    LabelState bLabel;
    LabelState aLabel;
    boolean movedFits;
    Boolean otherFits;
    String poolNote;
    final List<String> lines = new ArrayList<>();
    final List<ReassignPlan.Warning> warnings = new ArrayList<>();
    final List<String> todo = new ArrayList<>();
    final List<ReassignPlan.Print> prints = new ArrayList<>();
    final List<UUID> cancelled = new ArrayList<>();
    final List<ReassignPlan.SavedViewMention> views = new ArrayList<>();

    Run(Handle h, Actor actor, ReassignRequest req, boolean dry) {
      this.h = h;
      this.actor = actor;
      this.req = req;
      this.dry = dry;
    }

    /** Stops: a refused plan in a dry run, an exception in a real one. */
    private final class Refused extends RuntimeException {
      private static final long serialVersionUID = 1L;
      final transient ReassignPlan.Refusal refusal;

      Refused(ReassignPlan.Refusal r) {
        super(r.message(), null, false, false);
        this.refusal = r;
      }
    }

    private void refuse(String c, String step, String message, ReassignRequest.Override option) {
      throw new Refused(new ReassignPlan.Refusal(c, step, message, option));
    }

    Run execute() {
      try {
        doRun();
        plan = build(null);
      } catch (Refused r) {
        if (!dry) {
          throw new ValidationException(r.refusal.code(), r.refusal.step(), r.refusal.message());
        }
        plan = build(r.refusal);
      }
      return this;
    }

    ReassignPlan build(ReassignPlan.Refusal refusal) {
      return new ReassignPlan(
          mode,
          code,
          state,
          a,
          bNew ? null : b,
          bNew,
          aNewCode,
          bOldCode,
          fate,
          bLabel,
          aLabel,
          movedFits,
          otherFits,
          poolNote,
          List.copyOf(lines),
          List.copyOf(warnings),
          List.copyOf(todo),
          List.copyOf(prints),
          refusal,
          List.copyOf(cancelled),
          List.copyOf(views));
    }

    private boolean admin() {
      return Permissions.allowed(actor.role(), Action.ADMIN_LABELS);
    }

    private void doRun() {
      state = stateOf(h, req.code());
      code = state.code();
      boolean isAdmin = admin();
      ItemDao items = new ItemDao(h);

      // ---- B (3.2)
      if (req.toItemId() != null) {
        b =
            items
                .findAnyById(req.toItemId())
                .orElseThrow(() -> new NotFoundException("No item " + req.toItemId()));
        bId = b.id();
      } else if (req.newItem() != null) {
        bNew = true;
      }

      // ---- the scanned code (3.1) decides the mode
      ReassignRequest.Override ov = req.override();
      switch (state) {
        case Owned o -> {
          a = o.item();
          if (b != null && b.id().equals(a.id())) {
            refuse("same_item", "target", "This label already belongs to " + a.name() + ".", null);
          }
          boolean swap = req.oldOwner() == ReassignRequest.OldOwner.SWAP;
          if (swap && !o.active()) {
            refuse(
                "swap_needs_active",
                "details",
                a.name()
                    + " is "
                    + statusWord(a)
                    + ". Swapping needs two active items; use Reassign Label instead.",
                null);
          }
          if (swap && bNew) {
            refuse("swap_needs_item", "target", "A swap needs an existing item.", null);
          }
          mode = swap ? "swap" : "move";
        }
        case Unclaimed u -> {
          if (bNew) {
            refuse(
                "use_claim_tag",
                "target",
                code
                    + " is a blank tag. Use it for the new item with Add Item (the code is filled"
                    + " in).",
                null);
          }
          mode = "claim_existing";
        }
        case Voided v -> {
          if (ov == ReassignRequest.Override.BRING_BACK && isAdmin) {
            mode = "claim_existing";
          } else {
            refuse(
                "voided",
                "label",
                "This blank label was marked as thrown away"
                    + (v.voidedAt() == null ? "" : " on " + date(v.voidedAt()))
                    + ".",
                ReassignRequest.Override.BRING_BACK);
          }
        }
        case Retired r -> {
          if (ov == ReassignRequest.Override.REUSE && isAdmin) {
            mode = "reuse";
          } else {
            refuse("retired", "label", retiredText(r), ReassignRequest.Override.REUSE);
          }
        }
        case NeverIssued n -> {
          if (ov == ReassignRequest.Override.ADOPT && isAdmin) {
            mode = "adopt";
          } else {
            refuse(
                "never_issued",
                "label",
                "This code was never issued by HomelabInv.",
                ReassignRequest.Override.ADOPT);
          }
        }
        case NotAnItemCode x -> refuse("not_a_label", "label", x.message(), null);
      }

      if (b == null && !bNew) {
        refuse("target_required", "target", "Choose who gets this label.", null);
      }
      if (b != null) {
        if (b.deletedAt() != null) {
          refuse("target_deleted", "target", "Restore " + b.name() + " first.", null);
        }
        if (b.archived()) {
          refuse(
              "target_archived",
              "target",
              b.name()
                  + " is marked as "
                  + statusWord(b)
                  + ". Change its status first if it's back.",
              null);
        }
      }
      if (!Permissions.allowed(actor.role(), Action.REASSIGN_LABELS)) {
        refuse(
            "permission",
            "details",
            "Your role (" + actor.role().db() + ") can't reassign labels; it needs editor.",
            null);
      }

      // ---- versions the user saw
      if (a != null && req.fromVersion() != null && a.version() != req.fromVersion()) {
        throw new ConflictException(
            a.name() + " was changed by someone else. Reload and try again.");
      }
      if (b != null && req.toVersion() != null && b.version() != req.toVersion()) {
        throw new ConflictException(
            b.name() + " was changed by someone else. Reload and try again.");
      }

      // ---- 1. lock: sequence, items by id, pool rows
      boolean needsSequence = "move".equals(mode) || "adopt".equals(mode);
      long seqBefore = 0;
      if (needsSequence) {
        seqBefore = h.attach(SequenceDao.class).lockNext("asset_tag");
      }
      List<UUID> ids = new ArrayList<>();
      if (a != null) {
        ids.add(a.id());
      }
      if (b != null) {
        ids.add(b.id());
      }
      Map<UUID, Map<String, Object>> locked = lockItems(ids);
      if (a != null) {
        Map<String, Object> row = locked.get(a.id());
        if (row == null || !code.equals(row.get("asset_tag"))) {
          throw new ConflictException(code + " changed owner meanwhile. Reload and try again.");
        }
        if (((Number) row.get("version")).intValue() != a.version()) {
          throw new ConflictException(a.name() + " was changed meanwhile. Reload and try again.");
        }
      }
      if (b != null) {
        Map<String, Object> row = locked.get(b.id());
        if (row == null || ((Number) row.get("version")).intValue() != b.version()) {
          throw new ConflictException(b.name() + " was changed meanwhile. Reload and try again.");
        }
        bOldCode = b.assetTag();
      }
      List<String> poolCodes = new ArrayList<>(List.of(code));
      if (bOldCode != null) {
        poolCodes.add(bOldCode);
      }
      Map<String, Map<String, Object>> poolBefore = lockPool(poolCodes);
      // the state is still what was planned
      CodeState again = stateOf(h, req.code());
      if (!sameKind(state, again)) {
        throw new ConflictException(code + " changed meanwhile. Reload and try again.");
      }

      // old programs create items without history: repair before checking (7.1)
      if (a != null) {
        TagHistoryDao.openIfMissing(h, a.assetTag(), a.id(), a.name(), "created", null);
      }
      if (b != null) {
        TagHistoryDao.openIfMissing(h, b.assetTag(), b.id(), b.name(), "created", null);
      }

      // ---- label facts and fit (3.5)
      Map<String, Object> aLab = a == null ? null : locked.get(a.id());
      Map<String, Object> bLab = b == null ? null : locked.get(b.id());
      UUID movedTpl = null;
      Instant movedPrinted = null;
      boolean movedKnown = false;
      switch (mode) {
        case "move", "swap" -> {
          movedTpl = (UUID) aLab.get("label_template_id");
          movedPrinted = (Instant) aLab.get("label_printed_at");
          movedKnown = movedTpl != null;
          movedFits = movedKnown && fits(h, movedTpl);
        }
        case "claim_existing" -> {
          Map<String, Object> p = poolBefore.get(code);
          movedTpl = p == null ? null : (UUID) p.get("template_id");
          boolean fromBatch = p != null && p.get("batch_id") != null;
          // a batch tag is a blank-tag sticker by definition (DECISIONS.md)
          movedFits = movedTpl != null ? fits(h, movedTpl) : fromBatch;
          movedPrinted = p == null ? null : (Instant) p.get("printed_at");
        }
        default -> movedFits = false; // adopt, reuse: printed outside the app or unknown
      }
      bLabel = movedFits ? LabelState.PRINTED : LabelState.OUTDATED;
      UUID bOldTpl = bLab == null ? null : (UUID) bLab.get("label_template_id");
      if ("swap".equals(mode)) {
        otherFits = bOldTpl != null && fits(h, bOldTpl);
        aLabel = otherFits ? LabelState.PRINTED : LabelState.OUTDATED;
      } else if (a != null) {
        aLabel = LabelState.NONE;
      }
      boolean aActive = state instanceof Owned o && o.active();

      // ---- B's old code fate (3.4)
      if (b != null) {
        fate =
            "swap".equals(mode)
                ? "swapped"
                : req.oldCodeFate() == ReassignRequest.OldCodeFate.POOL ? "pool" : "retired";
        if (bOldTpl == null || !fits(h, bOldTpl)) {
          poolNote =
              "This label also shows "
                  + b.name()
                  + "'s name and other details. As a blank tag it would show the wrong details.";
        }
      }

      // ---- warnings (3.1, 3.5, 6.2)
      if (a != null && a.status() == Status.SOLD) {
        warnings.add(
            new ReassignPlan.Warning(
                "sold",
                code
                    + " was sold with "
                    + a.name()
                    + (a.soldDate() == null ? "" : " on " + a.soldDate())
                    + ". If the label is still on that device, two devices now carry this code.",
                true));
      }
      if (("move".equals(mode) || "swap".equals(mode)) && a != null) {
        int copies = lastCopies(a.id());
        if (copies > 1) {
          warnings.add(
              new ReassignPlan.Warning(
                  "copies",
                  copies
                      + " copies of this label were printed. Make sure the other one isn't on"
                      + " another device.",
                  false));
        }
      }
      if ("pool".equals(fate) && poolNote != null) {
        warnings.add(new ReassignPlan.Warning("pool_details", poolNote, false));
      }
      for (String p : printingNow(ids)) {
        warnings.add(new ReassignPlan.Warning("printing_now", p, false));
      }

      // ---- 3. A's new code
      if ("move".equals(mode)) {
        aNewCode = ItemService.nextTag(h, prefixFor(h, a));
      }

      // ---- 4.–7. change everything (rolled back in a dry run)
      String temp = "~" + rid.toString().replace("-", "").substring(0, 12);
      Map<String, Object> before = snapshot(locked, poolBefore);
      switch (mode) {
        case "move" -> {
          setCode(a, aNewCode, LabelState.NONE, null, null);
          releasePool(bOldCode, poolBefore);
          if (bNew) {
            closeHistory(code, "reassigned");
            bId = createNew(code);
            b = null;
          } else {
            closeHistory(code, "reassigned");
            setCode(b, code, bLabel, movedTpl, movedPrinted);
          }
          movePoolClaim(code, bId, poolBefore);
          TagHistoryDao.insertOpen(h, aNewCode, a.id(), a.name(), "new_code", rid);
          if (!bNew) {
            TagHistoryDao.insertOpen(h, code, bId, b.name(), "reassigned", rid);
          }
          fateOfOld(poolBefore, bOldTpl);
        }
        case "swap" -> {
          releasePool(code, poolBefore);
          releasePool(bOldCode, poolBefore);
          setCode(a, temp, LabelState.NONE, null, null);
          setCode(b, code, bLabel, movedTpl, movedPrinted);
          setCode(
              a,
              bOldCode,
              aLabel,
              bOldTpl,
              bLab == null ? null : (Instant) bLab.get("label_printed_at"));
          if (poolBefore.containsKey(code)) {
            claimPool(code, b.id());
          }
          if (poolBefore.containsKey(bOldCode)) {
            claimPool(bOldCode, a.id());
          }
          closeHistory(code, "swapped");
          closeHistory(bOldCode, "swapped");
          TagHistoryDao.insertOpen(h, code, b.id(), b.name(), "swapped", rid);
          TagHistoryDao.insertOpen(h, bOldCode, a.id(), a.name(), "swapped", rid);
          aNewCode = bOldCode;
        }
        default -> { // claim_existing, adopt, reuse
          if ("claim_existing".equals(mode) && state instanceof Voided) {
            h.createUpdate(
                    "UPDATE tag_pool SET voided = FALSE, voided_at = NULL, voided_reason = NULL"
                        + " WHERE asset_tag = :t")
                .bind("t", code)
                .execute();
          }
          if ("reuse".equals(mode) && poolBefore.containsKey(code)) {
            // a retired pool row: it is owned again, not a blank tag
            h.createUpdate(
                    "UPDATE tag_pool SET voided = FALSE, voided_at = NULL, voided_reason = NULL"
                        + " WHERE asset_tag = :t")
                .bind("t", code)
                .execute();
          }
          if ("adopt".equals(mode)) {
            long n = AssetTags.number(code);
            if (n >= seqBefore) {
              h.attach(SequenceDao.class).set("asset_tag", n + 1);
            }
          }
          if (b != null) {
            releasePool(bOldCode, poolBefore);
            setCode(b, code, bLabel, movedTpl, movedPrinted);
          } else {
            bId = createNew(code);
          }
          if (poolBefore.containsKey(code)) {
            claimPool(code, bId);
          }
          String how =
              switch (mode) {
                case "adopt" -> "adopted";
                case "reuse" -> "reused";
                default -> "claimed_existing";
              };
          if (b != null) {
            TagHistoryDao.insertOpen(h, code, bId, b.name(), how, rid);
            fateOfOld(poolBefore, bOldTpl);
          } else {
            h.createUpdate(
                    "UPDATE asset_tag_history SET how_assigned = :how, reassignment_id = :r"
                        + " WHERE open_tag = :t")
                .bind("how", how)
                .bind("r", rid)
                .bind("t", code)
                .execute();
          }
        }
      }
      if (bNew) {
        h.createUpdate(
                "UPDATE asset_tag_history SET how_assigned = :how, reassignment_id = :r"
                    + " WHERE open_tag = :t AND how_assigned IN ('created','claimed')")
            .bind("how", "reassigned")
            .bind("r", rid)
            .bind("t", code)
            .execute();
        setLabel(bId, bLabel, movedTpl, movedPrinted);
      }

      // queued print jobs for A or B can't print the old details (6.2)
      List<UUID> involved = new ArrayList<>();
      if (a != null) {
        involved.add(a.id());
      }
      if (bId != null && !bNew) {
        involved.add(bId);
      }
      cancelled.addAll(cancelQueued(involved));
      savedViews();

      // the reassignment row, history events
      Map<String, Object> after = new LinkedHashMap<>();
      ItemDao d = new ItemDao(h);
      if (a != null) {
        after.put(a.id().toString(), d.findAnyById(a.id()).map(Item::assetTag).orElse(null));
      }
      if (bId != null) {
        after.put(bId.toString(), d.findAnyById(bId).map(Item::assetTag).orElse(null));
      }
      before.put("after", after);
      before.put("seq_code", "move".equals(mode) ? aNewCode : null);
      before.put("created_item", bNew && bId != null ? bId.toString() : null);
      String beforeJson;
      try {
        beforeJson = JSON.writeValueAsString(before);
      } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
        throw new IllegalStateException(e);
      }
      TagHistoryDao.insertReassignment(
          h,
          new TagHistoryDao.Reassignment(
              rid,
              mode,
              code,
              a == null ? null : a.id(),
              aNewCode,
              bId,
              bOldCode,
              fate,
              bNew,
              req.reason(),
              actor.userId(),
              null,
              actor.source() == null ? "system" : actor.source().db(),
              null,
              null,
              null,
              beforeJson),
          actor.host());
      Item bNow = bId == null ? null : d.findAnyById(bId).orElse(null);
      if (a != null) {
        Map<String, Object> ch = new LinkedHashMap<>();
        ch.put("asset_tag", java.util.Arrays.asList(code, aNewCode));
        common(ch);
        HistoryRecorder.record(h, actor, rid, "item", a.id(), "code_reassigned", ch);
      }
      if (bNow != null) {
        Map<String, Object> ch = new LinkedHashMap<>();
        ch.put("asset_tag", java.util.Arrays.asList(bOldCode, code));
        common(ch);
        HistoryRecorder.record(h, actor, rid, "item", bNow.id(), "code_reassigned", ch);
      }
      checkInvariants(a == null ? null : a.id(), bId);

      // ---- summary, to do, prints (4.3, 4.4)
      describe(bNow, aActive);
      if (!dry && plannedNeedsAck() && !req.acceptWarnings()) {
        throw new ValidationException(
            "accept_warnings", "details", "Confirm the warning first: " + warnings.get(0).text());
      }
    }

    private boolean plannedNeedsAck() {
      return warnings.stream().anyMatch(ReassignPlan.Warning::needsAck);
    }

    private void common(Map<String, Object> ch) {
      ch.put("code", code);
      ch.put("mode", mode);
      if (fate != null) {
        ch.put("old_code_fate", fate);
      }
      if (req.reason() != null) {
        ch.put("reason", req.reason());
      }
      ch.put("reassignment_id", rid.toString());
    }

    private UUID createNew(String tag) {
      Map<String, Object> f = new LinkedHashMap<>(req.newItem().fields());
      f.put("asset_tag", tag);
      ItemService.REASSIGNING.set(true);
      try {
        Item made =
            new ItemService(db).createIn(h, actor, f, req.newItem().custom(), req.newItem().tags());
        return made.id();
      } finally {
        ItemService.REASSIGNING.set(false);
      }
    }

    private void setCode(Item it, String tag, LabelState st, UUID tpl, Instant printed) {
      int n =
          h.createUpdate(
                  "UPDATE items SET asset_tag = :t, label_state = :s, label_template_id = :tpl,"
                      + " label_printed_at = :p, version = version + 1, updated_by = :by"
                      + " WHERE id = :id")
              .bind("t", tag)
              .bind("s", st.db())
              .bind("tpl", tpl)
              .bind("p", printed)
              .bind("by", actor.userId())
              .bind("id", it.id())
              .execute();
      if (n != 1) {
        throw new StaleDataException(it.name() + " changed meanwhile.");
      }
    }

    private void setLabel(UUID id, LabelState st, UUID tpl, Instant printed) {
      h.createUpdate(
              "UPDATE items SET label_state = :s, label_template_id = :tpl, label_printed_at = :p"
                  + " WHERE id = :id")
          .bind("s", st.db())
          .bind("tpl", tpl)
          .bind("p", printed)
          .bind("id", id)
          .execute();
    }

    private void closeHistory(String tag, String how) {
      TagHistoryDao.close(h, tag, how, rid);
    }

    private void releasePool(String tag, Map<String, Map<String, Object>> pool) {
      if (tag != null && pool.containsKey(tag)) {
        h.createUpdate("UPDATE tag_pool SET claimed_item_id = NULL WHERE asset_tag = :t")
            .bind("t", tag)
            .execute();
      }
    }

    private void claimPool(String tag, UUID item) {
      h.createUpdate(
              "UPDATE tag_pool SET claimed_item_id = :i, claimed_at = UTC_TIMESTAMP(6)"
                  + " WHERE asset_tag = :t")
          .bind("t", tag)
          .bind("i", item)
          .execute();
    }

    /** A's old pool row (the code moved to B) follows the code. */
    private void movePoolClaim(String tag, UUID to, Map<String, Map<String, Object>> pool) {
      if (pool.containsKey(tag)) {
        h.createUpdate("UPDATE tag_pool SET claimed_item_id = NULL WHERE asset_tag = :t")
            .bind("t", tag)
            .execute();
        claimPool(tag, to);
      }
    }

    /** B's old code: retired or back to the pool (3.4, 7.3 step 5). */
    private void fateOfOld(Map<String, Map<String, Object>> pool, UUID bOldTpl) {
      if (bOldCode == null) {
        return;
      }
      closeHistory(bOldCode, "claim_existing".equals(mode) ? "claimed_existing" : "reassigned");
      if ("pool".equals(fate)) {
        if (pool.containsKey(bOldCode)) {
          h.createUpdate(
                  "UPDATE tag_pool SET claimed_item_id = NULL, voided = FALSE, voided_at = NULL,"
                      + " voided_reason = NULL, returned_from_item_id = :b,"
                      + " printed_at = COALESCE(printed_at, UTC_TIMESTAMP(6)),"
                      + " returned_at = UTC_TIMESTAMP(6), template_id = :tpl WHERE asset_tag = :t")
              .bind("b", bId)
              .bind("tpl", bOldTpl)
              .bind("t", bOldCode)
              .execute();
        } else {
          h.createUpdate(
                  // PENDING-LABELS 2.2: the sticker exists, so the kept code is waiting, not
                  // unprinted
                  "INSERT INTO tag_pool (asset_tag, batch_id, printed_at, last_printed_at,"
                      + " print_count, template_id, returned_from_item_id, returned_at)"
                      + " VALUES (:t, NULL, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 1, :tpl, :b,"
                      + " UTC_TIMESTAMP(6))")
              .bind("b", bId)
              .bind("tpl", bOldTpl)
              .bind("t", bOldCode)
              .execute();
        }
        LabelPoolService.event(
            h,
            bOldCode,
            pool.containsKey(bOldCode) ? LabelPoolService.State.FILLED : null,
            LabelPoolService.State.PENDING,
            "reassign_kept",
            bId,
            null,
            actor.userId());
      } else if (pool.containsKey(bOldCode)) {
        h.createUpdate(
                "UPDATE tag_pool SET claimed_item_id = NULL, voided = TRUE,"
                    + " voided_reason = 'retired', voided_at = UTC_TIMESTAMP(6) WHERE asset_tag = :t")
            .bind("t", bOldCode)
            .execute();
        LabelPoolService.event(
            h,
            bOldCode,
            LabelPoolService.State.FILLED,
            LabelPoolService.State.RETIRED,
            "reassign_retired",
            bId,
            null,
            actor.userId());
      }
    }

    private Map<UUID, Map<String, Object>> lockItems(List<UUID> ids) {
      Map<UUID, Map<String, Object>> out = new HashMap<>();
      if (ids.isEmpty()) {
        return out;
      }
      List<UUID> sorted = ids.stream().sorted((x, y) -> compareBytes(x, y)).distinct().toList();
      for (UUID id : sorted) {
        h.createQuery(
                "SELECT id, asset_tag, name, status, deleted_at, version, label_state,"
                    + " label_template_id, label_printed_at FROM items WHERE id = :id FOR UPDATE")
            .bind("id", id)
            .map(
                (rs, ctx) -> {
                  Map<String, Object> m = new HashMap<>();
                  m.put("asset_tag", rs.getString("asset_tag"));
                  m.put("name", rs.getString("name"));
                  m.put("version", rs.getInt("version"));
                  m.put("label_state", rs.getString("label_state"));
                  byte[] t = rs.getBytes("label_template_id");
                  m.put(
                      "label_template_id",
                      t == null
                          ? null
                          : dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(t));
                  java.sql.Timestamp p = rs.getTimestamp("label_printed_at");
                  m.put("label_printed_at", p == null ? null : p.toInstant());
                  return m;
                })
            .findOne()
            .ifPresent(m -> out.put(id, m));
      }
      return out;
    }

    private Map<String, Map<String, Object>> lockPool(List<String> codes) {
      Map<String, Map<String, Object>> out = new HashMap<>();
      for (String c : codes.stream().sorted().distinct().toList()) {
        h.createQuery(
                "SELECT asset_tag, batch_id, printed_at, claimed_item_id, claimed_at, voided,"
                    + " template_id, returned_from_item_id, returned_at, voided_at, voided_reason"
                    + " FROM tag_pool WHERE asset_tag = :t FOR UPDATE")
            .bind("t", c)
            .map(
                (rs, ctx) -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  m.put("asset_tag", rs.getString("asset_tag"));
                  m.put("batch_id", uuidOrNull(rs.getBytes("batch_id")));
                  m.put("printed_at", instantOrNull(rs.getTimestamp("printed_at")));
                  m.put("claimed_item_id", uuidOrNull(rs.getBytes("claimed_item_id")));
                  m.put("claimed_at", instantOrNull(rs.getTimestamp("claimed_at")));
                  m.put("voided", rs.getBoolean("voided"));
                  m.put("template_id", uuidOrNull(rs.getBytes("template_id")));
                  m.put("returned_from_item_id", uuidOrNull(rs.getBytes("returned_from_item_id")));
                  m.put("returned_at", instantOrNull(rs.getTimestamp("returned_at")));
                  m.put("voided_at", instantOrNull(rs.getTimestamp("voided_at")));
                  m.put("voided_reason", rs.getString("voided_reason"));
                  return m;
                })
            .findOne()
            .ifPresent(m -> out.put(c, m));
      }
      return out;
    }

    /** before_state (7.1): codes, label states and pool rows, as text for undo (9.1). */
    private Map<String, Object> snapshot(
        Map<UUID, Map<String, Object>> locked, Map<String, Map<String, Object>> pool) {
      Map<String, Object> s = new LinkedHashMap<>();
      List<Map<String, Object>> its = new ArrayList<>();
      locked.forEach(
          (id, m) -> {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("id", id.toString());
            e.put("asset_tag", m.get("asset_tag"));
            e.put("name", m.get("name"));
            e.put("label_state", m.get("label_state"));
            e.put("label_template_id", str(m.get("label_template_id")));
            e.put("label_printed_at", str(m.get("label_printed_at")));
            its.add(e);
          });
      s.put("items", its);
      List<Map<String, Object>> ps = new ArrayList<>();
      for (String c : new java.util.TreeSet<>(poolCodesOf())) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("asset_tag", c);
        Map<String, Object> row = pool.get(c);
        e.put("existed", row != null);
        if (row != null) {
          row.forEach((k, v) -> e.put(k, str(v)));
        }
        ps.add(e);
      }
      s.put("pool", ps);
      return s;
    }

    private List<String> poolCodesOf() {
      List<String> l = new ArrayList<>();
      l.add(code);
      if (bOldCode != null) {
        l.add(bOldCode);
      }
      return l;
    }

    private List<UUID> cancelQueued(List<UUID> ids) {
      List<UUID> out = new ArrayList<>();
      for (UUID id : ids) {
        out.addAll(
            h.createQuery(
                    "SELECT id FROM label_jobs WHERE status = 'queued'"
                        + " AND JSON_CONTAINS(target_ids, JSON_QUOTE(:i))")
                .bind("i", id.toString())
                .mapTo(UUID.class)
                .list());
      }
      List<UUID> distinct = out.stream().distinct().toList();
      for (UUID j : distinct) {
        h.createUpdate(
                "UPDATE label_jobs SET status = 'cancelled', error = 'Cancelled: label code changed',"
                    + " finished_at = UTC_TIMESTAMP(6) WHERE id = :j AND status = 'queued'")
            .bind("j", j)
            .execute();
      }
      return distinct;
    }

    private List<String> printingNow(List<UUID> ids) {
      List<String> out = new ArrayList<>();
      for (UUID id : ids) {
        h.createQuery(
                "SELECT p.name FROM label_jobs j JOIN printers p ON p.id = j.printer_id"
                    + " WHERE j.status = 'claimed' AND JSON_CONTAINS(j.target_ids, JSON_QUOTE(:i))")
            .bind("i", id.toString())
            .mapTo(String.class)
            .forEach(
                p ->
                    out.add(
                        "A label for "
                            + nameOf(id)
                            + " is printing on "
                            + p
                            + " right now. It will show the old code."));
      }
      return out;
    }

    private String nameOf(UUID id) {
      if (a != null && a.id().equals(id)) {
        return a.name();
      }
      return b != null && b.id().equals(id) ? b.name() : "this item";
    }

    private int lastCopies(UUID itemId) {
      return h.createQuery(
              "SELECT copies FROM label_jobs WHERE status = 'printed'"
                  + " AND JSON_CONTAINS(target_ids, JSON_QUOTE(:i))"
                  + " ORDER BY finished_at DESC LIMIT 1")
          .bind("i", itemId.toString())
          .mapTo(Integer.class)
          .findOne()
          .orElse(1);
    }

    private void savedViews() {
      List<String[]> pairs = new ArrayList<>();
      if (aNewCode != null && a != null && "move".equals(mode)) {
        pairs.add(new String[] {code, aNewCode});
      }
      if (bOldCode != null && bId != null) {
        pairs.add(new String[] {bOldCode, code});
      }
      for (String[] p : pairs) {
        h.createQuery(
                "SELECT id, name FROM saved_views WHERE deleted_at IS NULL"
                    + " AND query LIKE CONCAT('%', :c, '%')")
            .bind("c", p[0])
            .map(
                (rs, ctx) ->
                    new ReassignPlan.SavedViewMention(
                        dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                            rs.getBytes("id")),
                        rs.getString("name"),
                        p[0],
                        p[1]))
            .forEach(views::add);
      }
    }

    private void checkInvariants(UUID aId, UUID bIdNow) {
      for (UUID id : new UUID[] {aId, bIdNow}) {
        if (id == null) {
          continue;
        }
        String tag =
            h.createQuery("SELECT asset_tag FROM items WHERE id = :i")
                .bind("i", id)
                .mapTo(String.class)
                .one();
        Optional<TagHistoryDao.Row> open = TagHistoryDao.open(h, tag);
        if (open.isEmpty() || !open.get().itemId().equals(id)) {
          throw new IllegalStateException("history out of step for " + tag);
        }
        boolean pooled =
            h.createQuery(
                        "SELECT COUNT(*) FROM tag_pool WHERE asset_tag = :t"
                            + " AND claimed_item_id IS NULL AND voided = FALSE")
                    .bind("t", tag)
                    .mapTo(Integer.class)
                    .one()
                > 0;
        if (pooled) {
          throw new IllegalStateException(tag + " is both owned and unclaimed");
        }
      }
    }

    // ---- summary (4.3), to do (4.4), prints (4.4 step 5)
    private void describe(Item bNow, boolean aActive) {
      String bName = bNow != null ? bNow.name() : "the new item";
      switch (mode) {
        case "move" -> {
          lines.add(
              code
                  + " moves from "
                  + a.name()
                  + (aActive ? "" : " (" + statusWord(a) + ")")
                  + " to "
                  + bName
                  + ".");
          lines.add(
              a.name()
                  + " gets the new code "
                  + aNewCode
                  + (aActive ? "." : " (no label needed, it's " + statusWord(a) + ")."));
        }
        case "swap" ->
            lines.add(
                a.name()
                    + " and "
                    + bName
                    + " swap codes: "
                    + a.name()
                    + " becomes "
                    + bOldCode
                    + ", "
                    + bName
                    + " becomes "
                    + code
                    + ".");
        case "claim_existing" -> lines.add("The blank tag " + code + " goes on " + bName + ".");
        case "adopt" -> lines.add(code + " (never issued) is adopted for " + bName + ".");
        case "reuse" -> lines.add("The retired code " + code + " is reused on " + bName + ".");
        default -> {}
      }
      if (bOldCode != null && !"swap".equals(mode)) {
        lines.add(
            "pool".equals(fate)
                ? bOldCode
                    + ", "
                    + bName
                    + "'s old code, goes back to the blank-tag pool. Peel that label off "
                    + bName
                    + " and keep it."
                : bOldCode
                    + ", "
                    + bName
                    + "'s old code, is retired. Peel that label off "
                    + bName
                    + ".");
      }
      if ("swap".equals(mode)) {
        if (req.stickersInPlace()) {
          lines.add("The stickers stay where they are; the codes follow them.");
        } else {
          lines.add(
              "Swap the stickers too: put "
                  + bOldCode
                  + " on "
                  + a.name()
                  + " and "
                  + code
                  + " on "
                  + bName
                  + ".");
        }
        if (movedFits && Boolean.TRUE.equals(otherFits)) {
          lines.add("Both labels show only the code, so no reprint is needed.");
        }
      }
      if (!movedFits) {
        lines.add(
            "The "
                + code
                + " label"
                + (a != null ? " shows " + a.name() + "'s details" : " may show other details")
                + ". A new one can be printed for "
                + bName
                + ".");
      }
      if ("swap".equals(mode) && !Boolean.TRUE.equals(otherFits)) {
        lines.add(
            "The "
                + bOldCode
                + " label shows "
                + bName
                + "'s details. A new one can be printed for "
                + a.name()
                + ".");
      }
      if (a != null && aActive && "move".equals(mode)) {
        lines.add(
            "Labels printed earlier, printouts and exports outside the app still show old codes.");
      }
      // to do
      if (bOldCode != null && !"swap".equals(mode)) {
        todo.add("Peel " + bOldCode + " off " + bName);
      }
      if ("swap".equals(mode) && !req.stickersInPlace()) {
        todo.add("Stick " + code + " on " + bName);
        todo.add("Stick " + bOldCode + " on " + a.name());
      } else if (!"swap".equals(mode)) {
        todo.add("Stick " + code + " on " + bName + " (if it isn't there already)");
      }
      if ("move".equals(mode) && aActive) {
        todo.add("Stick the new " + aNewCode + " label on " + a.name());
      }
      // prints
      if ("move".equals(mode) && aActive) {
        prints.add(
            new ReassignPlan.Print(
                a.id(), "A label for " + a.name() + "'s new code " + aNewCode, true));
      }
      if (!movedFits) {
        prints.add(
            new ReassignPlan.Print(
                bNow == null ? null : bNow.id(),
                "Reprint the label for " + code + " with " + bName + "'s details",
                true));
      }
      if ("swap".equals(mode) && !Boolean.TRUE.equals(otherFits)) {
        prints.add(
            new ReassignPlan.Print(
                a.id(),
                "Reprint the label for " + bOldCode + " with " + a.name() + "'s details",
                true));
      }
    }
  }

  // ==================================================================== undo (9.1)

  /** Undoes a reassignment: every code, label state and pool row goes back. */
  public UndoResult undo(Actor actor, UUID reassignmentId) {
    Permissions.require(actor, Action.REASSIGN_LABELS);
    return db.tx(h -> undo(h, actor, reassignmentId));
  }

  @SuppressWarnings("unchecked")
  private UndoResult undo(Handle h, Actor actor, UUID id) {
    TagHistoryDao.Reassignment r =
        TagHistoryDao.findReassignment(h, id, true)
            .orElseThrow(() -> new NotFoundException("No reassignment " + id));
    if (r.undoneAt() != null) {
      throw new ValidationException("already_undone", "This reassignment was already undone.");
    }
    boolean admin = Permissions.allowed(actor.role(), Action.ADMIN_LABELS);
    boolean own =
        actor.userId() != null
            && actor.userId().equals(r.actorId())
            && r.createdAt().isAfter(Instant.now().minus(UNDO_WINDOW));
    if (!admin && !own) {
      throw new PermissionDeniedException(
          "Only an admin can undo this: you can undo your own reassignments for 24 hours.");
    }
    Map<String, Object> before;
    try {
      before = JSON.readValue(r.beforeState(), new TypeReference<Map<String, Object>>() {});
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
    Map<String, Object> after = (Map<String, Object>) before.get("after");
    List<Map<String, Object>> items = (List<Map<String, Object>>) before.get("items");
    List<Map<String, Object>> pool = (List<Map<String, Object>>) before.get("pool");
    String created = (String) before.get("created_item");
    UUID createdId = created == null ? null : UUID.fromString(created);

    // lock items: the sequence first if B was created (it gets a fresh code)
    if (createdId != null) {
      h.attach(SequenceDao.class).lockNext("asset_tag");
    }
    List<UUID> ids = new ArrayList<>();
    after.keySet().forEach(k -> ids.add(UUID.fromString(k)));
    ids.sort(TagService::compareBytes);
    ItemDao dao = new ItemDao(h);
    Map<UUID, Item> now = new HashMap<>();
    for (UUID i : ids) {
      Optional<String> tag =
          h.createQuery("SELECT asset_tag FROM items WHERE id = :i FOR UPDATE")
              .bind("i", i)
              .mapTo(String.class)
              .findOne();
      if (tag.isEmpty()) {
        throw new ValidationException(
            "undo_purged", "An item in this reassignment was purged, so it can't be undone.");
      }
      if (!tag.get().equals(after.get(i.toString()))) {
        Item it = dao.findAnyById(i).orElseThrow();
        throw new ValidationException(
            "undo_changed",
            it.name() + " has another code since (" + tag.get() + "), so this can't be undone.");
      }
      now.put(i, dao.findAnyById(i).orElseThrow());
    }
    for (Map<String, Object> p : pool) {
      String c = (String) p.get("asset_tag");
      Optional<UUID> claimedBy =
          h.createQuery("SELECT claimed_item_id FROM tag_pool WHERE asset_tag = :t FOR UPDATE")
              .bind("t", c)
              .map((rs, ctx) -> uuidOrNull(rs.getBytes(1)))
              .findOne()
              .flatMap(Optional::ofNullable);
      if (claimedBy.isPresent() && !ids.contains(claimedBy.get())) {
        throw new ValidationException(
            "undo_pool_claimed",
            c + " was put on another item from the blank-tag pool since, so this can't be undone.");
      }
    }

    // target codes and labels
    Map<UUID, Map<String, Object>> was = new HashMap<>();
    for (Map<String, Object> e : items) {
      was.put(UUID.fromString((String) e.get("id")), e);
    }
    Map<UUID, String> target = new LinkedHashMap<>();
    for (UUID i : ids) {
      if (i.equals(createdId)) {
        continue;
      }
      target.put(i, (String) was.get(i).get("asset_tag"));
    }
    // everyone to a temporary code first (asset_tag is UNIQUE, checked row by row)
    String temp = "~" + Ids.newId().toString().replace("-", "").substring(0, 10);
    int k = 0;
    for (UUID i : ids) {
      h.createUpdate("UPDATE items SET asset_tag = :t WHERE id = :i")
          .bind("t", temp + k++)
          .bind("i", i)
          .execute();
    }
    // history: close every open row of the codes that change owner
    for (UUID i : ids) {
      TagHistoryDao.close(h, (String) after.get(i.toString()), "undone", id);
    }
    // pool rows back as they were
    for (Map<String, Object> p : pool) {
      String c = (String) p.get("asset_tag");
      if (Boolean.TRUE.equals(p.get("existed"))) {
        h.createUpdate(
                "UPDATE tag_pool SET claimed_item_id = NULL, voided = :v, template_id = :tpl,"
                    + " returned_from_item_id = :rf, returned_at = :ra, voided_at = :va,"
                    + " voided_reason = :vr WHERE asset_tag = :t")
            .bind("v", Boolean.parseBoolean(String.valueOf(p.get("voided"))))
            .bind("tpl", uuidOf(p.get("template_id")))
            .bind("rf", uuidOf(p.get("returned_from_item_id")))
            .bind("ra", instantOf(p.get("returned_at")))
            .bind("va", instantOf(p.get("voided_at")))
            .bind("vr", (String) p.get("voided_reason"))
            .bind("t", c)
            .execute();
      } else {
        h.createUpdate("DELETE FROM tag_pool WHERE asset_tag = :t AND claimed_item_id IS NULL")
            .bind("t", c)
            .execute();
      }
    }
    for (var e : target.entrySet()) {
      Map<String, Object> w = was.get(e.getKey());
      h.createUpdate(
              "UPDATE items SET asset_tag = :t, label_state = :s, label_template_id = :tpl,"
                  + " label_printed_at = :p, version = version + 1, updated_by = :by WHERE id = :i")
          .bind("t", e.getValue())
          .bind("s", w.get("label_state") == null ? "none" : (String) w.get("label_state"))
          .bind("tpl", uuidOf(w.get("label_template_id")))
          .bind("p", instantOf(w.get("label_printed_at")))
          .bind("by", actor.userId())
          .bind("i", e.getKey())
          .execute();
    }
    Item createdNow = null;
    if (createdId != null) {
      Item c = now.get(createdId);
      String fresh = ItemService.nextTag(h, prefixFor(h, c));
      h.createUpdate(
              "UPDATE items SET asset_tag = :t, label_state = 'none', label_template_id = NULL,"
                  + " label_printed_at = NULL, version = version + 1, updated_by = :by WHERE id = :i")
          .bind("t", fresh)
          .bind("by", actor.userId())
          .bind("i", createdId)
          .execute();
      target.put(createdId, fresh);
    }
    // pool claims for codes that are owned again
    for (Map<String, Object> p : pool) {
      String c = (String) p.get("asset_tag");
      Object claimed = p.get("claimed_item_id");
      if (Boolean.TRUE.equals(p.get("existed")) && claimed != null && !"null".equals(claimed)) {
        h.createUpdate(
                "UPDATE tag_pool SET claimed_item_id = :i, claimed_at = UTC_TIMESTAMP(6)"
                    + " WHERE asset_tag = :t")
            .bind("i", UUID.fromString(String.valueOf(claimed)))
            .bind("t", c)
            .execute();
      }
    }
    for (var e : target.entrySet()) {
      Item it = now.get(e.getKey());
      TagHistoryDao.insertOpen(
          h,
          e.getValue(),
          e.getKey(),
          it.name(),
          e.getKey().equals(createdId) ? "new_code" : "reassigned",
          id);
      Map<String, Object> ch = new LinkedHashMap<>();
      ch.put("asset_tag", java.util.Arrays.asList(after.get(e.getKey().toString()), e.getValue()));
      ch.put("reassignment_id", id.toString());
      HistoryRecorder.record(h, actor, id, "item", e.getKey(), "code_reassign_undone", ch);
    }
    TagHistoryDao.markUndone(h, id, actor.userId());
    List<Item> out = new ArrayList<>();
    for (UUID i : ids) {
      Item it = dao.findAnyById(i).orElseThrow();
      out.add(it);
      if (i.equals(createdId)) {
        createdNow = it;
      }
    }
    return new UndoResult(id, out, createdNow);
  }

  // ==================================================================== waiting scans (6.3)

  /**
   * A waiting scan's code changed owner after it was scanned (LABEL-REASSIGN 6.3). {@code
   * thenItemId}/{@code thenName}/{@code thenCodeNow}: the owner at scan time and its code now
   * ({@code thenCodeNow} null when purged); {@code nowItemId}/{@code nowName}: the owner now (null
   * when nobody has it).
   */
  public record ScanDrift(
      String code,
      Instant changedAt,
      UUID thenItemId,
      String thenName,
      String thenCodeNow,
      UUID nowItemId,
      String nowName) {
    /** "HL-000123 was reassigned after this scan. Apply it to ..., to ..., or skip it?" */
    public String question() {
      return code
          + " was reassigned after this scan. Apply it to "
          + (thenName == null ? "the owner at scan time" : thenName)
          + " (owner at scan time), to "
          + (nowName == null ? "nobody" : nowName)
          + " (owner now), or skip it?";
    }
  }

  /**
   * For a scan of {@code raw} made at {@code scannedAt} and replayed now: what changed, or empty
   * when the code didn't change owner since (or isn't an item code). Codes are normalised.
   */
  public Optional<ScanDrift> driftSince(String raw, Instant scannedAt) {
    if (raw == null || scannedAt == null) {
      return Optional.empty();
    }
    return db.jdbi()
        .withHandle(
            h -> {
              Optional<String> tag = AssetTags.normalise(raw.strip(), ItemService.tagDigits(h));
              if (tag.isEmpty()) {
                return Optional.<ScanDrift>empty();
              }
              String code = tag.get();
              Optional<Instant> changed = TagHistoryDao.changedOwnerAfter(h, code, scannedAt);
              if (changed.isEmpty()) {
                return Optional.<ScanDrift>empty();
              }
              Optional<TagHistoryDao.Row> then = TagHistoryDao.ownerAt(h, code, scannedAt);
              Optional<TagHistoryDao.Row> now = TagHistoryDao.open(h, code);
              ItemDao items = new ItemDao(h);
              String thenCode =
                  then.flatMap(r -> items.findAnyById(r.itemId())).map(Item::assetTag).orElse(null);
              String thenName =
                  then.map(r -> items.findAnyById(r.itemId()).map(Item::name).orElse(r.itemName()))
                      .orElse(null);
              String nowName =
                  now.map(r -> items.findAnyById(r.itemId()).map(Item::name).orElse(r.itemName()))
                      .orElse(null);
              return Optional.of(
                  new ScanDrift(
                      code,
                      changed.get(),
                      then.map(TagHistoryDao.Row::itemId).orElse(null),
                      thenName,
                      thenCode,
                      now.map(TagHistoryDao.Row::itemId).orElse(null),
                      nowName));
            });
  }

  // ==================================================================== history (9.3)

  public List<TagHistoryDao.Row> history(String raw) {
    return db.jdbi()
        .withHandle(
            h -> {
              String c =
                  AssetTags.normalise(raw, ItemService.tagDigits(h)).orElse(raw == null ? "" : raw);
              return TagHistoryDao.forCode(h, c);
            });
  }

  public List<TagHistoryDao.Row> itemHistory(UUID itemId) {
    return db.jdbi().withHandle(h -> TagHistoryDao.forItem(h, itemId));
  }

  public List<TagHistoryDao.Reassignment> reassignmentsForCode(String raw) {
    return db.jdbi()
        .withHandle(
            h -> {
              String c =
                  AssetTags.normalise(raw, ItemService.tagDigits(h)).orElse(raw == null ? "" : raw);
              return TagHistoryDao.forCodeReassignments(h, c);
            });
  }

  public List<TagHistoryDao.Reassignment> reassignmentsForItem(UUID itemId) {
    return db.jdbi().withHandle(h -> TagHistoryDao.forItemReassignments(h, itemId));
  }

  public Optional<TagHistoryDao.Reassignment> reassignment(UUID id) {
    return db.jdbi().withHandle(h -> TagHistoryDao.findReassignment(h, id, false));
  }

  /** Whether {@code actor} may undo {@code r} now (9.1, 9.2). */
  public static boolean canUndo(Actor actor, TagHistoryDao.Reassignment r) {
    if (r.undoneAt() != null || actor == null) {
      return false;
    }
    if (Permissions.allowed(actor.role(), Action.ADMIN_LABELS)) {
      return true;
    }
    return Permissions.allowed(actor.role(), Action.REASSIGN_LABELS)
        && actor.userId() != null
        && actor.userId().equals(r.actorId())
        && r.createdAt().isAfter(Instant.now().minus(UNDO_WINDOW));
  }

  /**
   * Saved view {@code viewId}: replaces {@code oldCode} with {@code newCode} in its query (6.6).
   */
  public void updateSavedView(Actor actor, UUID viewId, String oldCode, String newCode) {
    Permissions.require(actor, Action.REASSIGN_LABELS);
    db.useTransaction(
        h ->
            h.createUpdate(
                    // FILTERS 8.1: the stored tree too (codes are values there; links are ids)
                    "UPDATE saved_views SET query = REPLACE(query, :o, :n),"
                        + " spec = IF(spec IS NULL, NULL,"
                        + " CAST(REPLACE(CAST(spec AS CHAR), :o, :n) AS JSON)),"
                        + " version = version + 1 WHERE id = :id")
                .bind("o", oldCode)
                .bind("n", newCode)
                .bind("id", viewId)
                .execute());
  }

  // ==================================================================== label state (2.3)

  public LabelInfo labelInfo(UUID itemId) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT i.id, i.label_state, i.label_template_id, t.name AS tname,"
                            + " i.label_printed_at FROM items i"
                            + " LEFT JOIN label_templates t ON t.id = i.label_template_id"
                            + " WHERE i.id = :i")
                    .bind("i", itemId)
                    .map(
                        (rs, ctx) ->
                            new LabelInfo(
                                itemId,
                                LabelState.fromDb(rs.getString("label_state")),
                                uuidOrNull(rs.getBytes("label_template_id")),
                                rs.getString("tname"),
                                instantOrNull(rs.getTimestamp("label_printed_at"))))
                    .findOne()
                    .orElseThrow(() -> new NotFoundException("No item " + itemId)));
  }

  /** Label ▸ Mark as Printed / Mark as Missing (2.3). */
  public void markLabel(Actor actor, Collection<UUID> itemIds, LabelState state) {
    Permissions.require(actor, Action.REASSIGN_LABELS);
    db.useTransaction(
        h -> {
          for (UUID i : itemIds) {
            h.createUpdate(
                    "UPDATE items SET label_state = :s,"
                        + " label_printed_at = IF(:s = 'printed', COALESCE(label_printed_at,"
                        + " UTC_TIMESTAMP(6)), label_printed_at) WHERE id = :i")
                .bind("s", state.db())
                .bind("i", i)
                .execute();
            HistoryRecorder.record(
                h,
                actor,
                "item",
                i,
                "update",
                Map.of("label_state", java.util.Arrays.asList(null, state.db())));
          }
        });
  }

  /** Active items (not sold, disposed or lost, not deleted) whose label is none or outdated. */
  public List<UUID> needingLabel() {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT id FROM items WHERE deleted_at IS NULL AND archived = FALSE"
                            + " AND label_state IN ('none','outdated') ORDER BY asset_tag")
                    .mapTo(UUID.class)
                    .list());
  }

  /** How many active items have no recorded label print (the one-time prompt, 7.2). */
  public int unlabelledActive() {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT COUNT(*) FROM items WHERE deleted_at IS NULL AND archived = FALSE"
                            + " AND label_state = 'none'")
                    .mapTo(Integer.class)
                    .one());
  }

  /** "Mark all" in the one-time prompt: every active unlabelled item becomes printed. */
  public int markAllActiveLabelled(Actor actor) {
    Permissions.require(actor, Action.REASSIGN_LABELS);
    return db.tx(
        h ->
            h.createUpdate(
                    "UPDATE items SET label_state = 'printed' WHERE deleted_at IS NULL"
                        + " AND archived = FALSE AND label_state = 'none'")
                .execute());
  }

  /**
   * A print job finished: every item it printed gets label state printed, with the job's template
   * and time (2.3). Called by PrintService and the agent right after marking the job printed.
   */
  public static void jobPrinted(Handle h, UUID jobId) {
    LabelPoolService.jobPrinted(h, jobId); // PENDING-LABELS 3.3: blank labels → pending
    h.createUpdate(
            "UPDATE items i JOIN label_jobs j ON j.id = :j"
                + " SET i.label_state = 'printed', i.label_template_id = j.template_id,"
                + " i.label_printed_at = COALESCE(j.finished_at, UTC_TIMESTAMP(6))"
                + " WHERE JSON_CONTAINS(j.target_ids, JSON_QUOTE(BIN_TO_UUID(i.id)))")
        .bind("j", jobId)
        .execute();
  }

  /** A label printed straight to a local printer (no job row): same as {@link #jobPrinted}. */
  public static void itemsPrinted(Handle h, List<UUID> itemIds, UUID templateId) {
    for (UUID i : itemIds) {
      h.createUpdate(
              "UPDATE items SET label_state = 'printed', label_template_id = :t,"
                  + " label_printed_at = UTC_TIMESTAMP(6) WHERE id = :i")
          .bind("t", templateId)
          .bind("i", i)
          .execute();
    }
  }

  // ==================================================================== helpers

  private static boolean fits(Handle h, UUID templateId) {
    return h.attach(LabelTemplateDao.class)
        .findById(templateId)
        .map(LabelTemplate::usesOnlyCode)
        .orElse(false);
  }

  private static String prefixFor(Handle h, Item it) {
    if (it.categoryId() != null) {
      Optional<String> p =
          h.createQuery("SELECT tag_prefix FROM categories WHERE id = :c")
              .bind("c", it.categoryId())
              .mapTo(String.class)
              .findOne()
              .filter(s -> s != null && !s.isBlank());
      if (p.isPresent()) {
        return p.get();
      }
    }
    return SettingsService.getString(
        h, "tag.prefix", dev.homelabinv.core.setup.SetupService.DEFAULT_PREFIX);
  }

  static String statusWord(Item it) {
    if (it.deletedAt() != null) {
      return "deleted";
    }
    return switch (it.status()) {
      case SOLD -> "sold";
      case DISPOSED -> "disposed";
      case LOST -> "lost";
      default -> it.status().name().toLowerCase(Locale.ROOT).replace('_', ' ');
    };
  }

  static String retiredText(Retired r) {
    StringBuilder b = new StringBuilder("Retired");
    if (r.retiredAt() != null) {
      b.append(' ').append(date(r.retiredAt()));
    }
    b.append('.');
    if (r.lastOwner() != null) {
      b.append(" Last on ").append(r.lastOwner().itemName());
      if (r.lastOwnerCodeNow() != null) {
        b.append(", which is now ").append(r.lastOwnerCodeNow());
      } else {
        b.append(" (deleted)");
      }
      b.append('.');
    }
    return b.toString();
  }

  static String date(Instant i) {
    return LocalDate.ofInstant(i, ZoneOffset.UTC).toString();
  }

  private static boolean sameKind(CodeState x, CodeState y) {
    if (x.getClass() != y.getClass()) {
      return false;
    }
    if (x instanceof Owned o && y instanceof Owned p) {
      return o.item().id().equals(p.item().id());
    }
    return true;
  }

  static int compareBytes(UUID x, UUID y) {
    // the same order MySQL uses for BINARY(16): unsigned bytes, most significant first
    int c = Long.compareUnsigned(x.getMostSignificantBits(), y.getMostSignificantBits());
    return c != 0
        ? c
        : Long.compareUnsigned(x.getLeastSignificantBits(), y.getLeastSignificantBits());
  }

  private static UUID uuidOrNull(byte[] b) {
    return b == null ? null : dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(b);
  }

  private static Instant instantOrNull(java.sql.Timestamp t) {
    return t == null ? null : t.toInstant();
  }

  private static String str(Object o) {
    return o == null ? null : o.toString();
  }

  private static UUID uuidOf(Object o) {
    return o == null || "null".equals(o) ? null : UUID.fromString(o.toString());
  }

  private static Instant instantOf(Object o) {
    return o == null || "null".equals(o) ? null : Instant.parse(o.toString());
  }

  /** Viewer and up may see code state and history; used by the UI to grey out menus. */
  public static boolean mayReassign(Role role) {
    return Permissions.allowed(role, Action.REASSIGN_LABELS);
  }
}
