package dev.homelabinv.core.scan;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.HomelabInvException;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LinkService;
import dev.homelabinv.core.service.LoanService;
import dev.homelabinv.core.service.StatusService;
import dev.homelabinv.core.service.StockService;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Scan modes (SPEC 7.2), shared by the desktop and {@code inv scan}. Each call handles one code in
 * the current mode and says what happened, or which dialog the desktop must open.
 */
public final class ScanProcessor {
  /** The modes of 7.2. */
  public enum Mode {
    VIEW,
    MOVE,
    STATUS,
    CHECKOUT,
    PARENT,
    STOCK,
    PRINT,
    AUDIT,
    LINK,
    /** PENDING-LABELS 6.1: label and record each device. */
    FILL,
    /** PENDING-LABELS 6.2: stick labels on now, details later. */
    TAG_PLACE;

    public String label() {
      return switch (this) {
        case VIEW -> "View";
        case MOVE -> "Move";
        case STATUS -> "Status";
        case CHECKOUT -> "Check out / in";
        case PARENT -> "Add to parent";
        case STOCK -> "Stock";
        case PRINT -> "Print";
        case AUDIT -> "Audit";
        case LINK -> "Link";
        case FILL -> "Fill";
        case TAG_PLACE -> "Tag & Place";
      };
    }

    public static Mode parse(String s) {
      String k = s.trim().toUpperCase(Locale.ROOT).replace('-', '_');
      return switch (k) {
        case "CHECKIN", "CHECKOUT", "LEND", "LOAN" -> CHECKOUT;
        case "INTO", "ADD_TO_PARENT" -> PARENT;
        case "TAG_AND_PLACE", "TAGPLACE" -> TAG_PLACE;
        default -> valueOf(k);
      };
    }
  }

  /** What the UI should do next. */
  public enum Next {
    NONE,
    OPEN,
    /** A pending or not-printed label (PENDING-LABELS 5.1): open the Fill window. */
    FILL,
    UNKNOWN,
    PICK,
    LOAN_DIALOG,
    STATUS_DIALOG,
    STOCK_DIALOG,
    MISPLACED,
    /** A retired code (LABEL-REASSIGN 6.4): show where it was, error beep, nothing else. */
    RETIRED,
    /** A pending label in a mode that needs an item: "HL-… isn't an item yet · Fill…". */
    NOT_AN_ITEM,
    /** A thrown-away label (7.7): say why; admins may bring it back. */
    VOIDED,
    /** A code with our prefix that was never issued: "No label … has been printed." */
    NOT_ISSUED,
    /** A viewer scanned a pending label: read-only details (9.3). */
    LABEL_INFO,
    /** Audit: "Unused label found" (7.7): Fill… · Set draft location here · Void. */
    UNUSED_LABEL,
    /** Fill mode: show the quick form for {@code result()} (6.1). */
    FILL_FORM,
    /** Tag &amp; Place: an item was scanned, "Move it here?" (6.2). */
    MOVE_HERE,
    /** A number only that several codes have (7.2): pick one, then scan it again. */
    PICK_CODE
  }

  /** One scan's outcome. {@code ok} false = error beep. {@code ignored} = a repeat within 2 s. */
  public record Outcome(
      boolean ok, boolean ignored, String message, ScanResult result, Next next, Item item) {
    static Outcome ok(String msg, ScanResult r, Item i) {
      return new Outcome(true, false, msg, r, Next.NONE, i);
    }

    static Outcome fail(String msg, ScanResult r) {
      return new Outcome(false, false, msg, r, Next.NONE, null);
    }

    static Outcome next(boolean ok, String msg, ScanResult r, Next n, Item i) {
      return new Outcome(ok, false, msg, r, n, i);
    }
  }

  /** A move that can be undone: where the item was before. */
  public record Moved(Item before, String to) {}

  /** A label tagged in Move mode (5.1): its draft place before, to undo. */
  public record Tagged(String code, UUID before, Integer beforeU, String beforeFace, String to) {}

