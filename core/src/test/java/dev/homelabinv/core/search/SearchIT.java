package dev.homelabinv.core.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Phase 3 acceptance: every filter example from SPEC 10.2 works; search on 10,000 items < 1 s. */
class SearchIT {
  static TestDb t;
  static SearchService search;
  static ItemService items;
  static Location home;
  static Location rack;
  static Location shelf;
  static Item r730;
  static Item disk8;
  static Item disk4;
  static Item soldOne;
  static Item faulty;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("search");
    search = new SearchService(t.db);
    items = new ItemService(t.db);
    LocationService locs = new LocationService(t.db);
    home =
        locs.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    Location bsmt =
        locs.create(
            t.editor,
            new LocationInput(
                "Lab", null, LocationType.ROOM, home.id(), null, null, null, false, null));
    rack =
        locs.create(
            t.editor,
            new LocationInput(
                "Rack A", null, LocationType.RACK, bsmt.id(), 42, null, null, false, null));
    shelf =
        locs.create(
            t.editor,
            new LocationInput(
                "Shelf", "SH2", LocationType.SHELF, bsmt.id(), null, null, null, false, null));
    r730 =
        item(
            "Dell R730 #2",
            "Server",
            rack,
            Map.of(
                "mfr",
                "Dell",
                "model",
                "PowerEdge R730",
                "description",
                "iDRAC enterprise",
                "status",
                "deployed",
                "hostname",
                "pve02"),
            Map.of());
    disk8 =
        item(
            "WD Red 8TB",
            "Hard drive (HDD)",
            shelf,
            Map.of("serial", "WX8", "status", "spare"),
            Map.of("capacity_bytes", "8TB", "smart_status", "Warning"));
    disk4 =
        item(
            "WD Red 4TB",
            "Hard drive (HDD)",
            shelf,
            Map.of("serial", "WX4"),
            Map.of("capacity_bytes", "4TB", "smart_status", "OK"));
    faulty = item("Old SSD", "SSD (SATA/NVMe)", shelf, Map.of("condition", "faulty"), Map.of());
    soldOne = item("Sold laptop", "Laptop", shelf, Map.of(), Map.of());
    items.putInto(t.editor, r730.id(), List.of(disk4.id()), "Bay 1");
    items.addTags(t.editor, disk8.id(), List.of("10gbe", "spare"));
    items.addTags(t.editor, r730.id(), List.of("10gbe"));
    // status changes come in phase 4; set sold directly for the archived filter
    t.sql("UPDATE items SET status = 'sold' WHERE asset_tag = '" + soldOne.assetTag() + "'");
    // purchases: disk8 bought this year for 899 PLN, 36 months warranty → ends in > 90 days;
    // r730 bought 2025-03-01 for 2500, warranty ending in 30 days; disk4 2024-01-10, expired
    LocalDate today = LocalDate.now(java.time.ZoneId.of("Europe/Warsaw"));
    purchase(disk8, today.withDayOfMonth(1), "899.00", today.plusMonths(36), true);
    purchase(r730, LocalDate.of(2025, 3, 1), "2500.00", today.plusDays(30), false);
    purchase(disk4, LocalDate.of(2024, 1, 10), "300.00", LocalDate.of(2025, 1, 10), false);
    t.sql(
        "UPDATE items SET photo_id = UNHEX(REPLACE(UUID(), '-', '')) WHERE asset_tag = '"
            + r730.assetTag()
            + "'");
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item item(
      String name, String cat, Location loc, Map<String, Object> f, Map<String, Object> custom) {
    Map<String, Object> m = new HashMap<>(f);
    m.put("name", name);
    m.put("category", cat);
    m.put("location_id", loc.id());
    return items.create(t.editor, m, custom, List.of());
  }

  static void purchase(
      Item i, LocalDate ordered, String price, LocalDate warrantyEnd, boolean invoice) {
    String pid = UUID.randomUUID().toString().replace("-", "");
    t.sql(
        "INSERT INTO purchases (id, order_date, currency, invoice_attachment_id) VALUES (UNHEX('"
            + pid
            + "'), '"
            + ordered
            + "', 'PLN', "
            + (invoice ? "UNHEX(REPLACE(UUID(), '-', ''))" : "NULL")
            + ");"
            + "INSERT INTO purchase_lines (id, purchase_id, item_id, unit_price, warranty_end) VALUES (UNHEX(REPLACE(UUID(), '-', '')), UNHEX('"
            + pid
            + "'), "
            + "(SELECT id FROM items WHERE asset_tag = '"
            + i.assetTag()
            + "'), "
            + price
            + ", '"
            + warrantyEnd
            + "')");
  }

  static List<String> names(String filter) {
    List<String> out = new ArrayList<>();
    for (ItemRow r : search.page(filter, Sort.parse("name"), null, 200).rows()) {
      out.add(r.item().name());
    }
    return out;
  }

