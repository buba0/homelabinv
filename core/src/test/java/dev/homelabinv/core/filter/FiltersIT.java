package dev.homelabinv.core.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterNode.Group;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.NoteService;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.core.testing.TestDb;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FILTERS.md 9.2 integration tests against MySQL 8 (Testcontainers). */
class FiltersIT {
  static TestDb t;
  static SearchService search;
  static ItemService items;
  static Location site;
  static Location room;
  static Location rackA;
  static Location rackB;
  static Location shelf;
  static UUID network;
  static UUID servers;
  static UUID switches;
  static Item core;
  static Item server;
  static Item retiredSwitch;
  static Item lodz;
  static Item disk;

  @BeforeAll
  static void seed() {
    t = TestDb.fresh("filters");
    search = new SearchService(t.db);
    items = new ItemService(t.db);
    LocationService ls = new LocationService(t.db);
    site = ls.create(t.editor, loc("Lab", "LAB", LocationType.SITE, null));
    room = ls.create(t.editor, loc("Server room", "SRV", LocationType.ROOM, site.id()));
    rackA = ls.create(t.editor, loc("Rack A", "RACKA", LocationType.RACK, room.id()));
    rackB = ls.create(t.editor, loc("Rack B", "RACKB", LocationType.RACK, room.id()));
    shelf = ls.create(t.editor, loc("Shelf 2", "SH2", LocationType.SHELF, rackA.id()));
    // categories: Network > Switches, Servers; custom fields on Servers and Switches
    network = UUID.randomUUID();
    servers = UUID.randomUUID();
    switches = UUID.randomUUID();
    t.db.useTransaction(
        h -> {
          h.createUpdate(
                  "INSERT INTO categories (id, name) VALUES (:n, 'Network'), (:s, 'Servers')")
              .bind("n", network)
              .bind("s", servers)
              .execute();
          h.createUpdate("INSERT INTO categories (id, name, parent_id) VALUES (:w, 'Switches', :n)")
              .bind("w", switches)
              .bind("n", network)
              .execute();
          for (UUID cat : List.of(servers, switches)) {
            h.createUpdate(
                    "INSERT INTO custom_field_defs (id, category_id, field_key, label, type, unit, options)"
                        + " VALUES (:i, :c, 'ram', 'RAM', 'int', 'GB', NULL),"
                        + " (:j, :c, 'poe', 'PoE', 'bool', NULL, NULL),"
                        + " (:k, :c, 'os', 'OS', 'select', NULL, JSON_ARRAY('IOS', 'Debian')),"
                        + " (:l, :c, 'roles', 'Roles', 'multi_select', NULL, JSON_ARRAY('core', 'poe', 'vm'))")
                .bind("i", UUID.randomUUID())
                .bind("j", UUID.randomUUID())
                .bind("k", UUID.randomUUID())
                .bind("l", UUID.randomUUID())
                .bind("c", cat)
                .execute();
          }
        });
    core =
        item(
            "Core switch",
            switches,
            shelf,
            Map.of("ram", 2, "poe", true, "os", "IOS", "roles", List.of("core", "poe")));
    server =
        item(
            "Big server",
            servers,
            rackB,
            Map.of("ram", 64, "os", "Debian", "roles", List.of("vm")));
    retiredSwitch = item("Old switch", switches, rackA, Map.of("ram", 1));
    t.db.useTransaction(
        h ->
            h.createUpdate("UPDATE items SET status = 'sold' WHERE id = :i")
                .bind("i", retiredSwitch.id())
                .execute());
    lodz = item("Zasilacz Łódź", network, room, Map.of());
    disk = item("Disk 100% _special_ \\path", servers, site, Map.of());
    // warranty: core ends in 30 days, server ended last year
    t.db.useTransaction(
        h -> {
          UUID p = UUID.randomUUID();
          h.createUpdate("INSERT INTO purchases (id, order_date, currency) VALUES (:p, :d, 'PLN')")
              .bind("p", p)
              .bind("d", LocalDate.now().minusYears(2))
              .execute();
          h.createUpdate(
                  "INSERT INTO purchase_lines (id, purchase_id, item_id, unit_price, quantity, warranty_end)"
                      + " VALUES (:a, :p, :c, 900, 1, :w1), (:b, :p, :s, 4000, 1, :w2)")
              .bind("a", UUID.randomUUID())
              .bind("b", UUID.randomUUID())
              .bind("p", p)
              .bind("c", core.id())
              .bind("s", server.id())
              .bind("w1", LocalDate.now().plusDays(30))
              .bind("w2", LocalDate.now().minusYears(1))
              .execute();
        });
    new NoteService(t.db).add(t.editor, server.id(), null, "note", "RMA opened for fan", false);
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static LocationInput loc(String name, String code, LocationType type, UUID parent) {
    return new LocationInput(
        name, code, type, parent, type == LocationType.RACK ? 42 : null, null, null, false, null);
  }

  static Item item(String name, UUID cat, Location where, Map<String, Object> custom) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category_id", cat);
    f.put("location_id", where.id());
    return items.create(t.editor, f, custom, List.of());
  }