  private final Database db;
  private final ScanService scans;
  private final ItemService items;
  private final LongSupplier clock;
  private Actor actor;
  private Mode mode = Mode.VIEW;
  private Location moveTarget;
  private Item parentTarget;
  private Status statusTarget;
  private UUID auditSession;
  private dev.homelabinv.core.domain.LinkType linkType;
  private Item linkFirst;
  private final List<Item> alsoMove = new java.util.ArrayList<>();
  private String borrower;
  private BigDecimal stockDelta;
  private String lastCode;
  private long lastAt;
  private final Deque<Object> moved = new ArrayDeque<>();
  private FillScan fill;
  private TagPlaceScan tagPlace;

  public ScanProcessor(Database db, Actor actor) {
    this(db, actor, System::currentTimeMillis);
  }

  public ScanProcessor(Database db, Actor actor, LongSupplier clockMillis) {
    this.db = db;
    this.actor = actor;
    this.scans = new ScanService(db);
    this.items = new ItemService(db);
    this.clock = clockMillis;
  }

  public void actor(Actor a) {
    this.actor = a;
  }

  public Mode mode() {
    return mode;
  }

  /** Changes mode; targets of the old mode are cleared. Esc = {@code mode(VIEW)}. */
  public void mode(Mode m) {
    mode = m;
    moveTarget = null;
    parentTarget = null;
    linkFirst = null;
    alsoMove.clear();
    moved.clear();
    lastCode = null;
    fill = m == Mode.FILL ? new FillScan(db, actor) : null;
    tagPlace = m == Mode.TAG_PLACE ? new TagPlaceScan(db, actor) : null;
  }

  /** The Fill mode session (null in other modes). */
  public FillScan fillSession() {
    return fill;
  }

  /** The Tag &amp; Place session (null in other modes). */
  public TagPlaceScan tagPlaceSession() {
    return tagPlace;
  }

  public Location moveTarget() {
    return moveTarget;
  }

  public Item parentTarget() {
    return parentTarget;
  }

  public Status statusTarget() {
    return statusTarget;
  }

  public void statusTarget(Status s) {
    statusTarget = s;
  }

  public void moveTarget(Location l) {
    moveTarget = l;
  }

  public void parentTarget(Item i) {
    parentTarget = i;
  }

  /** SPEC-MENUS 9.2: the link type of Link mode; changing it starts a new group. */
  public void linkType(dev.homelabinv.core.domain.LinkType t) {
    linkType = t;
    linkFirst = null;
  }

  public dev.homelabinv.core.domain.LinkType linkType() {
    return linkType;
  }

  /** The first item of the current Link group, or null. */
  public Item linkFirst() {
    return linkFirst;
  }

  /** Esc in Link mode ends the group; the next item scanned starts a new one. */
  public void endLinkGroup() {
    linkFirst = null;
  }

  public void auditSession(UUID id) {
    auditSession = id;
  }

  public UUID auditSession() {
    return auditSession;
  }

  /** CLI: lend scanned items to this borrower without a dialog. */
  public void borrower(String b) {
    borrower = b;
  }

  /** CLI: apply this stock change to scanned consumables without a dialog. */
  public void stockDelta(BigDecimal d) {
    stockDelta = d;
  }

  public List<Moved> moved() {
    return moved.stream().filter(Moved.class::isInstance).map(Moved.class::cast).toList();
  }

  /** True when Move mode has something to undo (a move or a tagged label). */
  public boolean canUndo() {
    return !moved.isEmpty();
  }

  /** A short text for the status bar badge / banner. */
  public String banner() {
    return switch (mode) {
      case MOVE ->
          moveTarget == null ? "Scan the destination location" : "Moving to " + moveTarget.code();
      case FILL ->
          fill != null && fill.next() != null
              ? "Fill · Next: " + fill.next()
              : "Fill · Scan a pending label";
      case TAG_PLACE ->
          tagPlace != null && tagPlace.place() != null
              ? "Tagging at " + tagPlace.place().code()
              : "Scan the place first";
      case PARENT ->
          parentTarget == null ? "Scan the parent item" : "Adding to " + parentTarget.assetTag();
      case STATUS -> statusTarget == null ? "Pick a status" : "Setting " + statusTarget.db();
      case LINK ->
          linkType == null
              ? "Pick a link type"
              : linkFirst == null
                  ? "Scan the first item"
                  : linkFirst.assetTag() + " " + linkType.nameForward() + " …";
      default -> mode.label();
    };
  }