  @Test
  void everyFilterExampleFromSpec10_2() {
    assertThat(names("status:deployed,spare"))
        .containsExactlyInAnyOrder("Dell R730 #2", "WD Red 8TB");
    assertThat(names("cat:\"Hard drive\"")).containsExactlyInAnyOrder("WD Red 8TB", "WD Red 4TB");
    assertThat(names("loc:HOME-LAB-RACKA")).containsExactlyInAnyOrder("Dell R730 #2", "WD Red 4TB");
    assertThat(names("tag:10gbe")).containsExactlyInAnyOrder("Dell R730 #2", "WD Red 8TB");
    assertThat(names("tag:10gbe -tag:spare")).containsExactly("Dell R730 #2");
    assertThat(names("cond:faulty")).containsExactly("Old SSD");
    assertThat(names("mfr:dell")).containsExactly("Dell R730 #2");
    assertThat(names("parent:" + r730.assetTag())).containsExactly("WD Red 4TB");
    assertThat(names("parent:none")).doesNotContain("WD Red 4TB").contains("Dell R730 #2");
    assertThat(names("warranty:<90d")).containsExactly("Dell R730 #2");
    assertThat(names("warranty:expired")).containsExactly("WD Red 4TB");
    assertThat(names("bought:2025")).containsExactly("Dell R730 #2");
    assertThat(names("bought:>2024-06-01")).containsExactlyInAnyOrder("Dell R730 #2", "WD Red 8TB");
    assertThat(names("bought:this_year")).containsExactly("WD Red 8TB");
    assertThat(names("price:>500")).containsExactlyInAnyOrder("Dell R730 #2", "WD Red 8TB");
    assertThat(names("has:photo")).containsExactly("Dell R730 #2");
    assertThat(names("has:serial")).containsExactlyInAnyOrder("WD Red 8TB", "WD Red 4TB");
    assertThat(names("has:invoice")).containsExactly("WD Red 8TB");
    assertThat(names("-has:location")).isEmpty();
    assertThat(names("custom.capacity_bytes:>=8TB")).containsExactly("WD Red 8TB");
    assertThat(names("custom.smart_status:Warning")).containsExactly("WD Red 8TB");
    assertThat(names("archived:true")).contains("Sold laptop");
    assertThat(names("")).doesNotContain("Sold laptop");
    assertThat(names("status:sold")).containsExactly("Sold laptop");
    assertThat(names("r730 idrac")).containsExactly("Dell R730 #2");
    assertThat(names("pv")).containsExactly("Dell R730 #2"); // short word: LIKE fallback
    assertThatThrownBy(() -> names("loc:NOPE")).isInstanceOf(QueryParseException.class);
  }

  /** LABEL-REASSIGN 6.5 / 2.3: code-history:, label:, Previous codes, "Formerly on". */
  @Test
  void codeHistoryAndLabelFilters() {
    try (TestDb db = TestDb.fresh("codehist")) {
      ItemService is = new ItemService(db.db);
      SearchService ss = new SearchService(db.db);
      Location site =
          new LocationService(db.db)
              .create(
                  db.editor,
                  new LocationInput(
                      "Site", "SITE", LocationType.SITE, null, null, null, null, false, null));
      java.util.function.Function<String, Item> mk =
          n -> {
            Map<String, Object> m = new HashMap<>();
            m.put("name", n);
            m.put("category", "Tool");
            m.put("location_id", site.id());
            return is.create(db.editor, m, Map.of(), List.of());
          };
      Item a = mk.apply("Mouse A");
      Item b = mk.apply("Mouse B");
      Item c = mk.apply("Keyboard C");
      String x = a.assetTag();
      String y = b.assetTag();
      db.sql("UPDATE items SET status = 'sold' WHERE id = " + hex(a));
      var tags = new dev.homelabinv.core.service.TagService(db.db);
      var r =
          tags.reassign(
              db.editor,
              dev.homelabinv.core.service.ReassignRequest.move(x, b.id()).withAcceptWarnings(true));
      String aNew = r.from().assetTag();
      java.util.function.Function<String, List<String>> names =
          f ->
              ss.page(f, Sort.parse("name"), null, 200).rows().stream()
                  .map(row -> row.item().name())
                  .toList();

      // every item that ever had the code, the sold one included; short form works
      assertThat(names.apply("code-history:" + x)).containsExactly("Mouse A", "Mouse B");
      assertThat(names.apply("code-history:" + x.replaceFirst("-0+", "-")))
          .containsExactly("Mouse A", "Mouse B");
      assertThat(names.apply("code-history:" + y)).containsExactly("Mouse B");
      assertThat(names.apply("-code-history:" + x)).containsExactly("Keyboard C");

      // label state: B's moved label is outdated or none, C is printed, A is sold
      db.sql("UPDATE items SET label_state = 'printed' WHERE id = " + hex(c));
      assertThat(names.apply("label:printed")).containsExactly("Keyboard C");
      assertThat(names.apply("label:needed")).containsExactly("Mouse B");
      assertThat(names.apply("label:none,outdated")).contains("Mouse B");
      assertThatThrownBy(() -> names.apply("label:maybe")).hasMessageContaining("needed");
      // the seeded "Needs a label" view runs as stored
      String seeded =
          db.db
              .jdbi()
              .withHandle(
                  h ->
                      h.createQuery(
                              "SELECT query FROM saved_views WHERE name = 'Needs a label'"
                                  + " AND user_id IS NULL")
                          .mapTo(String.class)
                          .one());
      assertThat(names.apply(seeded)).containsExactly("Mouse B");

      // Previous codes column data
      Map<String, String> prev = new HashMap<>();
      for (ItemRow row : ss.page("archived:true", Sort.parse("name"), null, 50).rows()) {
        prev.put(row.item().name(), row.previousCodes());
      }
      assertThat(prev.get("Mouse A")).isEqualTo(x);
      assertThat(prev.get("Mouse B")).isEqualTo(y);
      assertThat(prev.get("Keyboard C")).isNull();

      // global search: current owner first, then "Formerly on Mouse A (until …)"
      GlobalSearch.Results g = new GlobalSearch(db.db).search(x);
      assertThat(g.items().get(0).id()).isEqualTo(b.id());
      assertThat(g.formerly())
          .singleElement()
          .satisfies(
              f -> {
                assertThat(f.itemId()).isEqualTo(a.id());
                assertThat(f.itemCodeNow()).isEqualTo(aNew);
                assertThat(f.text()).startsWith("Formerly on Mouse A (until 20");
              });
      // a retired code shows only its history
      GlobalSearch.Results gy = new GlobalSearch(db.db).search(y);
      assertThat(gy.formerly()).extracting(GlobalSearch.Former::itemId).containsExactly(b.id());
    }
  }