  static int itemRows() {
    return t.db
        .jdbi()
        .withHandle(h -> h.createQuery("SELECT COUNT(*) FROM items").mapTo(Integer.class).one());
  }

  static List<String> names(String filter) {
    List<String> out = new ArrayList<>();
    for (ItemRow r : search.page(filter, Sort.parse("name"), null, 500).rows()) {
      out.add(r.item().name());
    }
    return out;
  }

  static List<String> names(FilterSpec spec) {
    List<String> out = new ArrayList<>();
    for (ItemRow r : search.page(spec, Sort.parse("name"), null, 500).rows()) {
      out.add(r.item().name());
    }
    return out;
  }

  /** Every field × every operator compiles and runs (generated from the registry, 9.2). */
  @Test
  void everyFieldAndOperatorRuns() {
    FieldRegistry reg = t.db.jdbi().withHandle(ItemFields::registry);
    assertThat(reg.byKey("cf:ram")).as("custom fields are in the registry").isPresent();
    int ran = 0;
    for (Field f : reg.fields()) {
      for (Cmp c : f.type().ops) {
        Object v = sample(f, c);
        FilterSpec spec = FilterSpec.of("items", new Cond(f.key(), c, v, Map.of(), false));
        try {
          search.count(spec);
        } catch (RuntimeException e) {
          throw new AssertionError(f.key() + " " + c + " " + v + ": " + e.getMessage(), e);
        }
        ran++;
      }
    }
    assertThat(ran).isGreaterThan(300);
  }

  static Object sample(Field f, Cmp c) {
    if (c.unary()) {
      return null;
    }
    return switch (f.type()) {
      case TEXT -> c == Cmp.ANY_OF ? List.of("a", "b") : "x";
      case NUMBER, MONEY, COUNT -> c == Cmp.BETWEEN ? List.of("1", "10") : "5";
      case DATE ->
          switch (c) {
            case BETWEEN -> List.of("2024-01-01", "2026-12-31");
            case LAST, NEXT, AGO, AHEAD -> Map.of("n", 30, "unit", "d");
            case THIS -> "month";
            default -> "2025-03";
          };
      case CHOICE, TAGS -> List.of("x");
      case REF ->
          List.of(
              f.ref() == Field.Ref.LOCATION ? rackA.id().toString() : UUID.randomUUID().toString());
      case WORDS -> List.of("switch");
      default -> null;
    };
  }

  /** Acceptance 9.4: the builder tree and the text give the same rows. */
  @Test
  void builderAndTextAgree() {
    String text =
        "cat:Network,Servers warranty:next90d (loc:\"Rack A\" OR loc:\"Rack B\") -status:sold";
    List<String> byText = names(text);
    assertThat(byText).containsExactly("Core switch");
    Group tree =
        Group.and(
            List.of(
                new Cond(
                    "category",
                    Cmp.ANY_OF,
                    List.of(network.toString(), servers.toString()),
                    Map.of("inside", true),
                    false),
                Cond.of("warranty_end", Cmp.NEXT, Map.of("n", 90, "unit", "d")),
                new Group(
                    FilterNode.Op.OR,
                    List.of(
                        new Cond(
                            "location",
                            Cmp.IS,
                            rackA.id().toString(),
                            Map.of("inside", true),
                            false),
                        new Cond(
                            "location",
                            Cmp.IS,
                            rackB.id().toString(),
                            Map.of("inside", true),
                            false)),
                    false),
                new Cond("status", Cmp.ANY_OF, List.of("sold"), Map.of(), true)));
    assertThat(names(new FilterSpec(1, "items", tree))).isEqualTo(byText);
  }

