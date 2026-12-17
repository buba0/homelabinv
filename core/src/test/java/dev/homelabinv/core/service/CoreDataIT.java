package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.HistoryDao;
import dev.homelabinv.core.service.ItemService.RackPos;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Phase 2 acceptance (SPEC 16.4): service rules from section 3 against MySQL 8.4 — path rebuild,
 * cycles, rack overlap, optimistic locking — and every write leaves a history row.
 */
class CoreDataIT {
  static TestDb t;
  static LocationService locs;
  static ItemService items;
  static CategoryService cats;
  static Location home;
  static Location bsmt;
  static Location rack;
  static Location shelf;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("core");
    locs = new LocationService(t.db);
    items = new ItemService(t.db);
    cats = new CategoryService(t.db);
    home = locs.create(t.editor, loc("Home", "HOME", LocationType.SITE, null));
    bsmt = locs.create(t.editor, loc("Lab", null, LocationType.ROOM, home.id()));
    rack =
        locs.create(
            t.editor,
            new LocationInput(
                "Rack A", null, LocationType.RACK, bsmt.id(), 42, null, null, false, null));
    shelf = locs.create(t.editor, loc("Shelf 2", "SH2", LocationType.SHELF, rack.id()));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static LocationInput loc(String name, String sc, LocationType type, UUID parent) {
    return new LocationInput(name, sc, type, parent, null, null, null, false, null);
  }

  static int history(String type, UUID id) {
    return t.db.jdbi().withExtension(HistoryDao.class, d -> d.countFor(type, id));
  }