  static String hex(Item i) {
    return "UNHEX('" + i.id().toString().replace("-", "") + "')";
  }

  @Test
  void globalSearchRanksExactMatchesFirst() {
    GlobalSearch g = new GlobalSearch(t.db);
    assertThat(g.search(disk8.assetTag().replace("-0000", "-")).items().get(0).id())
        .isEqualTo(disk8.id());
    assertThat(g.search("WX4").items().get(0).id()).isEqualTo(disk4.id());
    assertThat(g.search("pve02").items().get(0).id()).isEqualTo(r730.id());
    assertThat(g.search("HOME-LAB").locations()).isNotEmpty();
    GlobalSearch.Results laptop = g.search("laptop");
    assertThat(laptop.items()).extracting(Item::name).containsExactly("Sold laptop");
  }

  @Test
  void findAnyItemUnderOneSecondOnTenThousand() {
    try (TestDb big = TestDb.fresh("perf")) {
      LocationService locs = new LocationService(big.db);
      Location h =
          locs.create(
              big.editor,
              new LocationInput(
                  "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
      String hid = h.id().toString().replace("-", "");
      // bulk seed straight in SQL (the services are tested elsewhere); 10,000 items
      StringBuilder sb = new StringBuilder();
      for (int i = 1; i <= 10_000; i++) {
        if (sb.length() == 0) {
          sb.append(
              "INSERT INTO items (id, asset_tag, name, category_id, location_id, serial_number, model, hostname) VALUES ");
        } else {
          sb.append(',');
        }
        sb.append(
            String.format(
                "(UNHEX(REPLACE(UUID(), '-', '')), 'HL-%06d', 'Item %d %s', (SELECT id FROM categories WHERE name = 'Spare part'), UNHEX('%s'), 'SN%07d', 'Model %d', 'host%d')",
                i, i, i % 7 == 0 ? "Dell PowerEdge" : "Generic widget", hid, i, i % 50, i));
        if (i % 1000 == 0) {
          big.sql(sb.toString());
          sb.setLength(0);
        }
      }
      big.sql("UPDATE sequences SET next_val = 10001 WHERE name = 'asset_tag'");
      assertThat(big.count("SELECT COUNT(*) FROM items")).isEqualTo(10_000);
      GlobalSearch g = new GlobalSearch(big.db);
      SearchService s = new SearchService(big.db);
      g.search("warm-up");
      for (String q :
          List.of("HL-7321", "SN0004242", "host9999", "PowerEdge", "widget 777", "zz")) {
        long t0 = System.nanoTime();
        g.search(q);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(ms).as("global search '%s' took %d ms", q, ms).isLessThan(1000);
      }
      for (String f :
          List.of("PowerEdge", "Item 4242", "cat:\"Spare part\" widget", "loc:HOME", "")) {
        long t0 = System.nanoTime();
        s.page(f, Sort.parse("-updated_at"), null, 200);
        s.count(f);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertThat(ms).as("items filter '%s' took %d ms", f, ms).isLessThan(1000);
      }
      // keyset paging walks all rows exactly once
      int seen = 0;
      ItemSearchDao.Cursor c = null;
      do {
        ItemSearchDao.Page p = s.page("", Sort.parse("name"), c, 200);
        seen += p.rows().size();
        c = p.next();
      } while (c != null);
      assertThat(seen).isEqualTo(10_000);
    }
  }
}
