package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.notify.WebhookService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.core.util.Csv;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Phase 9: CSV round trip, SMART import, webhooks, reports, dashboard (SPEC 10, 13). */
class ExtrasIT {
  static TestDb t;
  static ItemService items;
  static Location room;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("extras");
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
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item item(String cat, String name, Map<String, Object> extra, Map<String, ?> custom) {
    Map<String, Object> f = new LinkedHashMap<>();
    f.put("category_id", cat);
    f.put("name", name);
    f.put("location_id", room.id());
    f.putAll(extra);
    return items.create(t.editor, f, custom, List.of());
  }

  static int col(List<String> header, String name) {
    return header.indexOf(name);
  }

  @Test
  void exportEditImportChangesOnlyTheEditedCells() {
    Item a =
        item(
            "Server",
            "CSV server A",
            Map.of("hostname", "pve01", "serial_number", "SN-A"),
            Map.of());
    Item b =
        item(
            "Hard drive (HDD)",
            "CSV disk B",
            Map.of("serial_number", "SN-B", "model", "WD80EFZZ"),
            Map.of("capacity_bytes", 8_000_000_000_000L, "rpm", 5400));
    Item c = item("Server", "CSV server C", Map.of("primary_ip", "192.168.1.31"), Map.of());
    CsvService cs = new CsvService(t.db);
    String csv = cs.export(t.viewer, "CSV");
    List<List<String>> rows = Csv.parse(csv, Csv.detect(csv));
    List<String> header = rows.get(0);
    assertThat(rows).hasSize(4);
    // edit two cells of B and one of A; add one new row
    List<List<String>> edited = new ArrayList<>();
    edited.add(header);
    for (List<String> r : rows.subList(1, rows.size())) {
      List<String> x = new ArrayList<>(r);
      if (x.get(0).equals(b.assetTag())) {
        x.set(col(header, "custom.rpm"), "7200");
        x.set(col(header, "description"), "Bay 3");
      } else if (x.get(0).equals(a.assetTag())) {
        x.set(col(header, "hostname"), "pve02");
      }
      edited.add(x);
    }
    List<String> fresh = new ArrayList<>();
    for (String h : header) {
      fresh.add(
          switch (h) {
            case "name" -> "CSV new UPS";
            case "category" -> "UPS";
            case "location_code" -> room.code();
            case "tags" -> "csv-new;ups";
            default -> "";
          });
    }
    edited.add(fresh);
    StringBuilder sb = new StringBuilder();
    edited.forEach(r -> sb.append(Csv.line(r)));
    String text = sb.toString();

    int before = t.count("SELECT COUNT(*) FROM items");
    CsvService.Report dry = cs.importCsv(t.admin, text, null, true, true);
    assertThat(dry.errors()).isEmpty();
    assertThat(dry.created()).isEqualTo(1);
    assertThat(dry.updated()).isEqualTo(2);
    assertThat(dry.unchanged()).isEqualTo(1);
    assertThat(t.count("SELECT COUNT(*) FROM items")).isEqualTo(before);
    assertThat(items.get(a.id()).hostname()).isEqualTo("pve01");

    CsvService.Report real = cs.importCsv(t.admin, text, null, true, false);
    assertThat(real.ok()).isTrue();
    assertThat(t.count("SELECT COUNT(*) FROM items")).isEqualTo(before + 1);
    Item a2 = items.get(a.id());
    Item b2 = items.get(b.id());
    Item c2 = items.get(c.id());
    assertThat(a2.hostname()).isEqualTo("pve02");
    assertThat(a2.serialNumber()).isEqualTo("SN-A");
    assertThat(b2.description()).isEqualTo("Bay 3");
    assertThat(((Number) b2.custom().get("rpm")).intValue()).isEqualTo(7200);
    assertThat(((Number) b2.custom().get("capacity_bytes")).longValue())
        .isEqualTo(8_000_000_000_000L);
    assertThat(b2.model()).isEqualTo("WD80EFZZ");
    assertThat(c2.version()).isEqualTo(c.version());
    assertThat(c2.primaryIp()).isEqualTo("192.168.1.31");
    // the update history of B names exactly the two edited cells
    String changes =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery(
                            "SELECT CAST(changes AS CHAR) FROM history_events WHERE entity_id = :i"
                                + " AND action = 'update' ORDER BY id DESC LIMIT 1")
                        .bind("i", b.id())
                        .mapTo(String.class)
                        .one());
    assertThat(changes).contains("description").contains("rpm").doesNotContain("capacity_bytes");
    // a second export equals the edited file for the existing rows
    String again = cs.export(t.viewer, "CSV");
    List<List<String>> rows2 = Csv.parse(again, Csv.detect(again));
    assertThat(rows2.subList(1, 4)).containsExactlyElementsOf(edited.subList(1, 4));
  }

  @Test
  void anErrorRollsBackTheWholeImport() {
    int before = t.count("SELECT COUNT(*) FROM items");
    String text =
        "name;category;location_code\n"
            + "Good row;Server;"
            + room.code()
            + "\n"
            + "Bad row;No such category;"
            + room.code()
            + "\n"
            + "Bad place;Server;NOWHERE\n";
    CsvService.Report r = new CsvService(t.db).importCsv(t.admin, text, null, false, false);
    assertThat(r.ok()).isFalse();
    assertThat(r.errors()).extracting(CsvService.RowError::line).containsExactly(3, 4);
    assertThat(r.errors().get(0).column()).isEqualTo("category");
    assertThat(t.count("SELECT COUNT(*) FROM items")).isEqualTo(before);
  }

  @Test
  void smartImportUpdatesDisksAndFlagsFailures() {
    Item ok = item("Hard drive (HDD)", "Smart OK", Map.of("serial_number", "SMART-OK-1"), Map.of());
    Item bad =
        item("Hard drive (HDD)", "Smart bad", Map.of("serial_number", "SMART-BAD-1"), Map.of());
    String warn =
        "{\"serial_number\":\"SMART-OK-1\",\"model_name\":\"WDC WD80EFZZ\",\"smart_status\":{\"passed\":true},"
            + "\"power_on_time\":{\"hours\":12345},\"ata_smart_attributes\":{\"table\":["
            + "{\"id\":5,\"raw\":{\"value\":8}},{\"id\":9,\"raw\":{\"value\":12345}}]}}";
    String failed =
        "{\"serial_number\":\"SMART-BAD-1\",\"smart_status\":{\"passed\":false},\"power_on_time\":{\"hours\":40000}}";
    String nvme =
        "{\"serial_number\":\"NVME-X\",\"model_name\":\"Samsung 980\",\"smart_status\":{\"passed\":true},"
            + "\"nvme_smart_health_information_log\":{\"percentage_used\":7,\"power_on_hours\":900,\"media_errors\":0}}";
    assertThat(SmartImport.parse(nvme).wearPercent()).isEqualTo(7);
    assertThat(SmartImport.parse(nvme).status()).isEqualTo("OK");
    assertThat(SmartImport.parse(nvme).powerOnHours()).isEqualTo(900L);
    var res =
        new SmartImport(t.db)
            .importFiles(
                t.editor,
                new LinkedHashMap<>(
                    Map.of("a.json", warn, "b.json", failed, "c.json", nvme, "d.json", "nope")));
    Map<String, SmartImport.Result> by = new LinkedHashMap<>();
    res.forEach(r -> by.put(r.file(), r));
    assertThat(by.get("a.json").status()).isEqualTo("Warning");
    assertThat(by.get("c.json").item()).isNull();
    assertThat(by.get("c.json").message()).contains("--serial NVME-X");
    assertThat(by.get("d.json").message()).contains("Not smartctl JSON");
    Item ok2 = items.get(ok.id());
    assertThat(ok2.custom()).containsEntry("smart_status", "Warning");
    assertThat(((Number) ok2.custom().get("power_on_hours")).longValue()).isEqualTo(12345L);
    Item bad2 = items.get(bad.id());
    assertThat(bad2.condition()).isEqualTo(Condition.FAULTY);
    assertThat(bad2.custom()).containsEntry("smart_status", "Failed");
    assertThat(new NoteService(t.db).forItem(bad.id()))
        .anySatisfy(n -> assertThat(n.kind()).isEqualTo("issue"));
    assertThat(
            t.count(
                "SELECT COUNT(*) FROM history_events WHERE JSON_EXTRACT(changes, '$.smart_import') IS NOT NULL"))
        .isEqualTo(2);
  }

  @Test
  void webhooksAreSignedAndRetried() throws Exception {
    List<String> bodies = new CopyOnWriteArrayList<>();
    List<String> sigs = new CopyOnWriteArrayList<>();
    AtomicInteger status = new AtomicInteger(200);
    HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.createContext(
        "/",
        ex -> {
          bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          sigs.add(ex.getRequestHeaders().getFirst("X-HomelabInv-Signature"));
          ex.sendResponseHeaders(status.get(), -1);
          ex.close();
        });
    http.start();
    try {
      WebhookService ws = new WebhookService(t.db);
      String url = "http://127.0.0.1:" + http.getAddress().getPort() + "/hook";
      ws.save(t.admin, null, url, "s3cret-key", List.of("item.created"), true);
      ws.dispatch(); // catches up on older history
      bodies.clear();
      sigs.clear();
      Item i = item("Server", "Hooked server", Map.of(), Map.of());
      assertThat(ws.dispatch()).isEqualTo(1);
      assertThat(bodies).hasSize(1);
      assertThat(bodies.get(0)).contains("\"event\":\"item.created\"").contains(i.assetTag());
      assertThat(sigs.get(0))
          .isEqualTo(
              WebhookService.sign("s3cret-key", bodies.get(0).getBytes(StandardCharsets.UTF_8)));
      assertThat(ws.dispatch()).isZero();
      assertThat(bodies).hasSize(1);
      // a failing receiver: one try, then back-off (no second POST before 10 s)
      status.set(500);
      item("Server", "Hooked server 2", Map.of(), Map.of());
      assertThat(ws.dispatch()).isZero();
      assertThat(ws.dispatch()).isZero();
      assertThat(bodies).hasSize(2);
      assertThat(ws.list().get(0).lastStatus()).isEqualTo(500);
    } finally {
      http.stop(0);
    }
  }

  @Test
  void reportsAndDashboard() throws Exception {
    item(
        "Server",
        "Report server",
        Map.of(
            "power_draw_w",
            120,
            "hostname",
            "rpt01",
            "status",
            dev.homelabinv.core.domain.Status.DEPLOYED),
        Map.of());
    ReportService rs = new ReportService(t.db);
    for (String n : ReportService.NAMES) {
      ReportService.Table tab = rs.report(n);
      assertThat(tab.headers()).isNotEmpty();
      assertThat(tab.csv())
          .startsWith(String.join(",", tab.headers().stream().map(Csv::field).toList()));
      byte[] pdf = rs.pdf(tab);
      assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }
    assertThat(rs.power().rows()).anySatisfy(r -> assertThat(r).contains("HOME", "120"));
    assertThat(rs.disks().rows()).isNotEmpty();
    var d = new DashboardService(t.db).load();
    assertThat(d.owned()).isPositive();
    assertThat(d.deployedWatts()).isGreaterThanOrEqualTo(120);
    assertThat(d.value()).isNotNull().isGreaterThanOrEqualTo(BigDecimal.ZERO);
  }
}