  static Item newItem(String name, String category, Location where, Map<String, Object> extra) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", category);
    f.put("location_id", where.id());
    f.putAll(extra);
    return items.create(t.editor, f, Map.of(), List.of());
  }

  @Test
  void codesAndPaths() {
    assertThat(bsmt.code()).isEqualTo("HOME-LAB");
    assertThat(rack.code()).isEqualTo("HOME-LAB-RACKA");
    assertThat(shelf.code()).isEqualTo("HOME-LAB-RACKA-SH2");
    assertThat(shelf.depth()).isEqualTo(3);
    assertThat(shelf.path())
        .isEqualTo(
            "/"
                + LocationService.hex(home.id())
                + "/"
                + LocationService.hex(bsmt.id())
                + "/"
                + LocationService.hex(rack.id())
                + "/"
                + LocationService.hex(shelf.id())
                + "/");
    assertThat(history("location", shelf.id())).isEqualTo(1);
  }

  @Test
  void movingALocationRebuildsPathsAndCodes() {
    Location office = locs.create(t.editor, loc("Office", "OFF", LocationType.ROOM, home.id()));
    Location cab = locs.create(t.editor, loc("Cabinet", "CAB", LocationType.CABINET, office.id()));
    Location drawer = locs.create(t.editor, loc("Drawer 1", "DR1", LocationType.DRAWER, cab.id()));
    Location bin = locs.create(t.editor, loc("Bin 4", null, LocationType.CONTAINER, drawer.id()));
    Item cable = newItem("Patch cable", "Network cable", bin, Map.of());
    Location garage = locs.create(t.editor, loc("Garage", "GAR", LocationType.BUILDING, home.id()));
    int before = history("location", cab.id());

    locs.move(t.editor, cab.id(), garage.id());

    Location d2 = locs.get(drawer.id());
    Location b2 = locs.get(bin.id());
    assertThat(locs.get(cab.id()).code()).isEqualTo("HOME-GAR-CAB");
    assertThat(d2.code()).isEqualTo("HOME-GAR-CAB-DR1");
    assertThat(b2.code()).isEqualTo("HOME-GAR-CAB-DR1-BIN04");
    assertThat(b2.path()).startsWith(locs.get(garage.id()).path());
    assertThat(b2.depth()).isEqualTo(4);
    assertThat(items.get(cable.id()).locationId()).isEqualTo(bin.id()); // still in the same bin
    assertThat(history("location", cab.id())).isEqualTo(before + 1);

    // short code change rebuilds codes too
    Location c = locs.get(cab.id());
    locs.update(
        t.editor,
        c.id(),
        c.version(),
        new LocationInput(
            "Cabinet", "CABX", c.type(), c.parentId(), null, null, null, false, null));
    assertThat(locs.get(bin.id()).code()).isEqualTo("HOME-GAR-CABX-DR1-BIN04");
  }

  @Test
  void locationRules() {
    assertThatThrownBy(() -> locs.move(t.editor, bsmt.id(), shelf.id()))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isIn("location_cycle", "location_parent_type_invalid");
    Location r2 = locs.create(t.editor, loc("Room 2", "RM2", LocationType.ROOM, home.id()));
    Location sub = locs.create(t.editor, loc("Room 2 shelf", "R2S", LocationType.SHELF, r2.id()));
    assertThatThrownBy(() -> locs.move(t.editor, r2.id(), sub.id()))
        .hasFieldOrPropertyWithValue("code", "location_cycle");
    assertThatThrownBy(
            () -> locs.create(t.editor, loc("Bad", "BAD", LocationType.RACK, shelf.id())))
        .hasFieldOrPropertyWithValue("code", "location_parent_type_invalid");
    assertThatThrownBy(
            () -> locs.create(t.editor, loc("Shelf 2", "SH9", LocationType.SHELF, rack.id())))
        .hasFieldOrPropertyWithValue("code", "location_name_taken");
    assertThatThrownBy(() -> locs.create(t.editor, loc("x", "a", LocationType.SHELF, rack.id())))
        .hasFieldOrPropertyWithValue("code", "short_code_invalid");
    assertThatThrownBy(() -> locs.create(t.viewer, loc("V", "VV", LocationType.SITE, null)))
        .isInstanceOf(PermissionDeniedException.class);
  }

  @Test
  void deleteRefusedWhenNotEmptyUnlessMovedToParent() {
    Location room = locs.create(t.editor, loc("Attic", "ATT", LocationType.ROOM, home.id()));
    Location box = locs.create(t.editor, loc("Box", "BOX", LocationType.SHELF, room.id()));
    Item thing = newItem("Old router", "Router/Firewall", box, Map.of());
    Location b = locs.get(box.id());
    assertThatThrownBy(() -> locs.delete(t.editor, b.id(), b.version(), false))
        .hasFieldOrPropertyWithValue("code", "location_not_empty")
        .hasMessageContaining("1 item(s)");
    locs.delete(t.editor, b.id(), b.version(), true);
    assertThat(items.get(thing.id()).locationId()).isEqualTo(room.id());
    assertThatThrownBy(() -> locs.get(box.id())).isInstanceOf(NotFoundException.class);
    assertThat(history("item", thing.id())).isEqualTo(2); // create + move
  }

  @Test
  void assetTagsComeFromOneSequence() {
    Item a = newItem("Disk A", "Hard drive (HDD)", shelf, Map.of("serial", "S-A"));
    Item b = newItem("Disk B", "Hard drive (HDD)", shelf, Map.of("serial", "S-B"));
    assertThat(a.assetTag()).matches("HL-\\d{6}");
    assertThat(AssetNum.of(b) - AssetNum.of(a)).isEqualTo(1);
    // a used number is skipped
    long next = AssetNum.of(b) + 1;
    t.sql(
        "INSERT INTO tag_pool (asset_tag, batch_id) VALUES ('HL-"
            + String.format("%06d", next)
            + "', UNHEX(REPLACE(UUID(), '-', '')))");
    Item c = newItem("Disk C", "Hard drive (HDD)", shelf, Map.of("serial", "S-C"));
    assertThat(AssetNum.of(c)).isEqualTo(next + 1);
    assertThat(items.resolve("hl-" + AssetNum.of(c)).id()).isEqualTo(c.id());
    assertThat(items.resolve("S-C").id()).isEqualTo(c.id());
  }

  /** Number part of an asset tag. */
  static final class AssetNum {
    static long of(Item i) {
      return Long.parseLong(i.assetTag().substring(i.assetTag().indexOf('-') + 1));
    }
  }

  @Test
  void countCreatesNumberedItems() {
    Map<String, Object> f = new HashMap<>();
    f.put("name", "WD Red 8TB");
    f.put("category", "Hard drive (HDD)");
    f.put("location_id", shelf.code());
    f.put("serial", "WX1");
    List<Item> four =
        items.create(t.editor, f, Map.of("capacity_bytes", "8TB"), List.of("zfs:tank"), 4);
    assertThat(four)
        .extracting(Item::name)
        .containsExactly("WD Red 8TB #1", "WD Red 8TB #2", "WD Red 8TB #3", "WD Red 8TB #4");
    assertThat(four.get(0).custom()).containsEntry("capacity_bytes", 8_000_000_000_000L);
    assertThat(items.tags(four.get(3).id())).containsExactly("zfs:tank");
    for (Item i : four) {
      assertThat(history("item", i.id())).isEqualTo(1);
    }
  }

  @Test
  void customFieldsAreValidated() {
    assertThatThrownBy(
            () ->
                items.create(
                    t.editor,
                    Map.of("name", "X", "category", "Hard drive (HDD)", "location_id", shelf.id()),
                    Map.of("bogus", "1"),
                    List.of()))
        .hasFieldOrPropertyWithValue("code", "custom_field_unknown");
    assertThatThrownBy(
            () ->
                items.create(
                    t.editor,
                    Map.of("name", "X", "category", "Hard drive (HDD)", "location_id", shelf.id()),
                    Map.of("form_factor", "5.25\""),
                    List.of()))
        .hasFieldOrPropertyWithValue("code", "custom_field_invalid");
    Item d =
        items.create(
            t.editor,
            Map.of("name", "D", "category", "Hard drive (HDD)", "location_id", shelf.id()),
            Map.of("form_factor", "3.5\"", "rpm", "7200"),
            List.of());
    assertThat(d.custom()).containsEntry("rpm", 7200L).containsEntry("form_factor", "3.5\"");
  }

  @Test
  void editorsAddCategoryFieldsAndItemOnlyFields() {
    // FIXES B-04: an editor adds "Firmware date" to Hard drive; a second disk gets it too
    var hdd = cats.byName("Hard drive (HDD)");
    var def =
        cats.addField(
            t.editor,
            new dev.homelabinv.core.domain.CustomFieldDef(
                null,
                hdd.id(),
                "firmware_date",
                "Firmware date",
                dev.homelabinv.core.domain.FieldType.DATE,
                null,
                List.of(),
                false,
                false,
                false,
                900,
                0));
    assertThat(cats.fields(hdd.id())).extracting("key").contains("firmware_date");
    Item d1 =
        items.create(
            t.editor,
            Map.of("name", "Disk FW", "category", "Hard drive (HDD)", "location_id", shelf.id()),
            Map.of("firmware_date", "2026-03-01"),
            List.of());
    assertThat(d1.custom()).containsEntry("firmware_date", "2026-03-01");
    // changing and deleting fields stay admin
    assertThatThrownBy(() -> cats.deleteField(t.editor, def.id()))
        .isInstanceOf(dev.homelabinv.core.error.PermissionDeniedException.class);
    // a one-off field on one item only
    Item d2 =
        items.create(
            t.editor,
            Map.of("name", "Disk odd", "category", "Hard drive (HDD)", "location_id", shelf.id()),
            Map.of(
                CustomFields.EXTRA,
                List.of(Map.of("label", "Bought from", "type", "text", "value", "flea market"))),
            List.of());
    assertThat(CustomFields.extraOf(d2.custom()))
        .singleElement()
        .satisfies(
            f ->
                assertThat(f)
                    .containsEntry("label", "Bought from")
                    .containsEntry("value", "flea market"));
    assertThat(CustomFields.extraOf(d1.custom())).isEmpty();
    // it survives a category change, and bad entries are refused
    Item moved =
        items.update(t.editor, d2.id(), d2.version(), Map.of("category", "Tool"), Map.of());
    assertThat(CustomFields.extraOf(moved.custom())).hasSize(1);
    assertThatThrownBy(
            () ->
                items.update(
                    t.editor,
                    moved.id(),
                    moved.version(),
                    Map.of(),
                    Map.of(CustomFields.EXTRA, List.of(Map.of("label", "", "type", "text")))))
        .hasFieldOrPropertyWithValue("code", "custom_field_invalid");
    assertThatThrownBy(
            () ->
                items.update(
                    t.editor,
                    moved.id(),
                    moved.version(),
                    Map.of(),
                    Map.of(
                        CustomFields.EXTRA,
                        List.of(Map.of("label", "N", "type", "int", "value", "x")))))
        .hasFieldOrPropertyWithValue("code", "custom_field_invalid");
  }

  @Test
  void rackOverlapRule() {
    Item r730 = newItem("Dell R730", "Server", rack, Map.of());
    items.move(t.editor, List.of(r730.id()), rack.id(), new RackPos(12, 2, RackFace.FRONT));
    Item sw = newItem("Switch", "Network switch", rack, Map.of());
    assertThatThrownBy(
            () ->
                items.move(
                    t.editor, List.of(sw.id()), rack.id(), new RackPos(13, 1, RackFace.FRONT)))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("Dell R730")
        .hasMessageContaining(r730.assetTag());
    // rear-only does not block the front
    Item pdu = newItem("Rear PDU", "PDU", rack, Map.of());
    items.move(t.editor, List.of(pdu.id()), rack.id(), new RackPos(12, 1, RackFace.REAR));
    // "both" blocks either face
    assertThatThrownBy(
            () ->
                items.move(
                    t.editor, List.of(sw.id()), rack.id(), new RackPos(12, 1, RackFace.BOTH)))
        .isInstanceOf(ConflictException.class);
    items.move(t.editor, List.of(sw.id()), rack.id(), new RackPos(14, 1, RackFace.BOTH));
    assertThatThrownBy(
            () ->
                items.move(
                    t.editor, List.of(pdu.id()), rack.id(), new RackPos(42, 2, RackFace.REAR)))
        .hasFieldOrPropertyWithValue("code", "rack_u_out_of_range");
    // the rack view's free check agrees
    assertThat(items.rackFree(rack.id(), sw.id(), new RackPos(13, 1, RackFace.FRONT))).isFalse();
    assertThat(items.rackFree(rack.id(), sw.id(), new RackPos(20, 1, RackFace.FRONT))).isTrue();
    // moving out of the rack clears the position
    Item moved = items.move(t.editor, List.of(sw.id()), shelf.id(), null).get(0);
    assertThat(moved.rackUStart()).isNull();
  }

  @Test
  void parentChildRules() {
    Item server = newItem("Server", "Server", rack, Map.of());
    Item hba = newItem("HBA", "HBA/RAID card", shelf, Map.of());
    Item disk = newItem("Disk", "Hard drive (HDD)", shelf, Map.of());
    items.putInto(t.editor, server.id(), List.of(hba.id()), "PCIe 2");
    items.putInto(t.editor, hba.id(), List.of(disk.id()), "Port 1");
    assertThat(items.get(disk.id()).locationId()).isEqualTo(rack.id());
    assertThat(items.get(hba.id()).slot()).isEqualTo("PCIe 2");
    // cycles
    assertThatThrownBy(() -> items.putInto(t.editor, disk.id(), List.of(server.id()), null))
        .hasFieldOrPropertyWithValue("code", "item_cycle");
    assertThatThrownBy(() -> items.putInto(t.editor, server.id(), List.of(server.id()), null))
        .hasFieldOrPropertyWithValue("code", "item_cycle");
    // moving the parent drags children along (rule 3)
    items.move(t.editor, List.of(server.id()), shelf.id(), null);
    assertThat(items.get(hba.id()).locationId()).isEqualTo(shelf.id());
    assertThat(items.get(disk.id()).locationId()).isEqualTo(shelf.id());
    // depth 5 max
    Item l3 = newItem("L3", "Spare part", shelf, Map.of());
    Item l4 = newItem("L4", "Spare part", shelf, Map.of());
    Item l5 = newItem("L5", "Spare part", shelf, Map.of());
    items.putInto(t.editor, disk.id(), List.of(l3.id()), null); // server > hba > disk > l3
    items.putInto(t.editor, l3.id(), List.of(l4.id()), null); // depth 5
    assertThatThrownBy(() -> items.putInto(t.editor, l4.id(), List.of(l5.id()), null))
        .hasFieldOrPropertyWithValue("code", "item_too_deep");
    // take out
    Item out = items.takeOut(t.editor, l4.id(), null);
    assertThat(out.parentId()).isNull();
    assertThat(out.locationId()).isEqualTo(shelf.id());
    assertThatThrownBy(() -> items.delete(t.editor, server.id(), items.get(server.id()).version()))
        .hasFieldOrPropertyWithValue("code", "item_has_children");
  }

  @Test
  void optimisticLocking() {
    Item i = newItem("Laptop", "Laptop", shelf, Map.of());
    items.update(t.editor, i.id(), i.version(), Map.of("hostname", "lap01"), null);
    assertThatThrownBy(
            () -> items.update(t.editor, i.id(), i.version(), Map.of("hostname", "lap02"), null))
        .isInstanceOf(StaleDataException.class);
    Item fresh = items.get(i.id());
    assertThat(fresh.hostname()).isEqualTo("lap01");
    assertThat(fresh.version()).isEqualTo(i.version() + 1);
  }

  @Test
  void editsRecordOnlyChangedFields() {
    Item i = newItem("NAS", "NAS", shelf, Map.of());
    items.update(
        t.editor,
        i.id(),
        i.version(),
        Map.of("ip", "192.168.1.20", "name", "NAS", "mfr", "Synology"),
        null);
    String changes =
        t.db
            .jdbi()
            .withExtension(
                HistoryDao.class, d -> d.forEntity("item", i.id(), 1).get(0).changesJson());
    assertThat(changes).contains("primary_ip").contains("Synology").doesNotContain("\"name\": [");
    assertThatThrownBy(
            () ->
                items.update(
                    t.editor, i.id(), items.get(i.id()).version(), Map.of("ip", "nas.lan"), null))
        .hasFieldOrPropertyWithValue("code", "ip_invalid");
    assertThatThrownBy(
            () ->
                items.update(
                    t.editor, i.id(), items.get(i.id()).version(), Map.of("status", "sold"), null))
        .hasFieldOrPropertyWithValue("code", "field_not_editable");
    assertThatThrownBy(() -> items.update(t.viewer, i.id(), 0, Map.of("name", "x"), null))
        .isInstanceOf(PermissionDeniedException.class);
  }

  @Test
  void tags() {
    Item i = newItem("Card", "NIC", shelf, Map.of());
    assertThat(items.addTags(t.editor, i.id(), List.of("10GbE", "spare")))
        .containsExactly("10gbe", "spare");
    assertThat(items.removeTags(t.editor, i.id(), Set.of("spare"))).containsExactly("10gbe");
    assertThatThrownBy(() -> items.addTags(t.editor, i.id(), List.of("bad tag!")))
        .hasFieldOrPropertyWithValue("code", "tag_invalid");
    assertThat(history("item", i.id())).isEqualTo(3);
  }

  @Test
  void deleteAndRestore() {
    Item i = newItem("Old UPS", "UPS", shelf, Map.of());
    items.delete(t.editor, i.id(), i.version());
    assertThatThrownBy(() -> items.get(i.id())).isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> items.restore(t.editor, i.id()))
        .isInstanceOf(PermissionDeniedException.class);
    items.restore(t.admin, i.id());
    assertThat(items.get(i.id()).name()).isEqualTo("Old UPS");
    assertThat(history("item", i.id())).isEqualTo(3);
  }

  @Test
  void everyWriteHasAHistoryRow() {
    // all item writes in this database left at least one event per item
    int itemsWithoutHistory =
        t.count(
            "SELECT COUNT(*) FROM items i WHERE NOT EXISTS (SELECT 1 FROM history_events h"
                + " WHERE h.entity_type = 'item' AND h.entity_id = i.id)");
    assertThat(itemsWithoutHistory).isZero();
    int locsWithoutHistory =
        t.count(
            "SELECT COUNT(*) FROM locations l WHERE NOT EXISTS (SELECT 1 FROM history_events h"
                + " WHERE h.entity_type = 'location' AND h.entity_id = l.id)");
    assertThat(locsWithoutHistory).isZero();
  }

  @Test
  void categoriesAndInheritedFields() {
    var storage =
        cats.create(
            t.admin,
            new dev.homelabinv.core.domain.Category(
                null, "Storage", null, null, "#3b82f6", null, false, false, null, null, 0));
    cats.addField(
        t.admin,
        new dev.homelabinv.core.domain.CustomFieldDef(
            null,
            storage.id(),
            "vendor_sku",
            "Vendor SKU",
            dev.homelabinv.core.domain.FieldType.TEXT,
            null,
            List.of(),
            false,
            false,
            false,
            0,
            0));
    var hdd = cats.byName("Hard drive (HDD)");
    cats.update(
        t.admin,
        new dev.homelabinv.core.domain.Category(
            hdd.id(),
            hdd.name(),
            storage.id(),
            hdd.icon(),
            hdd.color(),
            hdd.tagPrefix(),
            hdd.consumable(),
            hdd.requiresSerial(),
            hdd.defaultTemplateDymoId(),
            hdd.defaultTemplateZebraId(),
            hdd.version()));
    assertThat(cats.fields(hdd.id()))
        .extracting(f -> f.key())
        .contains("vendor_sku", "capacity_bytes");
    assertThatThrownBy(
            () ->
                cats.update(
                    t.admin,
                    new dev.homelabinv.core.domain.Category(
                        storage.id(),
                        "Storage",
                        hdd.id(),
                        null,
                        null,
                        null,
                        false,
                        false,
                        null,
                        null,
                        cats.get(storage.id()).version())))
        .hasFieldOrPropertyWithValue("code", "category_cycle");
    assertThatThrownBy(
            () ->
                cats.create(
                    t.viewer,
                    new dev.homelabinv.core.domain.Category(
                        null, "Nope", null, null, null, null, false, false, null, null, 0)))
        .isInstanceOf(PermissionDeniedException.class);
    assertThat(history("category", storage.id())).isEqualTo(1); // failed update rolled back
    assertThat(history("category", hdd.id())).isEqualTo(1);
  }

  @Test
  void pickerRestrictionsComeFromCore() {
    // FIXES F-05: "not itself, not its descendants" for the parent picker
    Item box = newItem("Picker box", "Server", shelf, Map.of());
    Item card = newItem("Picker card", "HBA/RAID card", shelf, Map.of());
    Item disk = newItem("Picker disk", "Hard drive (HDD)", shelf, Map.of());
    items.putInto(t.editor, box.id(), List.of(card.id()), null);
    items.putInto(t.editor, card.id(), List.of(disk.id()), null);
    assertThat(items.descendantIds(box.id())).containsExactlyInAnyOrder(card.id(), disk.id());
    assertThat(items.descendantIds(disk.id())).isEmpty();
    // free U ranges for the Move dialog's racks
    Location rackB =
        locs.create(
            t.editor,
            new LocationInput(
                "Rack B", null, LocationType.RACK, bsmt.id(), 12, null, null, false, null));
    assertThat(items.rackFreeText(List.of(rackB)).get(rackB.id())).isEqualTo("free U1–U12");
    Item sw = newItem("Picker switch", "Server", shelf, Map.of());
    items.move(t.editor, List.of(sw.id()), rackB.id(), new RackPos(3, 2, RackFace.FRONT));
    Item ups = newItem("Picker UPS", "Server", shelf, Map.of());
    items.move(t.editor, List.of(ups.id()), rackB.id(), new RackPos(12, 1, RackFace.REAR));
    assertThat(items.rackFreeText(List.of(rackB)).get(rackB.id())).isEqualTo("free U1–U2, U5–U11");
    assertThat(ItemService.freeText(List.of())).isEqualTo("full");
    // "Pick existing items" offers only items without a purchase line
    var purchases = new PurchaseService(t.db);
    purchases.create(
        t.editor,
        new PurchaseService.PurchaseInput("Picker shop", null, null, null, "PLN", null, null, null),
        List.of(
            new PurchaseService.ExistingLine(sw.id(), new java.math.BigDecimal("10"), null, null)),
        List.of());
    assertThat(purchases.itemsWithLines(List.of(sw.id(), ups.id()))).containsExactly(sw.id());
    assertThat(purchases.latestUnitPrices(List.of(sw.id(), ups.id()))).containsOnlyKeys(sw.id());
  }
}