  public Outcome handle(String raw) {
    alsoMove.clear();
    String code = ScanService.normalise(raw);
    long now = clock.getAsLong();
    if (code.equals(lastCode) && now - lastAt < 2000) {
      return new Outcome(true, true, "Repeat scan ignored", null, Next.NONE, null);
    }
    lastCode = code;
    lastAt = now;
    try {
      return dispatch(code);
    } catch (HomelabInvException e) {
      return Outcome.fail(e.getMessage(), null);
    }
  }

  private Outcome dispatch(String code) {
    if (mode == Mode.AUDIT) {
      if (auditSession == null) {
        return Outcome.fail("No audit open", null);
      }
      AuditService.ScanOutcome a = new AuditService(db).scan(actor, auditSession, code);
      if (a.isUnusedLabel()) {
        // PENDING-LABELS 7.7: never expected, "Unused label found", error beep
        return Outcome.next(false, a.unusedLabel(), scans.resolve(code), Next.UNUSED_LABEL, null);
      }
      if (a.isOldLabel()) {
        // LABEL-REASSIGN 6.4: "Old label found" in the audit, error beep
        return Outcome.next(
            false, "Old label found: " + a.oldLabel(), scans.resolve(code), Next.RETIRED, null);
      }
      ScanResult r =
          a.item() == null ? new ScanResult.Unknown(code) : new ScanResult.ItemHit(code, a.item());
      return switch (a.result()) {
        case "found" ->
            Outcome.ok("Found " + a.item().assetTag() + " " + a.item().name(), r, a.item());
        case "misplaced" ->
            Outcome.next(
                false,
                a.item().assetTag() + " belongs in " + a.livesIn(),
                r,
                Next.MISPLACED,
                a.item());
        case "duplicate" ->
            new Outcome(false, true, "Already scanned: " + code, r, Next.NONE, a.item());
        default -> Outcome.next(false, "Unknown code " + code, r, Next.UNKNOWN, null);
      };
    }
    if (mode == Mode.FILL) {
      return fill(code);
    }
    if (mode == Mode.TAG_PLACE) {
      return tagPlace(code);
    }
    ScanResult r = scans.resolve(code);
    switch (r) {
      case ScanResult.PendingLabel p -> {
        return pending(p);
      }
      case ScanResult.VoidedLabel v -> {
        return Outcome.next(false, v.text(), r, Next.VOIDED, null);
      }
      case ScanResult.NeverIssued n -> {
        return Outcome.next(false, n.text(), r, Next.NOT_ISSUED, null);
      }
      case ScanResult.Ambiguous a -> {
        return Outcome.next(
            true,
            a.codes().size() + " codes end in " + a.code() + ": " + String.join(", ", a.codes()),
            r,
            Next.PICK_CODE,
            null);
      }

      case ScanResult.Unknown u -> {
        return Outcome.next(false, "Unknown code " + u.code(), r, Next.UNKNOWN, null);
      }
      case ScanResult.RetiredCode rc -> {
        return Outcome.next(false, rc.text(), r, Next.RETIRED, null);
      }
      case ScanResult.MultipleItems m -> {
        return Outcome.next(
            true, m.items().size() + " items with serial " + m.code(), r, Next.PICK, null);
      }
      default -> {}
    }
    return switch (mode) {
      case VIEW ->
          Outcome.next(
              true,
              describe(r) + filledNote(r),
              r,
              Next.OPEN,
              r instanceof ScanResult.ItemHit h ? h.item() : null);
      case MOVE -> move(r);
      case PARENT -> parent(r);
      case STATUS -> status(r);
      case CHECKOUT -> checkout(r);
      case STOCK -> stock(r);
      case PRINT -> print(r);
      case LINK -> link(r);
      case AUDIT, FILL, TAG_PLACE -> throw new IllegalStateException();
    };
  }