  @Test
  void includingInsideAcrossFourLevels() {
    assertThat(names("loc:LAB"))
        .contains("Core switch", "Big server", "Zasilacz Łódź", "Disk 100% _special_ \\path");
    assertThat(names("loc:RACKA")).containsExactly("Core switch"); // on Shelf 2 inside Rack A
    assertThat(names("loc=RACKA")).isEmpty();
    assertThat(names("site:LAB")).hasSize(4);
    assertThat(names("cat:Network"))
        .containsExactly("Core switch", "Zasilacz Łódź"); // Switches inside
  }

  @Test
  void customFieldsAcrossCategoriesAndEmpty() {
    assertThat(names("cf.ram:>=32")).containsExactly("Big server");
    assertThat(names("cf.ram:<=4")).containsExactly("Core switch");
    assertThat(names("cf.poe:yes")).containsExactly("Core switch");
    assertThat(names("cf.os:Debian")).containsExactly("Big server");
    assertThat(names("cf.roles:core")).containsExactly("Core switch");
    assertThat(names("cf.ram:none")).contains("Zasilacz Łódź").doesNotContain("Big server");
  }

  @Test
  void existsWithTextNotesAndMoney() {
    assertThat(names("notes:rma")).containsExactly("Big server");
    assertThat(names("has:notes")).containsExactly("Big server");
    assertThat(names("price>1000")).containsExactly("Big server");
    assertThat(names("warranty:expired")).containsExactly("Big server");
    assertThat(names("value:900")).containsExactly("Core switch");
  }

  @Test
  void polishLettersMatchWithTheRealCollation() {
    assertThat(names("name:łodz")).containsExactly("Zasilacz Łódź");
    assertThat(names("name:ŁÓDŹ")).containsExactly("Zasilacz Łódź");
    assertThat(names("zasilacz")).containsExactly("Zasilacz Łódź");
  }

  @Test
  void injectionAndWildcardsStayValues() {
    for (String evil :
        List.of(
            "'; DROP TABLE items; --", "%", "_", "\\", "\" OR 1=1 --", "^XA^FDx^FS^XZ", "~JR")) {
      Group g =
          Group.and(List.of(Cond.of("name", Cmp.CONTAINS, evil), Cond.of("model", Cmp.IS, evil)));
      assertThat(search.count(new FilterSpec(1, "items", g))).as(evil).isZero();
    }
    assertThat(names("name:\"100%\"")).containsExactly("Disk 100% _special_ \\path");
    assertThat(names("name:\"_special_\"")).containsExactly("Disk 100% _special_ \\path");
    assertThat(names("name:\"\\\\path\"")).containsExactly("Disk 100% _special_ \\path");
    assertThat(names("name:*switch")).containsExactly("Core switch");
    assertThatThrownBy(
            () -> search.count(FilterSpec.of("items", Cond.of("name; DROP", Cmp.IS, "x"))))
        .isInstanceOf(FilterException.class);
    assertThatThrownBy(() -> Sort.parse("name;DROP")).isInstanceOf(IllegalArgumentException.class);
    assertThat(itemRows()).isGreaterThan(0);
  }

