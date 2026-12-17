package dev.homelabinv.core.search;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.HistoryEvent;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.repo.HistoryDao;
import dev.homelabinv.core.service.CsvService;
import dev.homelabinv.core.service.DashboardService;
import dev.homelabinv.core.service.HistoryText;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.BatchRequest;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.ReportService;
import dev.homelabinv.core.testing.TestDb;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * PENDING-LABELS.md 4.3 / 7.1 / 10.2 invariant 3: pending labels stay out of the item world, have
 * their own search group and Activity type, and CSV import fills a pending code.
 */
class PendingLabelsKeptOutIT {
  static TestDb t;
  static LabelPoolService pool;
  static ItemService items;
  static Location home;
  static Location rack;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("keptout");
    pool = new LabelPoolService(t.db);
    items = new ItemService(t.db);
    LocationService ls = new LocationService(t.db);
    home =
        ls.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    Location room =
        ls.create(
            t.editor,
            new LocationInput(
                "Lab", "LAB", LocationType.ROOM, home.id(), null, null, null, false, null));
    rack =
        ls.create(
            t.editor,
            new LocationInput(
                "Rack A", "RACKA", LocationType.RACK, room.id(), 42, null, null, false, null));
    items.create(
        t.editor,
        Map.of("name", "Real switch", "category", "Tool", "location_id", home.id()),
        Map.of(),
        List.of());
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static List<String> labels(int n) {
    return pool.reserve(t.editor, new BatchRequest(n, null, 1, null, null, null, null, true))
        .codes();
  }

  @Test
  void neverInTheItemWorld() {
    SearchService search = new SearchService(t.db);
    DashboardService dash = new DashboardService(t.db);
    ReportService reports = new ReportService(t.db);
    CsvService csv = new CsvService(t.db);
    int listed = search.count("");
    var d0 = dash.load();
    String value0 = reports.value().csv();
    String power0 = reports.power().csv();
    String export0 = csv.export(t.admin, "");
    List<String> c = labels(3);
    // drafts that look like items: a rack place with a U, a name, a serial
    pool.saveDraft(
        t.editor,
        c.get(0),
        LabelDraft.empty()
            .with(LabelDraft.NAME, "Ghost server")
            .with(LabelDraft.LOCATION, rack.id())
            .with(LabelDraft.RACK_U, 12)
            .with(LabelDraft.RACK_FACE, "front")
            .with(LabelDraft.SERIAL, "GHOST-1"),
        null);
    assertThat(search.count("")).isEqualTo(listed);
    assertThat(search.count("Ghost")).isZero();
    var d1 = dash.load();
    assertThat(d1.owned()).isEqualTo(d0.owned());
    assertThat(d1.value()).isEqualTo(d0.value());
    assertThat(d1.deployedWatts()).isEqualTo(d0.deployedWatts());
    assertThat(d1.byStatus()).isEqualTo(d0.byStatus());
    assertThat(reports.value().csv()).isEqualTo(value0);
    assertThat(reports.power().csv()).isEqualTo(power0);
    assertThat(csv.export(t.admin, "")).isEqualTo(export0).doesNotContain(c.get(0));
    // the rack: not drawn, the U stays free
    assertThat(items.rackOccupants(rack.id())).isEmpty();
    assertThat(items.rackFree(rack.id(), null, new ItemService.RackPos(12, 1, RackFace.FRONT)))
        .isTrue();
    // item search: no item hit; the label in its own group
    GlobalSearch.Results r = new GlobalSearch(t.db).search(c.get(0));
    assertThat(r.items()).isEmpty();
    assertThat(r.labels()).extracting(GlobalSearch.LabelHit::code).containsExactly(c.get(0));
    assertThat(r.labels().get(0).draftLocationCode()).isEqualTo(rack.code());
    // by number, and by draft text (values, not JSON keys)
    String num = c.get(1).substring(c.get(1).indexOf('-') + 1).replaceFirst("^0+", "");
    assertThat(new GlobalSearch(t.db).search(num).labels())
        .extracting(GlobalSearch.LabelHit::code)
        .containsExactly(c.get(1));
    assertThat(new GlobalSearch(t.db).search("Ghost").labels())
        .extracting(GlobalSearch.LabelHit::code)
        .containsExactly(c.get(0));
    assertThat(new GlobalSearch(t.db).search("serial").labels()).isEmpty();
    // filled: an item now, no longer a pending label
    pool.fill(
        t.editor,
        c.get(2),
        Map.of("name", "Filled one", "category", "Tool", "location_id", home.id()),
        Map.of(),
        List.of(),
        false);
    r = new GlobalSearch(t.db).search(c.get(2));
    assertThat(r.labels()).isEmpty();
    assertThat(r.items()).extracting(i -> i.assetTag()).containsExactly(c.get(2));
  }

  @Test
  void csvImportFillsAPendingCodeAndRejectsOthers() {
    List<String> c = labels(3);
    pool.markNotPrinted(t.editor, List.of(c.get(1)));
    pool.voidLabels(t.editor, List.of(c.get(2)), LabelPoolService.VoidReason.DAMAGED, null);
    CsvService csv = new CsvService(t.db);
    CsvService.Report ok =
        csv.importCsv(
            t.admin,
            "asset_tag;name;category;location_code\n" + c.get(0) + ";Imported;Tool;HOME\n",
            null,
            false,
            false);
    assertThat(ok.errors()).isEmpty();
    assertThat(ok.created()).isEqualTo(1);
    assertThat(pool.find(c.get(0)).orElseThrow().state()).isEqualTo(LabelPoolService.State.FILLED);
    assertThat(pool.find(c.get(0)).orElseThrow().filledItemName()).isEqualTo("Imported");
    assertThat(pool.events(c.get(0))).extracting(LabelPoolService.Event::reason).contains("import");
    for (String code : List.of(c.get(1), c.get(2))) {
      CsvService.Report bad =
          csv.importCsv(
              t.admin,
              "asset_tag;name;category;location_code\n" + code + ";Nope;Tool;HOME\n",
              null,
              false,
              false);
      assertThat(bad.ok()).as(code).isFalse();
      assertThat(bad.errors().get(0).message()).contains(code);
      assertThat(pool.find(code).orElseThrow().state()).isNotEqualTo(LabelPoolService.State.FILLED);
    }
  }

  static List<HistoryEvent> activity(String action, String type) {
    java.util.UUID noUser = null;
    java.time.Instant none = null;
    return t.db
        .jdbi()
        .withExtension(HistoryDao.class, d -> d.search(noUser, action, type, none, none, 500));
  }

  @Test
  void activityShowsLabelTransitions() {
    String code = labels(1).get(0);
    pool.voidLabels(t.editor, List.of(code), LabelPoolService.VoidReason.LOST, null);
    List<HistoryEvent> ev = activity(null, "label");
    assertThat(ev)
        .extracting(HistoryText::sentence)
        .contains("editor threw " + code + " away", "editor reserved " + code + " in a batch");
    assertThat(ev).allMatch(e -> "label".equals(e.entityType()));
    // the action filter works on them too; item rows are untouched by the union
    assertThat(activity("void", null)).isNotEmpty();
    assertThat(activity(null, "item")).allMatch(e -> "item".equals(e.entityType()));
  }
}
