package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FIXES F-04: linked items. */
class LinksIT {
  static TestDb t;
  static ItemService items;
  static LinkService links;
  static Location shelf;
  static Location drawer;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("links");
    items = new ItemService(t.db);
    links = new LinkService(t.db);
    LocationService ls = new LocationService(t.db);
    Location site =
        ls.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    Location room =
        ls.create(
            t.editor,
            new LocationInput(
                "Office", "OFF", LocationType.ROOM, site.id(), null, null, null, false, null));
    shelf =
        ls.create(
            t.editor,
            new LocationInput(
                "Shelf", "SH1", LocationType.SHELF, room.id(), null, null, null, false, null));
    drawer =
        ls.create(
            t.editor,
            new LocationInput(
                "Drawer", "DR1", LocationType.DRAWER, room.id(), null, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item add(String name, String category) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", category);
    f.put("location_id", shelf.id());
    return items.create(t.editor, f, Map.of(), List.of());
  }

  static List<String> names(String q) {
    return new SearchService(t.db)
        .page(q, Sort.parse("name"), null, 100).rows().stream().map(r -> r.item().name()).toList();
  }

  static int linkEvents(Item i) {
    return t.db
        .jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT COUNT(*) FROM history_events WHERE action = 'link' AND entity_id = :i")
                    .bind("i", i.id())
                    .mapTo(Integer.class)
                    .one());
  }

  @Test
  void pairsShowFromBothSidesWithHistoryAndSeparation() {
    Item mouse = add("Link mouse", "Tool");
    Item dongle = add("Link dongle", "Tool");
    var l = links.link(t.editor, mouse.id(), dongle.id(), "paired_with", "Unifying receiver");
    assertThat(l.label()).isEqualTo("Paired with");
    assertThat(links.links(dongle.id()))
        .singleElement()
        .satisfies(
            v -> {
              assertThat(v.label()).isEqualTo("Paired with");
              assertThat(v.other().id()).isEqualTo(mouse.id());
              assertThat(v.note()).isEqualTo("Unifying receiver");
              assertThat(v.separated()).isFalse();
            });
    // FIXES 4.7: history on both items shows the link, once each
    assertThat(linkEvents(mouse)).isEqualTo(1);
    assertThat(linkEvents(dongle)).isEqualTo(1);
    assertThat(names("linked:" + mouse.assetTag())).containsExactly("Link dongle");
    assertThat(names("link:paired_with")).contains("Link mouse", "Link dongle");
    // the move offers the dongle, ticked; moving only the mouse separates them
    assertThat(links.offers(List.of(mouse.id()), true))
        .singleElement()
        .satisfies(o -> assertThat(o.ticked()).isTrue());
    items.move(t.editor, List.of(mouse.id()), drawer.id(), null);
    assertThat(links.links(mouse.id()).get(0).separated()).isTrue();
    assertThat(names("separated:true")).contains("Link mouse", "Link dongle");
    // twice with the same type is refused; deleting an item removes its links, restoring brings
    // them back
    assertThatThrownBy(() -> links.link(t.editor, dongle.id(), mouse.id(), "paired_with", null))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("already linked");
    items.delete(t.editor, dongle.id(), items.get(dongle.id()).version());
    assertThat(links.links(mouse.id())).isEmpty();
    items.restore(t.admin, dongle.id());
    assertThat(links.links(mouse.id())).hasSize(1);
    assertThat(links.unlink(t.editor, mouse.id(), dongle.id(), null)).isEqualTo(1);
    assertThat(links.links(mouse.id())).isEmpty();
  }