  /** FILTERS 8.6 / 2.2: value counts leave out the field's own top-level condition. */
  @Test
  void facetCountsLeaveOutTheFieldsOwnCondition() {
    ListFilterService lf = new ListFilterService(t.db);
    FilterSpec spec = search.parse("status:in-stock loc:SRV");
    List<String> keys = List.of("in_stock", "in_use", "retired");
    var counts = lf.facets("items", spec, "status", keys);
    for (String k : keys) {
      assertThat(counts.get(k))
          .as(k)
          .isEqualTo(search.count("loc:SRV status:" + k.replace('_', '-')));
    }
    // inside an OR group the field's condition stays
    FilterSpec or = search.parse("(status:in-stock OR name:core) loc:SRV");
    assertThat(ListFilterService.without(or, "status")).isEqualTo(or);
    // too many values: no counts
    List<String> many = new java.util.ArrayList<>();
    for (int i = 0; i <= ListFilterService.MAX_FACETS; i++) {
      many.add("k" + i);
    }
    assertThat(lf.facets("items", spec, "status", many)).isEmpty();
    // another screen
    var loc =
        lf.facets("locations", lf.parse("locations", "type:rack"), "type", List.of("rack", "room"));
    assertThat(loc.get("rack"))
        .isEqualTo(lf.count("locations", lf.parse("locations", "type:rack")));
    assertThat(loc.get("room"))
        .isEqualTo(lf.count("locations", lf.parse("locations", "type:room")));
  }

  @Test
  void archivedOnlyWhenAskedAndPendingLabelsNever() {
    assertThat(names("")).doesNotContain("Old switch");
    assertThat(names("status:sold")).containsExactly("Old switch");
    assertThat(names("archived:yes")).contains("Old switch", "Core switch");
    int before = search.count("");
    t.db.useTransaction(
        h ->
            h.createUpdate(
                    "INSERT INTO tag_pool (asset_tag, printed_at) VALUES ('HL-999990', UTC_TIMESTAMP(6))")
                .execute());
    assertThat(search.count("")).isEqualTo(before);
    assertThat(search.count("archived:yes")).isEqualTo(before + 1);
    assertThat(names("code:HL-999990")).isEmpty();
  }

  @Test
  void viewsSaveShareRestrictAndSurviveRenamesAndCodeMoves() {
    ViewService vs = new ViewService(t.db);
    FilterSpec rackSpec = search.parse("loc:RACKA cf.ram:<=4");
    ViewService.View mine =
        vs.save(
            t.editor,
            new ViewService.Input(
                null,
                0,
                "items",
                "Small in Rack A",
                rackSpec,
                "name",
                List.of("asset_tag", "name"),
                null,
                true,
                true,
                false,
                null,
                false));
    assertThat(mine.kind()).isEqualTo(ViewService.Kind.MINE);
    assertThat(mine.query()).contains("loc:LAB-SRV-RACKA");
    assertThat(mine.shared()).isTrue();
    // a new view's suggested name reads its top-level conditions
    assertThat(vs.suggestName(rackSpec)).contains(" · ").doesNotEndWith(".");
    assertThat(vs.suggestName(FilterSpec.empty("items"))).isEqualTo("All items");
    // a viewer sees it as shared and can't change it; nor share their own
    ViewService.View seen = vs.byName(t.viewer, "items", "Small in Rack A").orElseThrow();
    assertThat(seen.kind()).isEqualTo(ViewService.Kind.SHARED);
    assertThat(seen.editableBy(t.viewer)).isFalse();
    assertThatThrownBy(
            () ->
                vs.save(
                    t.viewer,
                    new ViewService.Input(
                        seen.id(),
                        seen.version(),
                        "items",
                        "x",
                        rackSpec,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        null,
                        false)))
        .isInstanceOf(PermissionDeniedException.class);
    assertThatThrownBy(
            () ->
                vs.save(
                    t.viewer,
                    new ViewService.Input(
                        null, 0, "items", "mine", rackSpec, null, null, null, true, false, false,
                        null, false)))
        .isInstanceOf(PermissionDeniedException.class);
    // built-ins are read-only and every one of them parses with the new syntax
    List<ViewService.View> all = vs.list(t.editor, "items");
    assertThat(all)
        .filteredOn(v -> v.kind() == ViewService.Kind.BUILTIN)
        .extracting(ViewService.View::name)
        .contains("Warranty ending soon", "Overdue", "Lost track", "Needs a label", "Low stock");
    for (ViewService.View b : all) {
      if (b.kind() == ViewService.Kind.BUILTIN) {
        assertThat(b.editableBy(t.admin)).isFalse();
        search.count(vs.spec(b)); // runs
      }
    }
    assertThat(names(vs.spec(vs.byName(t.editor, "items", "Warranty ending soon").orElseThrow())))
        .containsExactly("Core switch");
    // rename the location: the view still finds the item (stored by id)
    t.db.useTransaction(
        h ->
            h.createUpdate("UPDATE locations SET name = 'Rack Alpha' WHERE id = :i")
                .bind("i", rackA.id())
                .execute());
    assertThat(names(vs.spec(vs.find(t.editor, mine.id()).orElseThrow())))
        .containsExactly("Core switch");
    // pins, order, shortcuts, default view
    vs.pin(t.editor, mine.id(), true);
    vs.shortcut(t.editor, mine.id(), 1);
    assertThat(vs.byShortcut(t.editor, 1)).map(ViewService.View::id).contains(mine.id());
    assertThat(vs.nextFreeShortcut(t.editor)).isEqualTo(2);
    vs.setDefaultView(t.editor, "items", mine.id());
    assertThat(vs.defaultView(t.editor, "items")).map(ViewService.View::id).contains(mine.id());
    assertThat(vs.pinnedByOthers(t.editor, mine.id())).isZero();
    // export → import drops unknown fields
    String json =
        vs.export(vs.find(t.editor, mine.id()).orElseThrow()).replace("\"cf:ram\"", "\"cf:gone\"");
    ViewService.Imported imp = vs.read(json);
    assertThat(imp.dropped()).containsExactly("cf:gone");
    // LABEL-REASSIGN: a code filter follows a reassignment, a link by id needs nothing
    String oldCode = server.assetTag();
    ViewService.View byCode =
        vs.save(
            t.editor,
            new ViewService.Input(
                null,
                0,
                "items",
                "That server",
                search.parse("code:" + oldCode),
                null,
                null,
                null,
                false,
                false,
                false,
                null,
                false));
    Item target = item("Replacement", servers, rackB, Map.of());
    TagService tags = new TagService(t.db);
    tags.reassign(t.editor, ReassignRequest.move(oldCode, target.id()));
    String newOfServer = items.get(server.id()).assetTag();
    tags.updateSavedView(t.editor, byCode.id(), oldCode, newOfServer);
    assertThat(names(vs.spec(vs.find(t.editor, byCode.id()).orElseThrow())))
        .containsExactly("Big server");
  }

