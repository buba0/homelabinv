package dev.homelabinv.core.scan;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.scan.ScanProcessor.Mode;
import dev.homelabinv.core.scan.ScanProcessor.Next;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.TagPoolService;
import dev.homelabinv.core.testing.TestDb;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Phase 6: code resolution, scan modes, audit (SPEC 7). */
class ScanIT {
  static TestDb t;
  static ItemService items;
  static Location room;
  static Location shelf;
  static Location rack;
  static final AtomicLong clock = new AtomicLong(1_000_000);

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("scan");
    items = new ItemService(t.db);
    LocationService locs = new LocationService(t.db);
    Location home =
        locs.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    room =
        locs.create(
            t.editor,
            new LocationInput(
                "Lab", "LAB", LocationType.ROOM, home.id(), null, null, null, false, null));
    shelf =
        locs.create(
            t.editor,
            new LocationInput(
                "Shelf 2", "SH2", LocationType.SHELF, room.id(), null, null, null, false, null));
    rack =
        locs.create(
            t.editor,
            new LocationInput(
                "Rack A", "RACKA", LocationType.RACK, room.id(), 42, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item item(String name, Location l, String serial) {
    Map<String, Object> f =
        new java.util.HashMap<>(Map.of("category_id", "Tool", "name", name, "location_id", l.id()));
    if (serial != null) {
      f.put("serial_number", serial);
    }
    return items.create(t.editor, f, Map.of(), List.of());
  }

  ScanProcessor proc() {
    return new ScanProcessor(t.db, t.editor, () -> clock.addAndGet(5000));
  }

  @Test
  void resolutionOrder() {
    Item a = item("Resolver", shelf, "SER-ONE");
    Item b1 = item("Twin 1", shelf, "TWIN");
    item("Twin 2", shelf, "TWIN");
    ScanService s = new ScanService(t.db);
    String num = a.assetTag().substring(a.assetTag().indexOf('-') + 1).replaceFirst("^0+", "");
    assertThat(s.resolve("hl-" + num)).isInstanceOf(ScanResult.ItemHit.class);
    assertThat(s.resolve(" HL/" + num + " ")).isInstanceOf(ScanResult.ItemHit.class); // layout swap
    assertThat(s.resolve("HLß" + num)).isInstanceOf(ScanResult.ItemHit.class);
    assertThat(s.resolve("home-lab-sh2")).isInstanceOf(ScanResult.LocationHit.class);
    assertThat(s.resolve("ser-one"))
        .isEqualTo(new ScanResult.ItemHit("SER-ONE", items.get(a.id())));
    assertThat(s.resolve("TWIN")).isInstanceOf(ScanResult.MultipleItems.class);
    assertThat(s.resolve("nothing-here")).isInstanceOf(ScanResult.Unknown.class);
    // MAC → the interface's item, in any format
    t.sql(
        "INSERT INTO interfaces (id, item_id, name, mac) VALUES (UNHEX(REPLACE(UUID(),'-','')), UNHEX('"
            + b1.id().toString().replace("-", "")
            + "'), 'eno1', 'aa:bb:cc:dd:ee:01')");
    for (String mac : List.of("AA-BB-CC-DD-EE-01", "aabb.ccdd.ee01", "AABBCCDDEE01")) {
      ScanResult r = s.resolve(mac);
      assertThat(r).isInstanceOf(ScanResult.ItemHit.class);
      assertThat(((ScanResult.ItemHit) r).item().id()).isEqualTo(b1.id());
    }
    // a pending label (PENDING-LABELS 5.1)
    String pooled = new TagPoolService(t.db).generate(t.editor, 1, null, null, null).tags().get(0);
    assertThat(s.resolve(pooled)).isInstanceOf(ScanResult.PendingLabel.class);
    ScanProcessor p = proc();
    assertThat(p.handle(pooled).next()).isEqualTo(Next.FILL);
    assertThat(p.handle("nothing-here").next()).isEqualTo(Next.UNKNOWN);
    assertThat(p.handle("TWIN").next()).isEqualTo(Next.PICK);
    assertThat(p.handle(a.assetTag()).next()).isEqualTo(Next.OPEN);
  }

  @Test
  void moveModeTenItemsTenScans() {
    List<Item> box = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      box.add(item("Mover " + i, shelf, null));
    }
    ScanProcessor p = proc();
    p.mode(Mode.MOVE);
    assertThat(p.handle(box.get(0).assetTag()).ok()).isFalse(); // no target yet
    assertThat(p.handle("HOME-LAB-RACKA").message()).contains("Moving to HOME-LAB-RACKA");
    for (Item i : box) {
      ScanProcessor.Outcome o = p.handle(i.assetTag());
      assertThat(o.ok()).as(o.message()).isTrue();
    }
    for (Item i : box) {
      assertThat(items.get(i.id()).locationId()).isEqualTo(rack.id());
    }
    assertThat(p.moved()).hasSize(10);
    Item undone = p.undoLastMove();
    assertThat(undone.id()).isEqualTo(box.get(9).id());
    assertThat(items.get(undone.id()).locationId()).isEqualTo(shelf.id());
    // a repeat of the same code within 2 s is ignored
    ScanProcessor fast = new ScanProcessor(t.db, t.editor, () -> clock.addAndGet(100));
    fast.mode(Mode.MOVE);
    fast.handle("HOME-LAB-SH2");
    assertThat(fast.handle(box.get(0).assetTag()).ok()).isTrue();
    assertThat(fast.handle(box.get(0).assetTag()).ignored()).isTrue();
  }

  @Test
  void parentStatusAndStockModes() {
    Item server =
        items.create(
            t.editor,
            Map.of("category_id", "Server", "name", "R730", "location_id", shelf.id()),
            Map.of(),
            List.of());
    Item disk = item("Disk", shelf, null);
    ScanProcessor p = proc();
    p.mode(Mode.PARENT);
    p.handle(server.assetTag());
    assertThat(p.handle(disk.assetTag()).message()).contains("inside " + server.assetTag());
    assertThat(items.get(disk.id()).parentId()).isEqualTo(server.id());

    Item spare = item("Spare me", shelf, null);
    p.mode(Mode.STATUS);
    assertThat(p.handle(spare.assetTag()).ok()).isFalse(); // no target status yet
    p.statusTarget(Status.SPARE);
    clock.addAndGet(5000);
    assertThat(p.handle(spare.assetTag()).ok()).isTrue();
    assertThat(items.get(spare.id()).status()).isEqualTo(Status.SPARE);
    p.statusTarget(Status.LOST); // needs "last seen"
    assertThat(p.handle(spare.assetTag()).next()).isEqualTo(Next.STATUS_DIALOG);

    Item ties =
        items.create(
            t.editor,
            Map.of(
                "category_id",
                "Consumable",
                "name",
                "Ties",
                "location_id",
                shelf.id(),
                "quantity",
                "100"),
            Map.of(),
            List.of());
    p.mode(Mode.STOCK);
    assertThat(p.handle(ties.assetTag()).next()).isEqualTo(Next.STOCK_DIALOG);
    p.stockDelta(new BigDecimal("-12"));
    clock.addAndGet(5000);
    assertThat(p.handle(ties.assetTag()).message()).contains("now 88");
    assertThat(t.count("SELECT COUNT(*) FROM stock_movements WHERE reason = 'used'")).isEqualTo(1);
  }

  @Test
  void auditFindsMisplacedItem() {
    LocationService locs = new LocationService(t.db);
    Location bin =
        locs.create(
            t.editor,
            new LocationInput(
                "Bin 9",
                "BIN09",
                LocationType.CONTAINER,
                room.id(),
                null,
                null,
                null,
                false,
                null));
    Location drawer =
        locs.create(
            t.editor,
            new LocationInput(
                "Drawer", "DRW", LocationType.CONTAINER, room.id(), null, null, null, false, null));
    Item a = item("Audit A", bin, null);
    Item b = item("Audit B", bin, null);
    Item c = item("Audit C", bin, null); // will be missing
    Item host =
        items.create(
            t.editor,
            Map.of("category_id", "Server", "name", "Host", "location_id", bin.id()),
            Map.of(),
            List.of());
    Item inside = item("Inside", bin, null);
    items.putInto(t.editor, host.id(), List.of(inside.id()), "Bay 1");
    Item stray = item("Stray", drawer, null); // deliberately misplaced: really sits in the bin

    AuditService audits = new AuditService(t.db);
    AuditService.Session s = audits.start(t.editor, bin.id(), true);
    assertThat(audits.start(t.editor, bin.id(), true).id())
        .isEqualTo(s.id()); // one open per location
    assertThat(audits.state(s.id()).expectedTotal()).isEqualTo(5);

    ScanProcessor p = proc();
    p.mode(Mode.AUDIT);
    p.auditSession(s.id());
    assertThat(p.handle(a.assetTag()).ok()).isTrue();
    assertThat(p.handle(b.assetTag()).ok()).isTrue();
    assertThat(p.handle(host.assetTag()).ok()).isTrue(); // its child counts as found too
    ScanProcessor.Outcome o = p.handle(stray.assetTag());
    assertThat(o.next()).isEqualTo(Next.MISPLACED);
    assertThat(o.message()).contains("HOME-LAB-DRW");
    assertThat(p.handle("XYZ-NOPE").next()).isEqualTo(Next.UNKNOWN);
    clock.addAndGet(5000);
    assertThat(audits.scan(t.editor, s.id(), a.assetTag()).result()).isEqualTo("duplicate");

    AuditService.State st = audits.state(s.id());
    assertThat(st.expected()).extracting(Item::id).containsExactly(c.id());
    assertThat(st.found()).extracting(Item::id).contains(a.id(), b.id(), host.id(), inside.id());
    assertThat(st.problems())
        .extracting(AuditService.ScanOutcome::result)
        .containsExactlyInAnyOrder("misplaced", "unknown");

    audits.moveHere(t.editor, s.id(), stray.id());
    AuditService.Summary sum = audits.finish(t.editor, s.id());
    assertThat(sum.found()).isEqualTo(5); // a, b, host, inside, stray (moved here)
    assertThat(sum.missing()).extracting(Item::id).containsExactly(c.id());
    assertThat(sum.movedHere()).isEqualTo(1);
    assertThat(sum.unknown()).isEqualTo(1);
    Item lost = audits.markLost(t.editor, items.get(c.id()), null);
    assertThat(lost.status()).isEqualTo(Status.LOST);
    assertThat(audits.forLocation(bin.id())).hasSize(1);
    assertThat(audits.lastAudited()).containsKey(bin.id());
  }
}
