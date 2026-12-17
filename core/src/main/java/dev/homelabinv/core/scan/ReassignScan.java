package dev.homelabinv.core.scan;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.HomelabInvException;
import dev.homelabinv.core.repo.TagHistoryDao;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ReassignPlan;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.core.service.TagService;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Reassign scan mode (LABEL-REASSIGN.md 5.3), shared by the desktop and {@code inv scan --mode
 * reassign}: two scans per label move. Step 1 is the label to move (code X), step 2 the device's
 * current label (code Y) or a picked item; the move then runs at once with the session's defaults.
 * Anything that would need a decision in the Reassign dialog comes back as {@link Kind#DECIDE}.
 *
 * <p>Not a {@link ScanProcessor.Mode}: the processor's repeat filter would hide "same code twice",
 * and it answers retired codes before the mode sees them (DECISIONS.md).
 */
public final class ReassignScan {
  /** Which scan comes next. */
  public enum Step {
    LABEL,
    DEVICE
  }

  /** What a scan did. */
  public enum Kind {
    /** Step 1 accepted; now scan the device. */
    FIRST,
    /** The pair is done. */
    DONE,
    /** Error beep; the step stays as it was. */
    ERROR,
    /** Needs a person: open the Reassign dialog for {@code code} (and {@code to}, if known). */
    DECIDE
  }

  /** One finished pair. {@code prints}: items that need a label because of it. */
  public record Pair(
      UUID reassignmentId,
      String code,
      Item to,
      String toOldCode,
      String fate,
      Item from,
      String fromNewCode,
      List<UUID> prints) {
    /** "HL-000123 → Mouse B · HL-000200 retired · Mouse A is now HL-000512". */
    public String text() {
      StringBuilder b = new StringBuilder(code).append(" → ").append(to.name());
      if (toOldCode != null && fate != null) {
        b.append(" · ")
            .append(toOldCode)
            .append("pool".equals(fate) ? " back to the blank tags" : " " + fate);
      }
      if (from != null && fromNewCode != null) {
        b.append(" · ").append(from.name()).append(" is now ").append(fromNewCode);
      }
      return b.toString();
    }
  }

  /**
   * A scan's outcome. {@code code}: the label of the pair (X), {@code to}: B when known, {@code
   * plan}: the plan behind a DECIDE (null when there was none), {@code needsAck}: DECIDE because of
   * a warning to confirm (the sold-item warning).
   */
  public record Outcome(
      Kind kind,
      String message,
      String code,
      Item to,
      ReassignPlan plan,
      Pair pair,
      boolean needsAck) {}

  private final Database db;
  private final TagService tags;
  private final Actor actor;
  private ReassignRequest.OldCodeFate fate = ReassignRequest.OldCodeFate.RETIRE;
  private String reason;
  private Step step = Step.LABEL;
  private String first;
  private String firstText;
  private boolean firstSold;
  private boolean firstBlank;
  private final List<Pair> pairs = new ArrayList<>();
  private final Set<UUID> undone = new LinkedHashSet<>();

  public ReassignScan(Database db, Actor actor) {
    this.db = db;
    this.tags = new TagService(db);
    this.actor = actor;
  }

  public synchronized void fate(ReassignRequest.OldCodeFate f) {
    fate = f == null ? ReassignRequest.OldCodeFate.RETIRE : f;
  }

  public synchronized ReassignRequest.OldCodeFate fate() {
    return fate;
  }

  public synchronized void reason(String r) {
    reason = r;
  }

  public synchronized Step step() {
    return step;
  }

  /** The label waiting for its device (step 2), or null. */
  public synchronized String first() {
    return first;
  }

  /** "HL-000123 · Mouse A" for the banner at step 2. */
  public synchronized String firstText() {
    return firstText;
  }

  /** Esc: forget a half-done pair. */
  public synchronized void cancel() {
    step = Step.LABEL;
    first = null;
    firstText = null;
    firstSold = false;
    firstBlank = false;
  }

  /** The label at step 2 is on a sold item: any pair needs the Reassign dialog (3.1). */
  public synchronized boolean firstNeedsDecision() {
    return firstSold;
  }

  /** The label at step 2 is an unclaimed blank tag (a new item uses Claim Tag for it). */
  public synchronized boolean firstIsBlank() {
    return firstBlank;
  }

  /** One scanned code. */
  public synchronized Outcome scan(String raw) {
    try {
      return step == Step.LABEL ? label(raw) : device(raw);
    } catch (HomelabInvException e) {
      return error(e.getMessage());
    }
  }

  /** F4 at step 2: the device picked instead of scanned. */
  public synchronized Outcome pick(Item b) {
    if (step != Step.DEVICE) {
      return error("Scan the label to move first");
    }
    try {
      if (b.deletedAt() != null || b.archived()) {
        return error(b.name() + " isn't active. Pick an active item.");
      }
      return pair(b);
    } catch (HomelabInvException e) {
      return error(e.getMessage());
    }
  }

  private Outcome label(String raw) {
    TagService.CodeState s = tags.stateOf(raw);
    String code = s.code();
    switch (s) {
      case TagService.Owned o -> {
        first = code;
        firstText = code + " · " + o.item().name();
        firstSold = o.item().status() == Status.SOLD;
        firstBlank = false;
      }
      case TagService.Unclaimed u -> {
        first = code;
        firstText = code + " · blank tag";
        firstSold = false;
        firstBlank = true;
      }
      case TagService.NotAnItemCode n -> {
        return error(n.message());
      }
      default -> {
        // retired, voided, never issued: only an admin may use it, and only in the dialog
        String why =
            switch (s) {
              case TagService.Retired r -> code + " is retired";
              case TagService.Voided v -> code + " is a voided blank tag";
              default -> code + " was never issued";
            };
        return new Outcome(
            Kind.DECIDE, why + ": needs the Reassign dialog", code, null, null, null, false);
      }
    }
    step = Step.DEVICE;
    return new Outcome(
        Kind.FIRST,
        firstText + " · now scan the device's current label",
        code,
        null,
        null,
        null,
        false);
  }

  private Outcome device(String raw) {
    TagService.CodeState s = tags.stateOf(raw);
    if (s.code().equals(first)) {
      return error("That's the same label again. Scan the device's own current label.");
    }
    if (!(s instanceof TagService.Owned o)) {
      return error(
          (s.code().isEmpty() ? raw.strip() : s.code())
              + " isn't on any item. Scan the device's current label, or pick it.");
    }
    if (!o.active()) {
      return error(
          s.code()
              + " is on "
              + o.item().name()
              + ", which is "
              + (o.deleted() ? "deleted" : o.item().status().db())
              + ". Scan an active item's label.");
    }
    return pair(o.item());
  }

  private Outcome pair(Item b) {
    String x = first;
    if (firstSold) {
      cancel();
      ReassignPlan plan = tags.plan(actor, request(x, b));
      return new Outcome(
          Kind.DECIDE,
          x + " was on a sold item: confirm it in the Reassign dialog",
          x,
          b,
          plan,
          null,
          true);
    }
    ReassignRequest req = request(x, b);
    ReassignPlan plan = tags.plan(actor, req);
    if (!plan.ok() || plan.needsAck()) {
      cancel();
      return new Outcome(
          Kind.DECIDE,
          plan.ok() ? x + ": " + firstAck(plan) : plan.refusal().message(),
          x,
          b,
          plan,
          null,
          plan.ok());
    }
    TagService.ReassignResult r =
        tags.reassign(
            actor,
            req.withVersions(
                plan.from() == null ? null : plan.from().version(), plan.to().version()));
    cancel();
    Pair p = record(r);
    return new Outcome(Kind.DONE, p.text(), x, r.to(), r.plan(), p, false);
  }

  private ReassignRequest request(String x, Item b) {
    return ReassignRequest.move(x, b.id()).withFate(fate).withReason(reason);
  }

  /**
   * Mod+N at step 2: B is a new item with these Add Item fields; completes the pair (the caller
   * runs it off the UI thread). Throws like {@link TagService#reassign}.
   */
  public Item completeNew(
      String code, Map<String, ?> fields, Map<String, ?> custom, List<String> itemTags) {
    TagService.ReassignResult r =
        tags.reassign(
            actor,
            ReassignRequest.toNew(code, new ReassignRequest.NewItem(fields, custom, itemTags))
                .withReason(reason));
    synchronized (this) {
      if (code.equals(first)) {
        cancel();
      }
      record(r);
    }
    return r.to();
  }

  /** A reassignment made elsewhere for this session (the dialog opened for a pair). */
  public synchronized Pair record(TagService.ReassignResult r) {
    ReassignPlan p = r.plan();
    Set<UUID> ids = new LinkedHashSet<>();
    for (ReassignPlan.Print pr : p.prints()) {
      UUID id = pr.itemId() != null ? pr.itemId() : r.to() == null ? null : r.to().id();
      if (id != null) {
        ids.add(id);
      }
    }
    Pair pair =
        new Pair(
            r.reassignmentId(),
            p.code(),
            r.to(),
            p.toOldCode(),
            "swap".equals(p.mode()) ? null : p.oldCodeFate(),
            r.from(),
            "move".equals(p.mode()) ? p.fromNewCode() : null,
            List.copyOf(ids));
    pairs.add(pair);
    return pair;
  }

  /**
   * After the Reassign dialog finished a pair this session handed over: adds the newest
   * reassignment of {@code code} as a row (null when there is none new). Items that need a label:
   * an active old owner with a new code, and a new owner whose label isn't printed.
   */
  public Pair recordLatest(String code) {
    var latest =
        tags.reassignmentsForCode(code).stream()
            .filter(r -> r.undoneAt() == null)
            .max(java.util.Comparator.comparing(TagHistoryDao.Reassignment::createdAt));
    if (latest.isEmpty()) {
      return null;
    }
    TagHistoryDao.Reassignment r = latest.get();
    synchronized (this) {
      if (pairs.stream().anyMatch(p -> p.reassignmentId().equals(r.id()))) {
        return null;
      }
    }
    Item from = r.fromItemId() == null ? null : findAny(r.fromItemId());
    Item to = findAny(r.toItemId());
    if (to == null) {
      return null;
    }
    Set<UUID> ids = new LinkedHashSet<>();
    if (from != null && "move".equals(r.mode()) && from.deletedAt() == null && !from.archived()) {
      ids.add(from.id());
    }
    if (tags.labelInfo(to.id()).state() != TagService.LabelState.PRINTED) {
      ids.add(to.id());
    }
    Pair p =
        new Pair(
            r.id(),
            r.code(),
            to,
            r.toItemOldCode(),
            "swapped".equals(r.toItemOldCodeFate()) ? null : r.toItemOldCodeFate(),
            from,
            "move".equals(r.mode()) ? r.fromItemNewCode() : null,
            List.copyOf(ids));
    synchronized (this) {
      pairs.add(p);
    }
    return p;
  }

  private Item findAny(UUID id) {
    return db.jdbi()
        .withHandle(h -> new dev.homelabinv.core.repo.ItemDao(h).findAnyById(id).orElse(null));
  }

  /** Undo for one row. */
  public void undo(Pair p) {
    tags.undo(actor, p.reassignmentId());
    synchronized (this) {
      undone.add(p.reassignmentId());
    }
  }

  public synchronized boolean undone(Pair p) {
    return undone.contains(p.reassignmentId());
  }

  /** Finished pairs, oldest first (undone ones included; see {@link #undone}). */
  public synchronized List<Pair> pairs() {
    return List.copyOf(pairs);
  }

  /** How many labels moved and stayed moved. */
  public synchronized int moved() {
    return (int) pairs.stream().filter(p -> !undone.contains(p.reassignmentId())).count();
  }

  /** Items that now need a label, from pairs that weren't undone (5.3 Finish). */
  public synchronized List<UUID> toPrint() {
    Set<UUID> ids = new LinkedHashSet<>();
    for (Pair p : pairs) {
      if (!undone.contains(p.reassignmentId())) {
        ids.addAll(p.prints());
      }
    }
    return List.copyOf(ids);
  }

  private static String firstAck(ReassignPlan plan) {
    return plan.warnings().stream()
        .filter(ReassignPlan.Warning::needsAck)
        .map(ReassignPlan.Warning::text)
        .findFirst()
        .orElse("needs a decision");
  }

  private static Outcome error(String msg) {
    return new Outcome(Kind.ERROR, msg, null, null, null, null, false);
  }
}
