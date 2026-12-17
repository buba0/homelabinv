package dev.homelabinv.core.scan;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.scan.ScanProcessor.Mode;
import dev.homelabinv.core.scan.ScanProcessor.Next;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.BatchRequest;
import dev.homelabinv.core.service.LabelPoolService.State;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** PENDING-LABELS.md 5.1, 6.1, 6.2, 7.7: scanning a pending label in every state and mode. */
class PendingLabelScanIT {
  static TestDb t;
  static LabelPoolService pool;
  static ItemService items;
  static Location home;
  static Location room;
  static Location shelf;
  static Location rack;
  static final AtomicLong clock = new AtomicLong(5_000_000);

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("pendscan");
    pool = new LabelPoolService(t.db);
    items = new ItemService(t.db);
    LocationService ls = new LocationService(t.db);
    home =
        ls.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    room =
        ls.create(
            t.editor,
            new LocationInput(
                "Lab", "LAB", LocationType.ROOM, home.id(), null, null, null, false, null));
    shelf =
        ls.create(
            t.editor,
            new LocationInput(
                "Shelf 2", "SH2", LocationType.SHELF, room.id(), null, null, null, false, null));
    rack =
        ls.create(
            t.editor,
            new LocationInput(
                "Rack A", "RACKA", LocationType.RACK, room.id(), 42, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static List<String> labels(int n, boolean printed) {
    return pool.reserve(t.editor, new BatchRequest(n, null, 1, null, null, null, null, printed))
        .codes();
  }

  static ScanProcessor proc(Actor a) {
    return new ScanProcessor(t.db, a, () -> clock.addAndGet(5000));
  }

  static Map<String, Object> fields(String name) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Tool");
    f.put("location_id", home.id());
    return f;
  }

  static int itemCount() {
    return t.count("SELECT COUNT(*) FROM items");
  }

  @Test
  void viewModeByState() {
    List<String> c = labels(3, true);
    String reserved = labels(1, false).get(0);
    ScanProcessor p = proc(t.editor);
    // pending: the Fill window
    ScanProcessor.Outcome o = p.handle(c.get(0));
    assertThat(o.next()).isEqualTo(Next.FILL);
    assertThat(o.ok()).isTrue();
    assertThat(o.result()).isInstanceOf(ScanResult.PendingLabel.class);
    assertThat(((ScanResult.PendingLabel) o.result()).state()).isEqualTo(State.PENDING);
    // not printed: still the Fill window, which asks "Fill it anyway?"
    o = p.handle(reserved);
    assertThat(o.next()).isEqualTo(Next.FILL);
    assertThat(((ScanResult.PendingLabel) o.result()).notPrinted()).isTrue();
    assertThat(o.message()).contains("isn't recorded as printed");
    // a viewer sees read-only details
    o = proc(t.viewer).handle(c.get(1));
    assertThat(o.next()).isEqualTo(Next.LABEL_INFO);
    assertThat(o.message()).contains("Ask an editor to fill it");
    // voided: says why
    pool.voidLabels(t.editor, List.of(c.get(2)), LabelPoolService.VoidReason.LOST, null);
    o = p.handle(c.get(2));
    assertThat(o.next()).isEqualTo(Next.VOIDED);
    assertThat(o.ok()).isFalse();
    assertThat(o.message()).contains(c.get(2)).contains("thrown away").contains("(lost)");
    // never issued: a code with our prefix nobody has
    String prefix = c.get(0).substring(0, c.get(0).indexOf('-'));
    o = p.handle(prefix + "-987654");
    assertThat(o.next()).isEqualTo(Next.NOT_ISSUED);
    assertThat(o.message()).isEqualTo("No label " + prefix + "-987654 has been printed.");
    // junk stays unknown
    assertThat(p.handle("ZZQ-1").next()).isEqualTo(Next.UNKNOWN);
    // filled: opens the item, with where it came from
    Item it =
        pool.fill(t.editor, c.get(1), fields("Filled switch"), Map.of(), List.of(), false).item();
    o = p.handle(c.get(1));
    assertThat(o.next()).isEqualTo(Next.OPEN);
    assertThat(o.item().id()).isEqualTo(it.id());
    assertThat(o.message()).contains("Filled from a pending label on");
    // typed forms of 5.1 resolve the same label
    String num = c.get(0).substring(c.get(0).indexOf('-') + 1).replaceFirst("^0+", "");
    assertThat(p.handle(prefix.toLowerCase() + num).next()).isEqualTo(Next.FILL);
  }

  @Test
  void moveModeTagsTheDraftLocationWithUndo() {
    String code = labels(1, true).get(0);
    int before = itemCount();
    ScanProcessor p = proc(t.editor);
    p.mode(Mode.MOVE);
    assertThat(p.handle(code).ok()).isFalse(); // no target yet
    p.handle("HOME-LAB-RACKA");
    ScanProcessor.Outcome o = p.handle(code);
    assertThat(o.ok()).as(o.message()).isTrue();
    assertThat(o.message()).isEqualTo(code + " tagged at Rack A (still waiting to be filled)");
    LabelPoolService.Label l = pool.find(code).orElseThrow();
    assertThat(l.state()).isEqualTo(State.PENDING);
    assertThat(l.draftLocationId()).isEqualTo(rack.id());
    assertThat(itemCount()).isEqualTo(before);
    assertThat(p.canUndo()).isTrue();
    assertThat(p.undoLast()).contains(code);
    assertThat(pool.find(code).orElseThrow().draftLocationId()).isNull();
    assertThat(p.canUndo()).isFalse();
  }

  @Test
  void modesThatNeedAnItemRefuse() {
    String code = labels(1, true).get(0);
    for (Mode m :
        List.of(Mode.STATUS, Mode.CHECKOUT, Mode.PARENT, Mode.STOCK, Mode.PRINT, Mode.LINK)) {
      ScanProcessor p = proc(t.editor);
      p.mode(m);
      ScanProcessor.Outcome o = p.handle(code);
      assertThat(o.ok()).as(m.name()).isFalse();
      assertThat(o.next()).as(m.name()).isEqualTo(Next.NOT_AN_ITEM);
      assertThat(o.message()).isEqualTo(code + " isn't an item yet · Fill…");
    }
    assertThat(pool.find(code).orElseThrow().state()).isEqualTo(State.PENDING);
  }

  @Test
  void auditUnusedLabelFound() {
    String code = labels(1, true).get(0);
    String other = labels(1, true).get(0);
    Location bin =
        new LocationService(t.db)
            .create(
                t.editor,
                new LocationInput(
                    "Bin 9", "BIN9", LocationType.SHELF, room.id(), null, null, null, false, null));
    // a pending label with a draft location in the audited place is not expected
    pool.tagAt(t.editor, code, bin.id(), null, null);
    items.create(
        t.editor,
        Map.of("name", "Bin box", "category", "Tool", "location_id", bin.id()),
        Map.of(),
        List.of());
    AuditService audits = new AuditService(t.db);
    AuditService.Session s = audits.start(t.editor, bin.id(), false);
    assertThat(audits.state(s.id()).expectedTotal()).isEqualTo(1);
    ScanProcessor p = proc(t.editor);
    p.mode(Mode.AUDIT);
    p.auditSession(s.id());
    ScanProcessor.Outcome o = p.handle(other);
    assertThat(o.ok()).isFalse();
    assertThat(o.next()).isEqualTo(Next.UNUSED_LABEL);
    assertThat(o.message()).startsWith("Unused label found at HOME-LAB-BIN9").contains(other);
    var st = audits.state(s.id());
    assertThat(st.problems())
        .extracting(AuditService.ScanOutcome::result)
        .containsExactly("unused_label");
    assertThat(st.expectedTotal()).isEqualTo(1);
    // Set draft location here
    audits.tagHere(t.editor, s.id(), other);
    assertThat(pool.find(other).orElseThrow().draftLocationId()).isEqualTo(bin.id());

    AuditService.Summary sum = audits.finish(t.editor, s.id());
    assertThat(sum.unusedLabels()).isEqualTo(1);
    assertThat(sum.unknown()).isZero();
    assertThat(sum.missing()).hasSize(1); // the box; the labels are never missing
  }

  @Test
  void fillModeQueueStickyFieldsAndSummary() {
    List<String> c = labels(4, true);
    pool.saveDraft(
        t.editor,
        c.get(1),
        LabelDraft.empty().with(LabelDraft.NAME, "From draft").with(LabelDraft.LOCATION, rack.id()),
        null);
    ScanProcessor p = proc(t.editor);
    p.mode(Mode.FILL);
    assertThat(Mode.parse("fill")).isEqualTo(Mode.FILL);
    FillScan f = p.fillSession();
    f.queue(List.of(c.get(2), c.get(0), c.get(1), c.get(3)));
    assertThat(f.next()).isEqualTo(c.get(0));
    assertThat(p.banner()).isEqualTo("Fill · Next: " + c.get(0));
    // sticky: a location scan sets the location; category set by hand, status unpinned
    assertThat(p.handle("HOME-LAB-SH2").ok()).isTrue();
    assertThat(f.sticky(FillScan.LOCATION)).isEqualTo(shelf.id());
    f.sticky(FillScan.CATEGORY, "Tool");
    f.sticky(FillScan.STATUS, "spare");
    f.pin(FillScan.STATUS, false);
    // the first label: sticky fields filled in
    ScanProcessor.Outcome o = p.handle(c.get(0));
    assertThat(o.next()).isEqualTo(Next.FILL_FORM);
    FillScan.Outcome fo = f.open(c.get(0));
    assertThat(fo.prefill().fields())
        .containsEntry("location_id", shelf.id())
        .containsEntry("category_id", "Tool");
    Map<String, Object> form = new HashMap<>(fo.prefill().fields());
    form.put("name", "Disk 1");
    form.put("serial_number", "SER-FILL-1");
    Item one = f.fill(c.get(0), form, Map.of(), List.of(), "box 3").item();
    assertThat(one.assetTag()).isEqualTo(c.get(0));
    assertThat(one.status().db()).isEqualTo("spare");
    assertThat(f.sticky(FillScan.STATUS)).isNull(); // unpinned: cleared
    assertThat(f.sticky(FillScan.CATEGORY)).isEqualTo("Tool"); // pinned: kept
    assertThat(f.next()).isEqualTo(c.get(1));
    // the draft wins over the sticky location
    fo = f.open(c.get(1));
    assertThat(fo.prefill().fields())
        .containsEntry("name", "From draft")
        .containsEntry("location_id", rack.id().toString());
    f.saveDraft(c.get(1), Map.of("name", "Still a draft"), Map.of(), null);
    assertThat(pool.find(c.get(1)).orElseThrow().draft().text(LabelDraft.NAME))
        .isEqualTo("Still a draft");
    assertThat(f.next()).isEqualTo(c.get(2));
    assertThat(f.skip()).isEqualTo(c.get(3));
    // other things: an item opens read-only, a voided label errors
    o = p.handle(one.assetTag());
    assertThat(o.next()).isEqualTo(Next.OPEN);
    assertThat(o.message()).contains("already an item");
    pool.voidLabels(t.editor, List.of(c.get(3)), LabelPoolService.VoidReason.DAMAGED, null);
    assertThat(p.handle(c.get(3)).ok()).isFalse();
    assertThat(f.summary()).isEqualTo("1 filled, 1 saved as draft, 1 skipped");
    // undo from the log
    f.undo(c.get(0));
    assertThat(pool.find(c.get(0)).orElseThrow().state()).isEqualTo(State.PENDING);
    assertThat(f.filled()).isZero();
    // a viewer can't fill
    FillScan viewer = new FillScan(t.db, t.viewer);
    assertThat(viewer.scan(c.get(2)).kind()).isEqualTo(FillScan.Kind.ERROR);
  }

  @Test
  void tagAndPlaceWritesDraftsOnly() {
    List<String> c = labels(3, true);
    String notPrinted = labels(1, false).get(0);
    int before = itemCount();
    ScanProcessor p = proc(t.editor);
    p.mode(Mode.parse("tag-place"));
    assertThat(p.mode()).isEqualTo(Mode.TAG_PLACE);
    TagPlaceScan s = p.tagPlaceSession();
    assertThat(p.handle(c.get(0)).ok()).isFalse(); // no place yet
    assertThat(p.handle("HOME-LAB-SH2").message()).contains("HOME-LAB-SH2");
    assertThat(p.handle(c.get(0)).message()).isEqualTo(c.get(0) + " tagged at Shelf 2");
    s.note(c.get(0), "Dell box, left");
    // a rack: the U goes with the next label only
    p.handle("HOME-LAB-RACKA");
    s.rackU(12);
    assertThat(p.handle(c.get(1)).message()).isEqualTo(c.get(1) + " tagged at Rack A U12");
    assertThat(s.rackU()).isNull();
    LabelDraft d1 = pool.find(c.get(1)).orElseThrow().draft();
    assertThat(d1.integer(LabelDraft.RACK_U)).isEqualTo(12);
    assertThat(d1.text(LabelDraft.RACK_FACE)).isEqualTo("front");
    // already tagged elsewhere: the old place is in the log
    ScanProcessor.Outcome o = p.handle(c.get(0));
    assertThat(o.message()).isEqualTo(c.get(0) + " moved from Shelf 2 to Rack A");
    assertThat(pool.find(c.get(0)).orElseThrow().draft().text(LabelDraft.NOTE))
        .isEqualTo("Dell box, left");
    // a not-printed label: you are holding it
    o = p.handle(notPrinted);
    assertThat(o.ok()).isTrue();
    assertThat(pool.find(notPrinted).orElseThrow().state()).isEqualTo(State.PENDING);
    // an item: "Move it here?"
    Item box =
        items.create(
            t.editor,
            Map.of("name", "Loose box", "category", "Tool", "location_id", shelf.id()),
            Map.of(),
            List.of());
    o = p.handle(box.assetTag());
    assertThat(o.next()).isEqualTo(Next.MOVE_HERE);
    assertThat(o.message()).isEqualTo(box.assetTag() + " is an item. Move it here?");
    assertThat(s.moveHere(box).locationId()).isEqualTo(rack.id());
    assertThat(itemCount()).isEqualTo(before + 1); // only the box made above
    assertThat(s.summary()).isEqualTo("3 labels tagged in 2 places");
    assertThat(s.tagged()).containsExactly(c.get(0), c.get(1), notPrinted);
  }
}
