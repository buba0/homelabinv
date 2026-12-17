package dev.homelabinv.core.scan;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.error.HomelabInvException;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LocationService;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Tag &amp; Place mode (PENDING-LABELS.md 6.2), shared by the desktop and {@code inv scan --mode
 * tag-place}: scan a location to make it the current place, then labels to give each the place as
 * its draft location. It never creates items; it only writes drafts.
 */
public final class TagPlaceScan {
  /** What a scan was. */
  public enum Kind {
    /** A location: the current place now. */
    PLACE,
    /** A label got the current place as its draft location. */
    TAGGED,
    /** An item's code: "Move it here?" ({@link #moveHere}). */
    ITEM,
    /** Error beep and the reason. */
    ERROR
  }

  /** One scan's result. {@code movedFrom}: the label's old draft place, when it had another. */
  public record Outcome(
      Kind kind, boolean ok, String message, String code, Item item, String movedFrom) {}

  private final Database db;
  private final Actor actor;
  private final LabelPoolService pool;
  private final ScanService scans;
  private Location place;
  private Integer rackU;
  private String face = "front";
  private UUID category;
  private String last;
  private final Set<String> tagged = new LinkedHashSet<>();
  private final Set<UUID> places = new LinkedHashSet<>();

  public TagPlaceScan(Database db, Actor actor) {
    this.db = db;
    this.actor = actor;
    this.pool = new LabelPoolService(db);
    this.scans = new ScanService(db);
  }

  /** The current place, or null before the first location scan. */
  public synchronized Location place() {
    return place;
  }

  public synchronized void place(Location l) {
    place = l;
    rackU = null;
  }

  /** The U for the next label (racks only); cleared after each label. */
  public synchronized void rackU(Integer u) {
    rackU = u;
  }

  public synchronized Integer rackU() {
    return rackU;
  }

  /** Rack face for the next labels: front (default), rear or both. */
  public synchronized void face(String f) {
    face = f == null || f.isBlank() ? "front" : f;
  }

  /** The optional sticky category: labels without one in their draft get it. */
  public synchronized void category(UUID c) {
    category = c;
  }

  /** The label scanned last (the note and photo go to it). */
  public synchronized String last() {
    return last;
  }

  /** One scanned or typed code. */
  public Outcome scan(String raw) {
    ScanResult r;
    try {
      r = scans.resolve(raw);
    } catch (HomelabInvException e) {
      return error(raw, e.getMessage());
    }
    try {
      return switch (r) {
        case ScanResult.LocationHit l -> {
          place(l.location());
          yield new Outcome(
              Kind.PLACE,
              true,
              "Place: " + l.location().code() + " " + l.location().name(),
              l.code(),
              null,
              null);
        }
        case ScanResult.PendingLabel p -> tag(p);
        case ScanResult.ItemHit h -> {
          Location here = place();
          yield new Outcome(
              Kind.ITEM,
              here != null,
              h.item().assetTag()
                  + " is an item."
                  + (here == null ? " Scan a location first." : " Move it here?"),
              h.item().assetTag(),
              h.item(),
              null);
        }
        case ScanResult.VoidedLabel v -> error(v.code(), v.text());
        case ScanResult.RetiredCode rc -> error(rc.code(), rc.text());
        case ScanResult.NeverIssued n -> error(n.code(), n.text());
        default -> error(r.code(), "Unknown code " + r.code());
      };
    } catch (HomelabInvException e) {
      return error(r.code(), e.getMessage());
    }
  }

  private static Outcome error(String code, String msg) {
    return new Outcome(Kind.ERROR, false, msg, code, null, null);
  }

  private Outcome tag(ScanResult.PendingLabel p) {
    Location here;
    Integer u;
    String f;
    UUID cat;
    synchronized (this) {
      here = place;
      u = rackU;
      f = face;
      cat = category;
    }
    if (here == null) {
      return error(p.code(), "Scan a location first, then the labels.");
    }
    Integer useU = here.isRack() ? u : null;
    UUID old = pool.tagAt(actor, p.code(), here.id(), useU, useU == null ? null : f);
    LabelDraft d = p.label().draft();
    if (cat != null && (d == null || d.text(LabelDraft.CATEGORY) == null)) {
      pool.setDraftFields(
          actor, List.of(p.code()), LabelDraft.empty().with(LabelDraft.CATEGORY, cat));
    }
    String from = null;
    if (old != null && !old.equals(here.id())) {
      from = db.jdbi().withHandle(h -> LocationService.get(h, old)).name();
    }
    synchronized (this) {
      rackU = null;
      last = p.code();
      tagged.add(p.code());
      places.add(here.id());
    }
    String at = here.name() + (useU == null ? "" : " U" + useU);
    String msg =
        from == null
            ? p.code() + " tagged at " + at
            : p.code() + " moved from " + from + " to " + at;
    if (p.notPrinted()) {
      msg += " (marked printed)";
    }
    return new Outcome(Kind.TAGGED, true, msg, p.code(), null, from);
  }

  /** The one-line note after a label (6.2): stored in that label's draft. */
  public void note(String code, String text) {
    if (text == null || text.isBlank()) {
      return;
    }
    pool.setDraftFields(
        actor, List.of(code), LabelDraft.empty().with(LabelDraft.NOTE, text.strip()));
  }

  /** "Move it here?" → Move: the item goes to the current place (normal Move). */
  public Item moveHere(Item item) {
    Location here = place();
    if (here == null) {
      throw new dev.homelabinv.core.error.ValidationException(
          "place_required", "location", "Scan a location first.");
    }
    return new ItemService(db).move(actor, List.of(item.id()), here.id(), null).get(0);
  }

  /** The labels tagged in this session, in scan order (Fill Them Now). */
  public synchronized List<String> tagged() {
    return List.copyOf(tagged);
  }

  /** "14 labels tagged in 3 places" (6.2 End). */
  public synchronized String summary() {
    return tagged.size()
        + (tagged.size() == 1 ? " label" : " labels")
        + " tagged in "
        + places.size()
        + (places.size() == 1 ? " place" : " places");
  }
}