  /** 5.1: what a pending (or not-printed) label does in the current mode. */
  private Outcome pending(ScanResult.PendingLabel p) {
    String code = p.code();
    boolean editor =
        dev.homelabinv.core.service.Permissions.allowed(
            actor.role(), dev.homelabinv.core.domain.Action.EDIT_ITEMS);
    return switch (mode) {
      case VIEW -> {
        if (!editor) {
          yield Outcome.next(
              true,
              code + " · Waiting to be filled. Ask an editor to fill it.",
              p,
              Next.LABEL_INFO,
              null);
        }
        yield Outcome.next(
            true,
            p.notPrinted()
                ? code + " isn't recorded as printed. Fill it anyway?"
                : code + " · waiting to be filled",
            p,
            Next.FILL,
            null);
      }
      case MOVE -> tagHere(p);
      default -> Outcome.next(false, notAnItem(code), p, Next.NOT_AN_ITEM, null);
    };
  }

  /** "HL-000612 isn't an item yet · Fill…" (5.1, every mode that needs an item). */
  public static String notAnItem(String code) {
    return code + " isn't an item yet · Fill…";
  }

  /** Move mode with a target: the label's draft location becomes the target (5.1). */
  private Outcome tagHere(ScanResult.PendingLabel p) {
    if (moveTarget == null) {
      return Outcome.fail("Scan the destination location first", p);
    }
    dev.homelabinv.core.service.LabelDraft d = p.label().draft();
    Integer u = d == null ? null : d.integer(dev.homelabinv.core.service.LabelDraft.RACK_U);
    String face = d == null ? null : d.text(dev.homelabinv.core.service.LabelDraft.RACK_FACE);
    UUID before =
        new dev.homelabinv.core.service.LabelPoolService(db)
            .tagAt(actor, p.code(), moveTarget.id(), null, null);
    moved.push(new Tagged(p.code(), before, u, face, moveTarget.code()));
    return Outcome.ok(
        p.code() + " tagged at " + moveTarget.name() + " (still waiting to be filled)", p, null);
  }

  /** VIEW: "Filled from a pending label on 2026-12-12" for an item that was one (5.1). */
  private String filledNote(ScanResult r) {
    if (!(r instanceof ScanResult.ItemHit h)) {
      return "";
    }
    var l = new dev.homelabinv.core.service.LabelPoolService(db).find(h.item().assetTag());
    if (l.isEmpty()
        || l.get().state() != dev.homelabinv.core.service.LabelPoolService.State.FILLED
        || !h.item().id().equals(l.get().filledItemId())
        || l.get().filledAt() == null) {
      return "";
    }
    return " · Filled from a pending label on "
        + java.time.LocalDate.ofInstant(l.get().filledAt(), java.time.ZoneOffset.UTC);
  }

  private Outcome fill(String code) {
    FillScan.Outcome o = fill.scan(code);
    ScanResult r =
        o.prefill() != null
            ? new ScanResult.PendingLabel(o.code(), o.prefill().label())
            : o.item() != null
                ? new ScanResult.ItemHit(o.code(), o.item())
                : new ScanResult.Unknown(o.code() == null ? code : o.code());
    return switch (o.kind()) {
      case FORM -> Outcome.next(true, o.message(), r, Next.FILL_FORM, null);
      case ITEM -> Outcome.next(true, o.message(), r, Next.OPEN, o.item());
      case LOCATION -> Outcome.ok(o.message(), r, null);
      case UNKNOWN -> Outcome.next(false, o.message(), r, Next.UNKNOWN, null);
      case ERROR -> Outcome.fail(o.message(), r);
    };
  }

  private Outcome tagPlace(String code) {
    TagPlaceScan.Outcome o = tagPlace.scan(code);
    ScanResult r =
        o.item() != null
            ? new ScanResult.ItemHit(o.code(), o.item())
            : new ScanResult.Unknown(o.code() == null ? code : o.code());
    return switch (o.kind()) {
      case PLACE, TAGGED -> Outcome.ok(o.message(), r, null);
      case ITEM -> Outcome.next(o.ok(), o.message(), r, Next.MOVE_HERE, o.item());
      case ERROR -> Outcome.fail(o.message(), r);
    };
  }

  static String describe(ScanResult r) {
    return switch (r) {
      case ScanResult.ItemHit h -> h.item().assetTag() + " " + h.item().name();
      case ScanResult.LocationHit l -> l.location().code() + " " + l.location().name();
      case ScanResult.ConnectionHit c -> "Cable " + (c.label() == null ? c.code() : c.label());
      default -> r.code();
    };
  }

