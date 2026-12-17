package dev.homelabinv.core.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.scan.AuditService;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.CsvService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.ReportService;
import dev.homelabinv.core.testing.TestDb;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FILTERS.md 7.2: a filter used by export, reports, print and bulk (core side). */
class FilterUsesIT {
  static TestDb t;
  static SearchService search;
  static ItemService items;
  static Location site;
  static Location rack;
  static Location shelf;
  static Location store;
  static Location bench;
  static Item web;
  static Item db;
  static Item spare;
  static Item broken;

  @BeforeAll
  static void seed() {
    t = TestDb.fresh("filteruses");
    search = new SearchService(t.db);
    items = new ItemService(t.db);
    LocationService ls = new LocationService(t.db);
    site = ls.create(t.editor, loc("Home", "HOME", LocationType.SITE, null));
    Location room = ls.create(t.editor, loc("Lab", "LAB", LocationType.ROOM, site.id()));
    rack = ls.create(t.editor, loc("Rack", "RACK", LocationType.RACK, room.id()));
    shelf = ls.create(t.editor, loc("Shelf", "SHELF", LocationType.SHELF, room.id()));
    // audit tests add their own items here, away from the rows other tests count
    store = ls.create(t.editor, loc("Store", "STORE", LocationType.ROOM, site.id()));
    bench = ls.create(t.editor, loc("Bench", "BENCH", LocationType.ROOM, site.id()));
    web =
        item(
            "Web server",
            rack,
            Map.of("status", Status.DEPLOYED, "power_draw_w", 100, "hostname", "web01"));
    db =
        item(
            "Database server",
            rack,
            Map.of("status", Status.DEPLOYED, "power_draw_w", 250, "hostname", "db01"));
    spare = item("Spare disk", shelf, Map.of());
    broken = item("Broken switch", shelf, Map.of("power_draw_w", 40));
    t.db.useTransaction(
        h -> {
          UUID p1 = UUID.randomUUID();
          UUID p2 = UUID.randomUUID();
          h.createUpdate(
                  "INSERT INTO purchases (id, order_date, currency, shipping_cost) VALUES"
                      + " (:p1, :d, 'PLN', 10), (:p2, :d, 'PLN', 7)")
              .bind("p1", p1)
              .bind("p2", p2)
              .bind("d", LocalDate.now().minusYears(1))
              .execute();
          h.createUpdate(
                  "INSERT INTO purchase_lines (id, purchase_id, item_id, unit_price, quantity)"
                      + " VALUES (:a, :p1, :w, 1000, 1), (:b, :p1, :d, 3000, 1), (:c, :p2, :s, 50, 1)")
              .bind("a", UUID.randomUUID())
              .bind("b", UUID.randomUUID())
              .bind("c", UUID.randomUUID())
              .bind("p1", p1)
              .bind("p2", p2)
              .bind("w", web.id())
              .bind("d", db.id())
              .bind("s", spare.id())
              .execute();
        });
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static LocationInput loc(String name, String code, LocationType type, UUID parent) {
    return new LocationInput(
        name, code, type, parent, type == LocationType.RACK ? 42 : null, null, null, false, null);
  }

  static Item item(String name, Location where, Map<String, Object> extra) {
    Map<String, Object> f = new LinkedHashMap<>();
    f.put("name", name);
    f.put("category_id", "Server");
    f.put("location_id", where.id());
    f.putAll(extra);
    return items.create(t.editor, f, Map.of(), List.of());
  }

  static List<String> names(List<ItemRow> rows) {
    return rows.stream().map(r -> r.item().name()).toList();
  }

  // ------------------------------------------------------------------ plumbing

  @Test
  void allReturnsEveryRowInTheSortOrder() {
    FilterSpec servers = search.parse("name:server");
    assertThat(names(search.all(servers, Sort.parse("-name"))))
        .containsExactly("Web server", "Database server");
    assertThat(search.all(FilterSpec.empty("items"), Sort.parse("name")))
        .hasSize(search.count(FilterSpec.empty("items")));
  }

  @Test
  void matchingPicksTheIdsThatMatch() {
    FilterSpec deployed = search.parse("status:deployed");
    assertThat(search.matching(deployed, List.of(web.id(), spare.id(), broken.id())))
        .containsExactly(web.id());
    assertThat(search.matching(deployed, List.of())).isEmpty();
  }

  @Test
  void targetCombinesAViewAndAFilter() {
    ViewService vs = new ViewService(t.db);
    vs.save(
        t.editor,
        new ViewService.Input(
            null,
            0,
            "items",
            "On the shelf",
            search.parse("loc:SHELF"),
            "-name",
            null,
            null,
            false,
            false,
            false,
            null,
            false));
    SearchService.Target v = search.target(t.editor, "on the shelf", null);
    assertThat(v.label()).isEqualTo("On the shelf");
    assertThat(v.sort()).isEqualTo("-name");
    assertThat(names(search.all(v.spec(), Sort.parse(v.sort()))))
        .containsExactly("Spare disk", "Broken switch");
    SearchService.Target narrowed = search.target(t.editor, "On the shelf", "name:spare");
    assertThat(narrowed.label()).isEqualTo("On the shelf · name:spare");
    assertThat(names(search.all(narrowed.spec(), Sort.parse("name"))))
        .containsExactly("Spare disk");
    assertThat(search.target(t.editor, null, null).spec().isEmpty()).isTrue();
    assertThatThrownBy(() -> search.target(t.editor, "No such view", null))
        .isInstanceOf(NotFoundException.class);
    // another user's private view isn't found by name
    assertThatThrownBy(() -> search.target(t.viewer, "On the shelf", null))
        .isInstanceOf(NotFoundException.class);
  }

  // ------------------------------------------------------------------ CSV export

  @Test
  void csvExportOfAFilterHasExactlyItsRowsInItsSort() {
    String csv =
        new CsvService(t.db)
            .export(
                t.viewer,
                search.parse("loc:RACK"),
                Sort.parse("-name"),
                CsvService.ExportOptions.NONE);
    List<String> lines = csv.lines().toList();
    assertThat(lines).hasSize(3);
    assertThat(lines.get(1)).contains("Web server");
    assertThat(lines.get(2)).contains("Database server");
    assertThat(lines.get(0)).startsWith("asset_tag,");
  }

  @Test
  void csvTableExportWritesTheGivenColumns() {
    String csv =
        new CsvService(t.db)
            .exportTable(
                t.viewer, List.of("Tag", "Name"), List.of(List.of("HL-1", "A, \"b\""), List.of()));
    assertThat(csv.lines().toList()).startsWith("Tag,Name", "HL-1,\"A, \"\"b\"\"\"");
  }

  // ------------------------------------------------------------------ reports

  @Test
  void reportsAreLimitedToTheFilter() {
    ReportService rs = new ReportService(t.db);
    // power: only deployed items count; limited to the web server
    ReportService.Table all = rs.report("power");
    assertThat(all.rows())
        .anySatisfy(r -> assertThat(r).containsSubsequence("rack", "HOME-LAB-RACK", "350"));
    ReportService.Table limited = rs.report("power", search.parse("name:web"), "web only");
    assertThat(limited.title()).endsWith("· limited to: web only");
    assertThat(limited.rows())
        .anySatisfy(r -> assertThat(r).containsSubsequence("rack", "HOME-LAB-RACK", "100"))
        .noneSatisfy(r -> assertThat(r).contains("350"));
    // an empty filter is no limit
    assertThat(rs.report("power", FilterSpec.empty("items"), "x").title()).isEqualTo(all.title());

    // value: purchases of the matching items; shipping of their purchases only
    ReportService.Table value = rs.report("value", search.parse("loc:RACK"), "rack");
    assertThat(value.rows())
        .anySatisfy(r -> assertThat(r).containsExactly("year", yearAgo(), "4000.00", "2"))
        .anySatisfy(r -> assertThat(r).containsExactly("total", "shipping", "10.00", ""))
        .anySatisfy(r -> assertThat(r).containsExactly("total", "bought", "4010.00", ""));
    ReportService.Table valueAll = rs.report("value");
    assertThat(valueAll.rows())
        .anySatisfy(r -> assertThat(r).containsExactly("total", "shipping", "17.00", ""));

    // insurance and disks take the limit too
    ReportService.Table ins = rs.report("insurance", search.parse("loc:SHELF"), "shelf");
    assertThat(ins.rows())
        .extracting(r -> r.get(2))
        .containsExactlyInAnyOrder("Spare disk", "Broken switch");
    assertThat(rs.report("disks", search.parse("name:nothing-matches"), "none").rows()).isEmpty();
  }

  static String yearAgo() {
    return String.valueOf(LocalDate.now().minusYears(1).getYear());
  }

  // ------------------------------------------------------------------ audits (7.2)

  @Test
  void auditFromAFilterExpectsTheFilterResultAsASnapshot() {
    AuditService a = new AuditService(t.db);
    // a fresh item, so this test owns its data
    Item lamp = item("Audit lamp", store, Map.of());
    Item lamp2 = item("Audit lamp two", store, Map.of());
    AuditService.Session s =
        a.startFromFilter(t.editor, "Lamps check", search.parse("name:\"audit lamp\""), null);
    assertThat(s.fromFilter()).isTrue();
    assertThat(s.locationId()).isNull();
    assertThat(s.title()).isEqualTo("Lamps check");
    assertThat(a.openFor(t.editor)).extracting(AuditService.Session::id).contains(s.id());
    AuditService.State st = a.state(s.id());
    assertThat(st.expectedTotal()).isEqualTo(2);
    assertThat(st.expected())
        .extracting(Item::name)
        .containsExactly("Audit lamp", "Audit lamp two");

    // the snapshot: an item renamed out of the filter is still expected, a new match is not
    items.update(t.editor, lamp2.id(), lamp2.version(), Map.of("name", "Renamed"), null);
    Item lamp3 = item("Audit lamp three", store, Map.of());
    assertThat(a.state(s.id()).expectedTotal()).isEqualTo(2);

    assertThat(a.scan(t.editor, s.id(), lamp.assetTag()).result()).isEqualTo("found");
    AuditService.ScanOutcome mis = a.scan(t.editor, s.id(), lamp3.assetTag());
    assertThat(mis.result()).isEqualTo("misplaced");
    // no location: nothing to move "here"
    assertThatThrownBy(() -> a.moveHere(t.editor, s.id(), lamp3.id()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("no location");
    AuditService.Summary sum = a.finish(t.editor, s.id());
    assertThat(sum.found()).isEqualTo(1);
    assertThat(sum.missing()).extracting(Item::id).containsExactly(lamp2.id());
    // the history of the scan names the audit
    String changes =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery(
                            "SELECT CAST(changes AS CHAR) FROM history_events"
                                + " WHERE entity_id = :i AND action = 'scan'")
                        .bind("i", lamp.id())
                        .mapTo(String.class)
                        .one());
    assertThat(changes).contains("Lamps check");
    assertThat(a.lastAudited()).doesNotContainKey(null);
  }

  @Test
  void auditFromAFilterWithALocationCanMoveItemsThere() {
    AuditService a = new AuditService(t.db);
    Item fan = item("Audit fan", store, Map.of());
    Item other = item("Audit heater", store, Map.of());
    AuditService.Session s =
        a.startFromFilter(t.editor, null, search.parse("name:\"audit fan\""), bench.id());
    assertThat(s.title()).isEqualTo("Filter audit");
    assertThat(s.locationCode()).isEqualTo(bench.code());
    assertThat(a.state(s.id()).expected()).extracting(Item::id).containsExactly(fan.id());
    assertThat(a.scan(t.editor, s.id(), other.assetTag()).result()).isEqualTo("misplaced");
    assertThat(a.moveHere(t.editor, s.id(), other.id()).locationId()).isEqualTo(bench.id());
    // "Start audit here" on the bench is the bench's own audit, not the filter audit held there
    AuditService.Session here = a.start(t.editor, bench.id(), true);
    assertThat(here.id()).isNotEqualTo(s.id());
    assertThat(here.fromFilter()).isFalse();
    a.cancel(t.editor, here.id());
    // nor does a finished filter audit count as the bench's last audit
    a.finish(t.editor, s.id());
    assertThat(a.lastAudited()).doesNotContainKey(bench.id());
  }

  @Test
  void auditFromAFilterRefusesEmptyResultsAndViewers() {
    AuditService a = new AuditService(t.db);
    assertThatThrownBy(
            () -> a.startFromFilter(t.editor, "x", search.parse("name:nothing-like-this"), null))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("No items match");
    assertThatThrownBy(() -> a.startFromFilter(t.viewer, "x", search.parse("name:web"), null))
        .isInstanceOf(PermissionDeniedException.class);
    // location audits still work as before
    AuditService.Session loc = a.start(t.editor, rack.id(), true);
    assertThat(loc.fromFilter()).isFalse();
    assertThat(loc.title()).isEqualTo(rack.code());
    assertThat(a.state(loc.id()).expectedTotal()).isGreaterThanOrEqualTo(2);
    a.cancel(t.editor, loc.id());
  }

  // ------------------------------------------------------------------ last used (5.6, V17)

  @Test
  void lastUsedIsPerUserAndToleratesADatabaseWithoutTheTable() {
    ViewService vs = new ViewService(t.db);
    ViewService.View v = view(t.editor, "Used view", "loc:RACK", false, false, true);
    assertThat(vs.lastUsed(t.editor)).doesNotContainKey(v.id());
    java.time.Instant before = java.time.Instant.now().minusSeconds(5);
    vs.markUsed(t.editor, v.id());
    assertThat(vs.lastUsed(t.editor).get(v.id())).isAfter(before);
    assertThat(vs.lastUsed(t.viewer)).doesNotContainKey(v.id()); // per user
    vs.markUsed(t.viewer, v.id()); // a shared view, opened by another user
    vs.markUsed(t.editor, v.id()); // again: one row, a newer time
    assertThat(vs.lastUsed(t.viewer)).containsKey(v.id());
    int rows =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery("SELECT COUNT(*) FROM user_view_usage WHERE view_id = :v")
                        .bind("v", v.id())
                        .mapTo(Integer.class)
                        .one());
    assertThat(rows).isEqualTo(2);
    vs.delete(t.editor, v.id()); // soft delete: no longer recorded
    vs.markUsed(t.editor, java.util.UUID.randomUUID()); // unknown id: ignored

    // a V16 database (1.x schema, no user_view_usage): nothing recorded, no dates, no error
    TestDb old = TestDb.fresh("viewsv16");
    try {
      TestDb.root("DROP TABLE `" + old.name + "`.user_view_usage");
      ViewService ovs = new ViewService(old.db);
      ViewService.View ov =
          ovs.save(
              old.editor,
              new ViewService.Input(
                  null,
                  0,
                  "items",
                  "Old db view",
                  FilterSpec.empty("items"),
                  null,
                  null,
                  null,
                  false,
                  false,
                  false,
                  null,
                  false));
      ovs.markUsed(old.editor, ov.id());
      assertThat(ovs.lastUsed(old.editor)).isEmpty();
    } finally {
      old.close();
    }
  }

  // ------------------------------------------------------------------ dashboard cards (7.2)

  static ViewService.View view(
      dev.homelabinv.core.service.Actor who,
      String name,
      String filter,
      boolean warn,
      boolean notify,
      boolean shared) {
    return new ViewService(t.db)
        .save(
            who,
            new ViewService.Input(
                null,
                0,
                "items",
                name,
                search.parse(filter),
                null,
                null,
                null,
                shared,
                warn,
                notify,
                null,
                false));
  }

  @Test
  void dashboardCardsArePerUserWithCountsAndWarnings() {
    ViewService vs = new ViewService(t.db);
    ViewService.View rackView = view(t.editor, "Card: rack", "loc:RACK", true, false, false);
    ViewService.View none =
        view(t.editor, "Card: nothing", "name:no-such-thing", true, false, true);
    vs.addDashboardCard(t.editor, rackView.id());
    vs.addDashboardCard(t.editor, none.id());
    vs.addDashboardCard(t.editor, rackView.id()); // twice: still one card
    assertThat(vs.dashboardCards(t.editor)).containsExactly(rackView.id(), none.id());
    assertThat(vs.dashboardCards(t.viewer)).isEmpty();
    var cards = new dev.homelabinv.core.service.DashboardService(t.db).viewCards(t.editor);
    assertThat(cards).extracting(c -> c.title()).containsExactly("Card: rack", "Card: nothing");
    assertThat(cards.get(0).count()).isEqualTo(search.count(search.parse("loc:RACK")));
    assertThat(cards.get(0).warns()).isTrue();
    assertThat(cards.get(1).count()).isZero();
    assertThat(cards.get(1).warns()).isFalse();
    // someone else's private view can't be added; a deleted one shows as gone
    assertThatThrownBy(() -> vs.addDashboardCard(t.viewer, rackView.id()))
        .isInstanceOf(NotFoundException.class);
    vs.addDashboardCard(t.viewer, none.id()); // shared: fine
    vs.delete(t.editor, none.id());
    var viewerCards = new dev.homelabinv.core.service.DashboardService(t.db).viewCards(t.viewer);
    assertThat(viewerCards).hasSize(1);
    assertThat(viewerCards.get(0).view()).isNull();
    assertThat(viewerCards.get(0).title()).isEqualTo("View no longer available");
    vs.removeDashboardCard(t.viewer, none.id());
    assertThat(vs.dashboardCards(t.viewer)).isEmpty();
  }

  // ------------------------------------------------------------------ notifications (7.2)

  static int viewNotices(UUID viewId) {
    return t.db
        .jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT COUNT(*) FROM notifications WHERE kind = 'view_not_empty'"
                            + " AND entity_id = :v")
                    .bind("v", viewId)
                    .mapTo(Integer.class)
                    .one());
  }

  @Test
  void notifyMeViewsNotifyWhenTheCountGoesFromZeroToMore() {
    ViewService.View v =
        view(t.editor, "Notify: widgets", "name:\"notify widget\"", false, true, false);
    // a broken Notify-me view (text a later build can't parse) doesn't stop the others
    t.db.useTransaction(
        h ->
            h.createUpdate(
                    "INSERT INTO saved_views (id, user_id, screen, name, query, notify)"
                        + " VALUES (:id, :u, 'items', 'Broken notify', 'colour:red', TRUE)")
                .bind("id", UUID.randomUUID())
                .bind("u", t.editor.userId())
                .execute());
    dev.homelabinv.core.notify.Alerts alerts = new dev.homelabinv.core.notify.Alerts(t.db);
    alerts.runChecks(); // first sight: records 0
    assertThat(viewNotices(v.id())).isZero();
    Item w = item("Notify widget one", store, Map.of());
    alerts.runChecks();
    assertThat(viewNotices(v.id())).isEqualTo(1);
    var ns = new dev.homelabinv.core.notify.NotificationService(t.db);
    assertThat(ns.recent(t.editor, 50))
        .anySatisfy(
            n -> {
              assertThat(n.kind()).isEqualTo("view_not_empty");
              assertThat(n.title()).isEqualTo("View \"Notify: widgets\" now has 1 item");
              assertThat(n.entityType()).isEqualTo("saved_view");
              assertThat(n.entityId()).isEqualTo(v.id());
            });
    // only the owner sees it
    assertThat(ns.recent(t.viewer, 50)).noneMatch(n -> "view_not_empty".equals(n.kind()));
    // still not empty: no repeat
    item("Notify widget two", store, Map.of());
    alerts.runChecks();
    assertThat(viewNotices(v.id())).isEqualTo(1);
    // empty again, then not empty again: a second notice
    t.db.useTransaction(
        h ->
            h.createUpdate(
                    "UPDATE items SET deleted_at = UTC_TIMESTAMP(6) WHERE name LIKE 'Notify widget%'")
                .execute());
    alerts.runChecks();
    item("Notify widget three", store, Map.of());
    alerts.runChecks();
    assertThat(viewNotices(v.id())).isEqualTo(2);
    assertThat(w).isNotNull();
  }
}
