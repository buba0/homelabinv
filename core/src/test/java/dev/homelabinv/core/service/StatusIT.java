package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Loan;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.repo.NoteDao;
import dev.homelabinv.core.service.ItemService.RackPos;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.StatusService.Change;
import dev.homelabinv.core.service.StatusService.ChildChoice;
import dev.homelabinv.core.service.StatusService.ChildMode;
import dev.homelabinv.core.testing.TestDb;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Phase 4: status machine rules, required fields, side effects, cascades, loans, RMA. */
class StatusIT {
  static TestDb t;
  static ItemService items;
  static StatusService status;
  static LoanService loans;
  static Location shelf;
  static Location rack;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("status");
    items = new ItemService(t.db);
    status = new StatusService(t.db);
    loans = new LoanService(t.db);
    LocationService locs = new LocationService(t.db);
    Location home =
        locs.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    Location room =
        locs.create(
            t.editor,
            new LocationInput(
                "Room", "ROOM", LocationType.ROOM, home.id(), null, null, null, false, null));
    shelf =
        locs.create(
            t.editor,
            new LocationInput(
                "Shelf", "SH", LocationType.SHELF, room.id(), null, null, null, false, null));
    rack =
        locs.create(
            t.editor,
            new LocationInput(
                "Rack", "RK", LocationType.RACK, room.id(), 42, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item item(String name, String cat) {
    return item(name, cat, "in_stock");
  }

  static Item item(String name, String cat, String st) {
    Map<String, Object> f = new HashMap<>();
    f.put("status", st);
    f.put("name", name);
    f.put("category", cat);
    f.put("location_id", shelf.id());
    return items.create(t.editor, f, Map.of(), List.of());
  }

  static StatusService.Result go(Item i, Status to, Map<String, String> fields) {
    Item fresh = items.get(i.id());
    return status.change(
        t.editor, new Change(fresh.id(), fresh.version(), to, fields, false, null, null));
  }

  @Test
  void invalidTransitionsAreRefusedWithTheAllowedTargets() {
    Item i = item("Box", "Accessory");
    assertThatThrownBy(() -> go(i, Status.SOLD, Map.of()))
        .hasFieldOrPropertyWithValue("code", "status_transition_invalid")
        .hasMessageContaining("Allowed: In use, Spare, Testing");
  }

  @Test
  void missingFieldsAreListed() {
    Item r = item("Disk R", "Hard drive (HDD)", "received");
    assertThatThrownBy(() -> go(r, Status.RMA, Map.of()))
        .hasFieldOrPropertyWithValue("code", "status_fields_missing")
        .hasMessageContaining("vendor")
        .hasMessageContaining("case_number");
    Item i = item("Disk", "Hard drive (HDD)");
    assertThatThrownBy(() -> go(i, Status.DISPOSED, Map.of("method", "binned")))
        .hasMessageContaining("data_wiped");
    assertThatThrownBy(() -> go(i, Status.DISPOSED, Map.of("method", "binned", "data_wiped", "no")))
        .hasFieldOrPropertyWithValue("code", "data_wipe_required");
    assertThatThrownBy(() -> go(i, Status.LOST, Map.of("bogus", "1")))
        .hasFieldOrPropertyWithValue("code", "status_fields_missing");
  }

  @Test
  void deployedNeedsAHostnameOnlyWhenTheCategoryRequiresIt() {
    // a radio has no hostname: deployed without one is fine by default
    Item radio = item("Shack radio", "Tool");
    assertThat(go(radio, Status.DEPLOYED, Map.of()).item().status()).isEqualTo(Status.DEPLOYED);
    Item gw = item("Gateway", "Router/Firewall"); // added before the category required a hostname
    CategoryService cats = new CategoryService(t.db);
    var routers = cats.byName("Router/Firewall");
    var req = new java.util.HashMap<>(routers.builtinFields());
    req.put("hostname", "required");
    cats.update(t.admin, routers.withBuiltinFields(req));
    assertThatThrownBy(() -> go(gw, Status.DEPLOYED, Map.of()))
        .hasFieldOrPropertyWithValue("code", "status_fields_missing")
        .hasMessageContaining("hostname");
    assertThat(go(gw, Status.DEPLOYED, Map.of("hostname", "gw1")).item().hostname())
        .isEqualTo("gw1");
    // a category that hides Hostname doesn't ask for it at all
    var aps = cats.byName("Access point");
    var hid = new java.util.HashMap<>(aps.builtinFields());
    hid.put("hostname", "hidden");
    cats.update(t.admin, aps.withBuiltinFields(hid));
    Item ap = item("Hallway AP", "Access point");
    assertThat(status.requirements(t.editor, ap.id(), Status.DEPLOYED).fields())
        .extracting(StatusService.FieldSpec::key)
        .doesNotContain("hostname");
  }

  @Test
  void deployedIsSatisfiedByARackPosition() {
    Item i = item("Switch", "Network switch");
    items.move(t.editor, List.of(i.id()), rack.id(), new RackPos(5, 1, RackFace.FRONT));
    assertThat(go(i, Status.DEPLOYED, Map.of()).item().status()).isEqualTo(Status.DEPLOYED);
    // retired clears the rack position
    Item r = go(i, Status.RETIRED, Map.of("why", "replaced by a bigger switch")).item();
    assertThat(r.rackUStart()).isNull();
  }

  @Test
  void inRepairCreatesAnIssueNoteAndMarksFaulty() {
    Item i = item("PSU", "PSU");
    Item r = go(i, Status.IN_REPAIR, Map.of("issue", "Fan rattles at full load")).item();
    assertThat(r.condition()).isEqualTo(Condition.FAULTY);
    var notes = t.db.jdbi().withExtension(NoteDao.class, d -> d.forItem(i.id()));
    assertThat(notes).hasSize(1);
    assertThat(notes.get(0).kind()).isEqualTo("issue");
    assertThat(notes.get(0).body()).contains("Fan rattles");
  }

  @Test
  void rmaRoundTripWithReplacementAsNewItem() {
    Item i = item("SSD", "SSD (SATA/NVMe)", "received");
    t.sql(
        "INSERT INTO purchases (id, order_date, currency) VALUES (UNHEX('11112222333344445555666677778888'), '2023-01-01', 'PLN');"
            + "INSERT INTO purchase_lines (id, purchase_id, item_id, unit_price, warranty_end) VALUES (UNHEX(REPLACE(UUID(),'-','')),"
            + " UNHEX('11112222333344445555666677778888'), (SELECT id FROM items WHERE asset_tag = '"
            + i.assetTag()
            + "'), 300, '2024-01-01')");
    StatusService.Result r =
        go(
            i,
            Status.RMA,
            Map.of("vendor", "Shop", "case_number", "RMA-5521", "sent_on", "2026-12-05"));
    assertThat(r.warnings()).anyMatch(w -> w.contains("Warranty ended"));
    assertThat(loans.rmaCases(i.id())).hasSize(1);
    // leaving rma needs an outcome
    assertThatThrownBy(() -> go(i, Status.IN_STOCK, Map.of())).hasMessageContaining("outcome");
    StatusService.Result back =
        go(
            i,
            Status.IN_STOCK,
            Map.of(
                "outcome",
                "replaced",
                "replacement_serial",
                "NEW-SN-1",
                "replacement",
                "new_item"));
    assertThat(back.item().status()).isEqualTo(Status.DISPOSED);
    assertThat(back.replacement()).isNotNull();
    assertThat(back.replacement().serialNumber()).isEqualTo("NEW-SN-1");
    assertThat(back.replacement().status()).isEqualTo(Status.IN_STOCK);
    assertThat(loans.rmaCases(i.id()).get(0).outcome()).isEqualTo("replaced");
  }

  @Test
  void rmaReplacedSameTagKeepsTheItemWithTheNewSerial() {
    Item i = item("HDD2", "Hard drive (HDD)", "received");
    go(i, Status.RMA, Map.of("vendor", "WD", "case_number", "C-1"));
    Item back =
        go(i, Status.RECEIVED, Map.of("outcome", "replaced", "replacement_serial", "WX-NEW"))
            .item();
    assertThat(back.status()).isEqualTo(Status.RECEIVED);
    assertThat(back.serialNumber()).isEqualTo("WX-NEW");
  }

  @Test
  void loansOpenAndCloseAndOnlyOneIsOpen() {
    Item i = item("Drill", "Tool");
    items.update(t.editor, i.id(), i.version(), Map.of("condition", "like_new"), null);
    loans.lend(t.editor, items.get(i.id()), "Piotr", LocalDate.now().plusDays(10), "piotr@example");
    Loan open = loans.forItem(i.id()).get(0);
    assertThat(open.open()).isTrue();
    assertThat(open.previousStatus()).isEqualTo(Status.IN_STOCK);
    assertThat(open.conditionOut()).isEqualTo(Condition.LIKE_NEW);
    // a second open loan is impossible (unique generated column)
    assertThatThrownBy(
            () ->
                t.sql(
                    "INSERT INTO loans (id, item_id, borrower_name, loaned_on, previous_status) VALUES (UNHEX(REPLACE(UUID(),'-','')), (SELECT id FROM items WHERE asset_tag = '"
                        + i.assetTag()
                        + "'), 'X', CURDATE(), 'in_stock')"))
        .hasMessageContaining("Duplicate");
    Item back = loans.giveBack(t.editor, items.get(i.id()), "worn", null).item();
    assertThat(back.status()).isEqualTo(Status.IN_STOCK);
    assertThat(back.condition()).isEqualTo(Condition.WORN);
    assertThat(loans.forItem(i.id()).get(0).returnedOn()).isNotNull();
    assertThat(
            t.count("SELECT COUNT(*) FROM history_events WHERE action IN ('checkout', 'checkin')"))
        .isGreaterThanOrEqualTo(2);
  }

  @Test
  void cascadesFollowOrDetach() {
    Item server =
        items.create(
            t.editor,
            Map.of(
                "name",
                "Server",
                "category",
                "Server",
                "location_id",
                shelf.id(),
                "hostname",
                "hv9"),
            Map.of(),
            List.of());
    Item d1 = item("D1", "Hard drive (HDD)");
    Item d2 = item("D2", "Hard drive (HDD)");
    items.putInto(t.editor, server.id(), List.of(d1.id(), d2.id()), null);
    // lent_out: default follow; d2 explicitly detached to the rack room
    Item s = items.get(server.id());
    Map<UUID, ChildChoice> ch = Map.of(d2.id(), new ChildChoice(ChildMode.DETACH, rack.id()));
    status.change(
        t.editor,
        new Change(
            s.id(), s.version(), Status.LENT_OUT, Map.of("borrower", "Anna"), false, null, ch));
    assertThat(items.get(d1.id()).status()).isEqualTo(Status.LENT_OUT);
    assertThat(items.get(d1.id()).parentId()).isEqualTo(server.id());
    Item d2n = items.get(d2.id());
    assertThat(d2n.status()).isEqualTo(Status.IN_STOCK);
    assertThat(d2n.parentId()).isNull();
    assertThat(d2n.locationId()).isEqualTo(rack.id());
    // rma: default detach
    loans.giveBack(t.editor, items.get(server.id()), null, Status.DEPLOYED);
    assertThat(items.get(server.id()).status()).isEqualTo(Status.DEPLOYED);
    go(server, Status.RMA, Map.of("vendor", "Dell", "case_number", "SR1"));
    Item d1n = items.get(d1.id());
    assertThat(d1n.parentId()).isNull();
    assertThat(d1n.locationId()).isEqualTo(shelf.id());
  }

  @Test
  void soldSetsSaleFieldsAndArchives() {
    Item i = item("Old NAS", "NAS");
    go(i, Status.FOR_SALE, Map.of("asking_price", "450"));
    Item sold =
        go(
                i,
                Status.SOLD,
                Map.of(
                    "sold_date",
                    "2026-12-01",
                    "sold_price",
                    "420.50",
                    "sold_to",
                    "Jan",
                    "sold_via",
                    "OLX"))
            .item();
    assertThat(sold.archived()).isTrue();
    assertThat(sold.soldPrice()).isEqualByComparingTo("420.50");
    assertThat(sold.soldVia()).isNotNull();
    assertThat(sold.soldCurrency()).isEqualTo("PLN");
  }

  @Test
  void adminOverrideNeedsAReason() {
    Item i = item("Lost cable", "Network cable");
    go(i, Status.LOST, Map.of("last_seen", "2026-01-01"));
    go(i, Status.DISPOSED, Map.of("method", "binned"));
    Item d = items.get(i.id());
    assertThatThrownBy(
            () ->
                status.change(
                    t.editor,
                    new Change(
                        d.id(),
                        d.version(),
                        Status.IN_STOCK,
                        Map.of(),
                        true,
                        "found it again in the car",
                        null)))
        .isInstanceOf(PermissionDeniedException.class);
    assertThatThrownBy(
            () ->
                status.change(
                    t.admin,
                    new Change(
                        d.id(), d.version(), Status.IN_STOCK, Map.of(), true, "short", null)))
        .hasFieldOrPropertyWithValue("code", "override_reason_required");
    Item back =
        status
            .change(
                t.admin,
                new Change(
                    d.id(),
                    d.version(),
                    Status.IN_STOCK,
                    Map.of(),
                    true,
                    "found it again in the car",
                    null))
            .item();
    assertThat(back.status()).isEqualTo(Status.IN_STOCK);
    String changes =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery(
                            "SELECT CAST(changes AS CHAR) FROM history_events WHERE entity_id = UNHEX(REPLACE(:id, '-', '')) AND action = 'status_change' ORDER BY occurred_at DESC LIMIT 1")
                        .bind("id", d.id().toString())
                        .mapTo(String.class)
                        .one());
    assertThat(changes).contains("\"override\": true").contains("found it again");
  }

  @Test
  void consumablesOnlyRetireOrDispose() {
    Item c =
        items.create(
            t.editor,
            Map.of(
                "name",
                "Screws",
                "category",
                "Consumable",
                "location_id",
                shelf.id(),
                "quantity",
                "100"),
            Map.of(),
            List.of());
    assertThatThrownBy(() -> go(c, Status.DEPLOYED, Map.of("hostname", "x")))
        .hasFieldOrPropertyWithValue("code", "status_consumable");
    assertThat(go(c, Status.RETIRED, Map.of()).item().status()).isEqualTo(Status.RETIRED);
  }

  @Test
  void targetsForUiAreOnlyAllowedOnesForEditors() {
    Item i = item("Gadget", "Accessory");
    assertThat(StatusService.targets(t.editor, i))
        .containsExactlyInAnyOrderElementsOf(
            dev.homelabinv.core.domain.StatusTransitions.allowed(Status.IN_STOCK));
    assertThat(StatusService.targets(t.admin, i)).hasSize(13);
    assertThatThrownBy(
            () ->
                status.change(
                    t.viewer,
                    new Change(i.id(), i.version(), Status.SPARE, Map.of(), false, null, null)))
        .isInstanceOf(PermissionDeniedException.class);
  }
}