  private Outcome move(ScanResult r) {
    if (r instanceof ScanResult.LocationHit l) {
      moveTarget = l.location();
      return Outcome.ok("Moving to " + moveTarget.code(), r, null);
    }
    if (!(r instanceof ScanResult.ItemHit h)) {
      return Outcome.fail("Scan an item or a location", r);
    }
    if (moveTarget == null) {
      return Outcome.fail("Scan the destination location first", r);
    }
    Item before = h.item();
    Item after = items.move(actor, List.of(before.id()), moveTarget.id(), null).get(0);
    moved.push(new Moved(before, moveTarget.code()));
    // FIXES F-04: linked items that move together: "always" ones move now, ticked ones are
    // offered ("Also move HL-000231", Enter); the offer lapses with the next scan
    alsoMove.clear();
    StringBuilder msg = new StringBuilder(before.assetTag() + " → " + moveTarget.code());
    for (LinkService.Offer o : new LinkService(db).offers(List.of(before.id()), true)) {
      Item other = o.link().other();
      if (moveTarget.id().equals(other.locationId())) {
        continue;
      }
      if (o.always()) {
        moved.push(new Moved(other, moveTarget.code()));
        items.move(actor, List.of(other.id()), moveTarget.id(), null);
        msg.append(", ").append(other.assetTag()).append(" too");
      } else if (o.ticked()) {
        alsoMove.add(other);
      }
    }
    if (!alsoMove.isEmpty()) {
      msg.append(" · Also move ")
          .append(String.join(", ", alsoMove.stream().map(Item::assetTag).toList()))
          .append("? Enter");
    }
    return Outcome.ok(msg.toString(), r, after);
  }

  /** Linked items offered after the last Move scan (empty when none). */
  public List<Item> alsoMove() {
    return List.copyOf(alsoMove);
  }

  /** Accepts the "Also move" offer: moves those items to the move target too. */
  public List<Item> acceptAlsoMove() {
    if (alsoMove.isEmpty() || moveTarget == null) {
      return List.of();
    }
    List<Item> out = new java.util.ArrayList<>();
    for (Item i : alsoMove) {
      moved.push(new Moved(i, moveTarget.code()));
      out.addAll(items.move(actor, List.of(i.id()), moveTarget.id(), null));
    }
    alsoMove.clear();
    return out;
  }

  /**
   * Undoes the last move or label tag of this Move session (5.1 toast "Undo"). Returns what
   * happened, or null when there was nothing to undo.
   */
  public String undoLast() {
    Object top = moved.peek();
    if (top == null) {
      return null;
    }
    if (top instanceof Tagged t) {
      moved.poll();
      new dev.homelabinv.core.service.LabelPoolService(db)
          .tagAt(
              actor, t.code(), t.before(), t.before() == null ? null : t.beforeU(), t.beforeFace());
      return t.code() + " is back where it was tagged before";
    }
    Item i = undoLastMove();
    return i == null ? null : i.assetTag() + " is back";
  }

  /** Undoes the last move of this Move session. Returns the item, or null when nothing to undo. */
  public Item undoLastMove() {
    if (!(moved.peek() instanceof Moved m)) {
      return null;
    }
    moved.poll();
    Item b = m.before();

    if (b.parentId() != null) {
      return items.putInto(actor, b.parentId(), List.of(b.id()), b.slot()).get(0);
    }
    ItemService.RackPos pos =
        b.rackUStart() == null
            ? null
            : new ItemService.RackPos(b.rackUStart(), b.rackUHeight(), b.rackFace());
    return items.move(actor, List.of(b.id()), b.locationId(), pos).get(0);
  }

  private Outcome parent(ScanResult r) {
    if (!(r instanceof ScanResult.ItemHit h)) {
      return Outcome.fail("Scan items: the parent first, then what goes inside", r);
    }
    if (parentTarget == null) {
      parentTarget = h.item();
      return Outcome.ok(
          "Adding to " + parentTarget.assetTag() + " " + parentTarget.name(), r, parentTarget);
    }
    if (parentTarget.id().equals(h.item().id())) {
      return Outcome.fail("That is the parent", r);
    }
    Item child = items.putInto(actor, parentTarget.id(), List.of(h.item().id()), null).get(0);
    return Outcome.ok(child.assetTag() + " inside " + parentTarget.assetTag(), r, child);
  }