  @Test
  void oneWayTypesSelfAndConsumablesAreChecked() {
    Item device = add("Link device", "Tool");
    Item battery = add("Link battery", "Tool");
    links.link(t.editor, battery.id(), device.id(), "accessory_of", null);
    assertThat(links.links(device.id()).get(0).label()).isEqualTo("Accessories");
    assertThat(links.links(battery.id()).get(0).label()).isEqualTo("Accessory of");
    // the accessory follows the device's status change, not the other way round
    assertThat(links.offers(List.of(device.id()), false)).hasSize(1);
    assertThat(links.offers(List.of(battery.id()), false)).isEmpty();
    assertThatThrownBy(() -> links.link(t.editor, device.id(), device.id(), null, null))
        .hasMessageContaining("itself");
    Item cable = add("Link cable", "Consumable");
    assertThatThrownBy(() -> links.link(t.editor, device.id(), cable.id(), null, null))
        .hasMessageContaining("consumable");
    assertThatThrownBy(() -> links.link(t.viewer, device.id(), battery.id(), "belongs_with", null))
        .isInstanceOf(dev.homelabinv.core.error.PermissionDeniedException.class);
    var custom =
        links.addType(
            t.editor,
            new dev.homelabinv.core.domain.LinkType(
                null, "license_for", "License for", "Licenses", false, null, null, false, 0, 0));
    assertThat(links.types())
        .extracting(dev.homelabinv.core.domain.LinkType::code)
        .contains("license_for");
    assertThat(custom.moveTogether())
        .isEqualTo(dev.homelabinv.core.domain.LinkType.Together.ASK_OFF);
  }

  @Test
  void scanLinkModeLinksTheFirstItemToEachNextOne() {
    Item tv = add("Scan TV", "Tool");
    Item remote = add("Scan remote", "Tool");
    Item cable = add("Scan cable", "Tool");
    long[] now = {0};
    var p = new dev.homelabinv.core.scan.ScanProcessor(t.db, t.editor, () -> now[0] += 5000);
    p.mode(dev.homelabinv.core.scan.ScanProcessor.Mode.LINK);
    assertThat(p.handle(tv.assetTag()).ok()).isFalse(); // no type yet
    p.linkType(links.type("accessory_of"));
    assertThat(p.handle(tv.assetTag()).ok()).isTrue();
    assertThat(p.linkFirst().id()).isEqualTo(tv.id());
    assertThat(p.handle(remote.assetTag()).ok()).isTrue();
    assertThat(p.handle(cable.assetTag()).ok()).isTrue();
    assertThat(links.links(tv.id())).hasSize(2);
    p.endLinkGroup();
    assertThat(p.linkFirst()).isNull();
  }

  @Test
  void auditNotesAMissingItemWhosePairWasScanned() {
    Item left = add("Audit earbud L", "Tool");
    Item right = add("Audit earbud R", "Tool");
    links.link(t.editor, left.id(), right.id(), "paired_with", null);
    var audits = new dev.homelabinv.core.scan.AuditService(t.db);
    var s = audits.start(t.admin, shelf.id(), false);
    audits.scan(t.admin, s.id(), left.assetTag());
    var sum = audits.finish(t.admin, s.id());
    assertThat(sum.missing()).extracting(Item::id).contains(right.id());
    assertThat(sum.notes())
        .anyMatch(n -> n.startsWith(right.assetTag() + " is missing but " + left.assetTag()));
  }

  @Test
  void scanMoveOffersThePairedItem() {
    Item mouse = add("Scan move mouse", "Tool");
    Item dongle = add("Scan move dongle", "Tool");
    links.link(t.editor, mouse.id(), dongle.id(), "paired_with", null);
    long[] now = {0};
    var p = new dev.homelabinv.core.scan.ScanProcessor(t.db, t.editor, () -> now[0] += 5000);
    p.mode(dev.homelabinv.core.scan.ScanProcessor.Mode.MOVE);
    p.moveTarget(drawer);
    var o = p.handle(mouse.assetTag());
    assertThat(o.message()).contains("Also move " + dongle.assetTag());
    assertThat(p.alsoMove()).extracting(Item::id).containsExactly(dongle.id());
    p.acceptAlsoMove();
    assertThat(items.get(dongle.id()).locationId()).isEqualTo(drawer.id());
    assertThat(p.alsoMove()).isEmpty();
  }