  @Test
  void lostTrackIncludesOldItemsNeverScanned() {
    t.db.useTransaction(
        h ->
            h.createUpdate(
                    "UPDATE items SET created_at = UTC_TIMESTAMP(6) - INTERVAL 400 DAY WHERE id = :i")
                .bind("i", lodz.id())
                .execute());
    ViewService vs = new ViewService(t.db);
    assertThat(names(vs.spec(vs.byName(t.editor, "items", "Lost track").orElseThrow())))
        .containsExactly("Zasilacz Łódź");
  }

  @Test
  void conditionOnADeletedLocationIsKeptButIgnored() {
    LocationService ls = new LocationService(t.db);
    Location gone = ls.create(t.editor, loc("Old shelf", "OLD", LocationType.SHELF, room.id()));
    FilterSpec spec =
        FilterSpec.of(
            "items",
            new Cond("location", Cmp.IS, gone.id().toString(), Map.of("inside", true), false),
            Cond.of("name", Cmp.CONTAINS, "switch"));
    assertThat(names(spec)).isEmpty();
    assertThat(search.broken(spec)).isEmpty();
    t.db.useTransaction(
        h ->
            h.createUpdate("UPDATE locations SET deleted_at = UTC_TIMESTAMP(6) WHERE id = :i")
                .bind("i", gone.id())
                .execute());
    assertThat(names(spec)).containsExactly("Core switch");
    assertThat(search.broken(spec)).containsExactly("Location");
  }

  @Test
  void relativeDatesInViewsStayRelative() {
    FilterSpec s = search.parse("warranty:next90d");
    assertThat(s.json())
        .contains("\"n\":90")
        .doesNotContain(LocalDate.now().plusDays(90).toString());
    FilterCompiler c = new FilterCompiler(ItemFields.builtInRegistry(), ZoneOffset.UTC);
    assertThat(c.compile(s.root()).params()).containsValue(LocalDate.now(ZoneOffset.UTC));
  }
}