  private Outcome status(ScanResult r) {
    if (!(r instanceof ScanResult.ItemHit h)) {
      return Outcome.fail("Scan an item", r);
    }
    if (statusTarget == null) {
      return Outcome.fail("Pick the target status first", r);
    }
    StatusService ss = new StatusService(db);
    StatusService.Requirements req = ss.requirements(actor, h.item().id(), statusTarget);
    boolean needsInput =
        req.overrideNeeded()
            || req.fields().stream().anyMatch(f -> f.required() && f.defaultValue() == null)
            || (req.cascades() && !req.children().isEmpty());
    if (needsInput) {
      return Outcome.next(
          true, h.item().assetTag() + ": more details needed", r, Next.STATUS_DIALOG, h.item());
    }
    Item i = h.item();
    Item after =
        ss.change(
                actor,
                new StatusService.Change(
                    i.id(), i.version(), statusTarget, Map.of(), false, null, null))
            .item();
    return Outcome.ok(i.assetTag() + " → " + statusTarget.db(), r, after);
  }

  private Outcome checkout(ScanResult r) {
    if (!(r instanceof ScanResult.ItemHit h)) {
      return Outcome.fail("Scan an item", r);
    }
    LoanService loans = new LoanService(db);
    Item i = h.item();
    boolean open = loans.forItem(i.id()).stream().anyMatch(l -> l.open());
    if (open) {
      Item back = loans.giveBack(actor, i, null, null).item();
      return Outcome.ok(i.assetTag() + " returned", r, back);
    }
    if (borrower != null) {
      Item out = loans.lend(actor, i, borrower, null, null).item();
      return Outcome.ok(i.assetTag() + " lent to " + borrower, r, out);
    }
    return Outcome.next(true, i.assetTag() + ": who borrows it?", r, Next.LOAN_DIALOG, i);
  }

  private Outcome stock(ScanResult r) {
    if (!(r instanceof ScanResult.ItemHit h) || !h.item().consumable()) {
      return Outcome.fail("Scan a consumable", r);
    }
    if (stockDelta != null) {
      Item after =
          new StockService(db)
              .move(
                  actor,
                  h.item().id(),
                  stockDelta,
                  stockDelta.signum() < 0 ? "used" : "purchase",
                  "scan");
      return Outcome.ok(
          h.item().assetTag() + " now " + after.quantity().stripTrailingZeros().toPlainString(),
          r,
          after);
    }
    return Outcome.next(
        true, h.item().assetTag() + " " + h.item().name(), r, Next.STOCK_DIALOG, h.item());
  }

  private Outcome link(ScanResult r) {
    if (!(r instanceof ScanResult.ItemHit h)) {
      return Outcome.fail("Scan items: the first, then everything it links to", r);
    }
    if (linkType == null) {
      return Outcome.fail("Pick the link type first", r);
    }
    if (linkFirst == null) {
      linkFirst = h.item();
      return Outcome.ok(
          "Linking to " + linkFirst.assetTag() + " " + linkFirst.name(), r, linkFirst);
    }
    if (linkFirst.id().equals(h.item().id())) {
      return Outcome.fail("That is the first item", r);
    }
    new LinkService(db).link(actor, linkFirst.id(), h.item().id(), linkType.code(), null);
    return Outcome.ok(
        linkFirst.assetTag() + " " + linkType.nameForward() + " " + h.item().assetTag(),
        r,
        h.item());
  }

  private Outcome print(ScanResult r) {
    PrintService ps = new PrintService(db);
    var p = ps.printer((String) null);
    PrintService.Target t;
    if (r instanceof ScanResult.ItemHit h) {
      t = ps.itemTargets(List.of(h.item())).get(0);
    } else if (r instanceof ScanResult.LocationHit l) {
      t = ps.locationTarget(l.location());
    } else {
      return Outcome.fail("Scan an item or a location", r);
    }
    PrintService.Outcome o = ps.print(actor, p, null, List.of(t), 1);
    return Outcome.ok(
        t.code() + (o.jobId() != null ? " queued for " + p.agentName() : " printed on " + p.name()),
        r,
        null);
  }
}
