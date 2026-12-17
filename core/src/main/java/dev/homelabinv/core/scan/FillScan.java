package dev.homelabinv.core.scan;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.error.HomelabInvException;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.Permissions;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Fill mode (PENDING-LABELS.md 6.1), shared by the desktop's docked form and {@code inv scan --mode
 * fill}: sticky fields with pins, the queue of "Fill These", the current label, and the counts for
 * the Stop summary. Scans come in through {@link #scan}; the caller shows the form for {@link
 * Kind#FORM} and calls {@link #fill} or {@link #saveDraft}.
 */
public final class FillScan {
  /** Sticky field keys (6.1): category + type, location (+ U, face), status. */
  public static final String CATEGORY = "category_id";

  public static final String TYPE = "type_id";
  public static final String LOCATION = "location_id";
  public static final String RACK_U = "rack_u_start";
  public static final String RACK_FACE = "rack_face";
  public static final String STATUS = "status";

  /** What a scan was. */
  public enum Kind {
    /** A pending label: show the form with {@link Outcome#prefill}. */
    FORM,
    /** Already an item: show it read-only. */
    ITEM,
    /** A location: it is now the sticky location. */
    LOCATION,
    /** Not a code we know: quick serial (6.1) when a form is open. */
    UNKNOWN,
    /** Voided, retired, never issued and the like: error beep and the reason. */
    ERROR
  }

  /** The form's starting values: draft first, sticky fields where the draft has nothing. */
  public record Prefill(
      String code,
      LabelPoolService.Label label,
      Map<String, Object> fields,
      Map<String, Object> custom,
      String note) {}

  /** One scan's result. */
  public record Outcome(
      Kind kind, boolean ok, String message, String code, Prefill prefill, Item item) {}

  private final Database db;
  private final Actor actor;
  private final LabelPoolService pool;
  private final ScanService scans;
  private final Map<String, Object> sticky = new LinkedHashMap<>();
  private final Set<String> pinned = new LinkedHashSet<>(Set.of(CATEGORY, TYPE, LOCATION, STATUS));
  private final Deque<String> queue = new ArrayDeque<>();
  private final List<String> filledCodes = new ArrayList<>();
  private String current;
  private int filled;
  private int drafts;
  private int skipped;

  public FillScan(Database db, Actor actor) {
    this.db = db;
    this.actor = actor;
    this.pool = new LabelPoolService(db);
    this.scans = new ScanService(db);
  }

  // ------------------------------------------------------------------ sticky fields

  /** Sets a sticky field; null or blank clears it. */
  public synchronized void sticky(String key, Object value) {
    if (value == null || (value instanceof String s && s.isBlank())) {
      sticky.remove(key);
    } else {
      sticky.put(key, value);
    }
  }

  public synchronized Object sticky(String key) {
    return sticky.get(key);
  }

  public synchronized Map<String, Object> stickyValues() {
    return Map.copyOf(sticky);
  }

  /** Pins (or unpins) a sticky field. Unpinned ones are cleared after each label (6.1). */
  public synchronized void pin(String key, boolean on) {
    if (on) {
      pinned.add(key);
    } else {
      pinned.remove(key);
    }
  }

  public synchronized boolean pinned(String key) {
    return pinned.contains(key);
  }

  // ------------------------------------------------------------------ queue

  /** "Fill These" / "Fill Them Now": these labels in code order. */
  public synchronized void queue(Collection<String> codes) {
    queue.clear();
    codes.stream().distinct().sorted().forEach(queue::add);
  }

  /** The next queued label, or null ("Next: HL-…"). */
  public synchronized String next() {
    return queue.peek();
  }

  public synchronized List<String> queued() {
    return List.copyOf(queue);
  }

  /** Skip: the next label stays pending. Returns the new next one. */
  public synchronized String skip() {
    if (queue.poll() != null) {
      skipped++;
    }
    if (current != null && !queue.contains(current)) {
      current = null;
    }
    return queue.peek();
  }

  /** The label the form is open for, or null. */
  public synchronized String current() {
    return current;
  }

  // ------------------------------------------------------------------ scanning

  /** One scanned or typed code. */
  public Outcome scan(String raw) {
    ScanResult r;
    try {
      r = scans.resolve(raw);
    } catch (HomelabInvException e) {
      return new Outcome(Kind.ERROR, false, e.getMessage(), raw, null, null);
    }
    return switch (r) {
      case ScanResult.PendingLabel p -> open(p.code());
      case ScanResult.ItemHit h ->
          new Outcome(
              Kind.ITEM,
              true,
              h.item().assetTag() + " is already an item: " + h.item().name(),
              h.item().assetTag(),
              null,
              h.item());
      case ScanResult.LocationHit l -> {
        Location loc = l.location();
        synchronized (this) {
          sticky.put(LOCATION, loc.id());
          sticky.remove(RACK_U);
          sticky.remove(RACK_FACE);
        }
        yield new Outcome(
            Kind.LOCATION,
            true,
            "Location: " + loc.code() + " " + loc.name(),
            l.code(),
            null,
            null);
      }
      case ScanResult.VoidedLabel v -> error(v.code(), v.text());
      case ScanResult.RetiredCode rc -> error(rc.code(), rc.text());
      case ScanResult.NeverIssued n -> error(n.code(), n.text());
      case ScanResult.Unknown u ->
          new Outcome(Kind.UNKNOWN, false, "Unknown code " + u.code(), u.code(), null, null);
      default -> error(r.code(), r.code() + " isn't a label. Scan a pending label.");
    };
  }

  private static Outcome error(String code, String msg) {
    return new Outcome(Kind.ERROR, false, msg, code, null, null);
  }

  /** Opens the form for a pending label (scanned, or the queue's next one). */
  public Outcome open(String code) {
    if (!Permissions.allowed(actor.role(), Action.EDIT_ITEMS)) {
      return error(code, code + " is waiting to be filled. Ask an editor to fill it.");
    }
    LabelPoolService.Label l = pool.find(code).orElse(null);
    if (l == null
        || (l.state() != LabelPoolService.State.PENDING
            && l.state() != LabelPoolService.State.RESERVED)) {
      return error(code, code + " isn't waiting to be filled.");
    }
    Prefill p = prefill(l);
    synchronized (this) {
      current = code;
    }
    return new Outcome(
        Kind.FORM,
        true,
        code
            + (l.state() == LabelPoolService.State.RESERVED
                ? " isn't recorded as printed: Fill marks it printed"
                : " · fill in the details"),
        code,
        p,
        null);
  }

  /** Draft values, then sticky fields where the draft has none. */
  synchronized Prefill prefill(LabelPoolService.Label l) {
    Map<String, Object> f = new LinkedHashMap<>();
    sticky.forEach(
        (k, v) -> {
          if (!k.equals(TYPE)) {
            f.put(k, v);
          }
        });
    LabelDraft d = l.draft();
    Map<String, Object> custom = new LinkedHashMap<>();
    String note = null;
    Object type = sticky.get(TYPE);
    if (d != null) {
      Map<String, Object> df = d.itemFields();
      if (df.containsKey("location_id")) {
        f.remove(RACK_U);
        f.remove(RACK_FACE);
      }
      f.putAll(df);
      custom.putAll(d.custom());
      note = d.text(LabelDraft.NOTE);
      if (d.text(LabelDraft.TYPE) != null) {
        type = d.text(LabelDraft.TYPE);
      }
    }
    if (type != null) {
      f.put(TYPE, type.toString());
    }
    return new Prefill(l.code(), l, f, custom, note);
  }

  /**
   * Fill: creates the item from {@code fields} (column names; {@code type_id} becomes the item's
   * type). A not-printed label is marked printed too (you are holding it). Clears unpinned sticky
   * fields and moves the queue on.
   */
  public LabelPoolService.Filled fill(
      String code,
      Map<String, Object> fields,
      Map<String, Object> custom,
      Collection<String> tags,
      String note) {
    Map<String, Object> f = new LinkedHashMap<>(fields);
    Object type = f.remove(TYPE);
    if (type != null && !type.toString().isBlank() && !f.containsKey("types")) {
      String name = typeName(UUID.fromString(type.toString()));
      if (name != null) {
        f.put("types", List.of(name));
      }
    }
    f.values().removeIf(v -> v == null || (v instanceof String s && s.isBlank()));
    noteToDraft(code, note);
    LabelPoolService.Filled r = pool.fill(actor, code, f, custom, tags, true);
    synchronized (this) {
      filled++;
      filledCodes.add(code);
      done(code);
    }
    return r;
  }

  /** Save as draft: what was typed goes to the label's draft, no item (5.2). */
  public LabelPoolService.Label saveDraft(
      String code, Map<String, Object> fields, Map<String, Object> custom, String note) {
    LabelDraft had = pool.find(code).map(LabelPoolService.Label::draft).orElse(null);
    LabelDraft d =
        (had == null ? LabelDraft.empty() : had)
            .with(LabelDraft.NAME, fields.get("name"))
            .with(LabelDraft.CATEGORY, categoryId(fields.get(CATEGORY)))
            .with(LabelDraft.TYPE, fields.get(TYPE))
            .with(LabelDraft.LOCATION, fields.get(LOCATION))
            .with(LabelDraft.RACK_U, fields.get(RACK_U))
            .with(LabelDraft.RACK_FACE, fields.get(RACK_U) == null ? null : fields.get(RACK_FACE))
            .with(LabelDraft.MANUFACTURER, fields.get("manufacturer"))
            .with(LabelDraft.MODEL, fields.get("model"))
            .with(LabelDraft.SERIAL, fields.get("serial_number"))
            .with(LabelDraft.NOTE, note)
            .with(LabelDraft.CUSTOM, custom == null || custom.isEmpty() ? null : custom);
    LabelPoolService.Label l = pool.saveDraft(actor, code, d, null);
    synchronized (this) {
      drafts++;
      done(code);
    }
    return l;
  }

  /** Discard: the form is closed, the label stays as it was. */
  public synchronized void discard() {
    current = null;
  }

  /** Undo of a fill from the log (7.5). */
  public LabelPoolService.Label undo(String code) {
    LabelPoolService.Label l = pool.undoFill(actor, code);
    synchronized (this) {
      if (filledCodes.remove(code)) {
        filled--;
      }
    }
    return l;
  }

  private void done(String code) {
    if (code.equals(current)) {
      current = null;
    }
    queue.remove(code);
    sticky.keySet().removeIf(k -> !pinned.contains(k));
    sticky.remove(RACK_U); // each device has its own U
  }

  private void noteToDraft(String code, String note) {
    LabelPoolService.Label l = pool.find(code).orElse(null);
    String had = l == null || l.draft() == null ? null : l.draft().text(LabelDraft.NOTE);
    String want = note == null || note.isBlank() ? null : note.strip();
    if (l != null && !java.util.Objects.equals(had, want)) {
      LabelDraft d =
          (l.draft() == null ? LabelDraft.empty() : l.draft()).with(LabelDraft.NOTE, want);
      pool.saveDraft(actor, code, d, null);
    }
  }

  /** A draft stores ids (8.2): a category given by name (CLI, sticky) becomes its id. */
  private UUID categoryId(Object ref) {
    if (ref == null || ref.toString().isBlank()) {
      return null;
    }
    try {
      return UUID.fromString(ref.toString());
    } catch (IllegalArgumentException e) {
      return new dev.homelabinv.core.service.CategoryService(db).byName(ref.toString()).id();
    }
  }

  private String typeName(UUID id) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery("SELECT name FROM category_types WHERE id = :i")
                    .bind("i", id)
                    .mapTo(String.class)
                    .findOne()
                    .orElse(null));
  }

  // ------------------------------------------------------------------ summary

  public synchronized int filled() {
    return filled;
  }

  public synchronized int drafts() {
    return drafts;
  }

  public synchronized int skipped() {
    return skipped;
  }

  /** "8 filled, 2 saved as drafts, 1 skipped" (6.1 Stop). */
  public synchronized String summary() {
    return filled
        + " filled, "
        + drafts
        + (drafts == 1 ? " saved as draft, " : " saved as drafts, ")
        + skipped
        + " skipped";
  }
}