  /** FIXES 4.7: lending a device offers its accessory, and returning offers it back. */
  @Test
  void lendingOffersTheAccessoryAndReturningOffersItBack() {
    Item device = add("Loan drill", "Tool");
    Item battery = add("Loan drill battery", "Tool");
    links.link(t.editor, battery.id(), device.id(), "accessory_of", null);
    StatusService status = new StatusService(t.db);
    LoanService loans = new LoanService(t.db);
    // lend: the device offers the battery, ticked; the dialog then gives it the same fields
    assertThat(links.offers(List.of(device.id()), false))
        .singleElement()
        .satisfies(
            o -> {
              assertThat(o.link().other().id()).isEqualTo(battery.id());
              assertThat(o.ticked()).isTrue();
            });
    for (Item i : List.of(device, battery)) {
      Item f = items.get(i.id());
      status.change(
          t.editor,
          new StatusService.Change(
              f.id(),
              f.version(),
              dev.homelabinv.core.domain.Status.LENT_OUT,
              Map.of("borrower", "Anna"),
              false,
              null,
              Map.of()));
    }
    assertThat(items.get(battery.id()).status())
        .isEqualTo(dev.homelabinv.core.domain.Status.LENT_OUT);
    assertThat(loans.forItem(battery.id()))
        .singleElement()
        .satisfies(l -> assertThat(l.open()).isTrue());
    // return: the lent device offers the lent battery back, ticked
    assertThat(links.offers(List.of(device.id()), false))
        .singleElement()
        .satisfies(
            o -> {
              assertThat(o.link().other().id()).isEqualTo(battery.id());
              assertThat(o.link().other().status())
                  .isEqualTo(dev.homelabinv.core.domain.Status.LENT_OUT);
              assertThat(o.ticked()).isTrue();
            });
    for (Item i : List.of(device, battery)) {
      Item f = items.get(i.id());
      status.change(
          t.editor,
          new StatusService.Change(
              f.id(),
              f.version(),
              dev.homelabinv.core.domain.Status.IN_STOCK,
              Map.of(),
              false,
              null,
              Map.of()));
    }
    assertThat(items.get(battery.id()).status())
        .isEqualTo(dev.homelabinv.core.domain.Status.IN_STOCK);
    assertThat(loans.forItem(battery.id()))
        .singleElement()
        .satisfies(l -> assertThat(l.open()).isFalse());
  }

  /** FIXES 4.7: self and consumable links are refused with clear messages. */
  @Test
  void selfAndConsumableLinksAreRefusedWithClearMessages() {
    Item phone = add("Refuse phone", "Tool");
    Item tape = add("Refuse tape", "Consumable");
    assertThat(tape.consumable()).isTrue();
    assertThatThrownBy(() -> links.link(t.editor, phone.id(), phone.id(), "paired_with", null))
        .isInstanceOf(ValidationException.class)
        .hasMessage("An item can't be linked to itself.");
    String consumable =
        tape.assetTag() + " is a consumable (tracked by quantity) and can't be linked.";
    // either side, any type
    assertThatThrownBy(() -> links.link(t.editor, phone.id(), tape.id(), "paired_with", null))
        .isInstanceOf(ValidationException.class)
        .hasMessage(consumable);
    assertThatThrownBy(() -> links.link(t.editor, tape.id(), phone.id(), "accessory_of", null))
        .isInstanceOf(ValidationException.class)
        .hasMessage(consumable);
    assertThat(links.links(phone.id())).isEmpty();
    assertThat(linkEvents(phone)).isZero();
  }

  /** FIXES 4.7: linked: takes a short tag (HL-230) like inv links does. */
  @Test
  void linkedFilterTakesShortTagsAndSeparatedPairsViewListsBoth() {
    Item mouse = add("Short mouse", "Tool");
    Item dongle = add("Short dongle", "Tool");
    links.link(t.editor, mouse.id(), dongle.id(), "paired_with", null);
    String shortTag =
        "hl-" + dev.homelabinv.core.util.AssetTags.number(mouse.assetTag()); // e.g. hl-230
    assertThat(names("linked:" + mouse.assetTag())).containsExactly("Short dongle");
    assertThat(names("linked:" + shortTag)).containsExactly("Short dongle");
    // the seeded saved view "Separated pairs" lists both once they are apart
    String view =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery("SELECT query FROM saved_views WHERE name = 'Separated pairs'")
                        .mapTo(String.class)
                        .one());
    assertThat(names(view)).doesNotContain("Short mouse", "Short dongle");
    items.move(t.editor, List.of(dongle.id()), drawer.id(), null);
    assertThat(names(view)).contains("Short mouse", "Short dongle");
  }
}
