package dev.homelabinv.desktop.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.AppContext;
import java.awt.GraphicsEnvironment;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** LABEL-REASSIGN.md 6.3: a waiting scan made before a reassignment asks before replaying. */
class WaitingScanReplayTest {
  static TestDb t;
  static Location home;

  @BeforeAll
  static void start() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    t = TestDb.fresh("waitscan");
    home =
        new LocationService(t.db)
            .create(
                t.editor,
                new LocationInput(
                    "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    Beeper.enabled = false;
  }

  @AfterAll
  static void stop() {
    if (t != null) {
      t.close();
    }
  }

  static AppContext ctx(Actor a) {
    return new AppContext(
        t.cfg,
        t.db,
        null,
        null,
        new AppUser(a.userId(), 0, a.username(), a.username(), a.role(), true, null, 0),
        new SchemaState(1, 1));
  }

  static Item item(String name) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Tool");
    f.put("location_id", home.id());
    return new ItemService(t.db).create(t.editor, f, Map.of(), List.of());
  }

  static void eventually(String what, BooleanSupplier ok) throws InterruptedException {
    long end = System.currentTimeMillis() + 20_000;
    while (!ok.getAsBoolean() && System.currentTimeMillis() < end) {
      Thread.sleep(100);
    }
    assertThat(ok.getAsBoolean()).as(what).isTrue();
  }

  @Test
  void replayAsksAndAppliesToTheOwnerAtScanTime() throws Exception {
    Item a = item("Waiting A");
    Item b = item("Waiting B");
    Item other = item("Untouched C");
    Instant scanned = Instant.now();
    Thread.sleep(20);
    new TagService(t.db).reassign(t.editor, ReassignRequest.move(a.assetTag(), b.id()));
    String aNow = new ItemService(t.db).get(a.id()).assetTag();

    ScanController sc = new ScanController(null, ctx(t.editor));
    List<String> asked = new CopyOnWriteArrayList<>();
    List<String> seen = new CopyOnWriteArrayList<>();
    sc.driftChooser(
        d -> {
          asked.add(d.question());
          return ScanController.DriftChoice.THEN;
        });
    sc.onChange(c -> seen.add(c.lastMessage()));
    // two waiting scans: the moved code (asks) and another one (replays as it is)
    sc.enqueue(a.assetTag(), scanned);
    sc.enqueue(other.assetTag(), scanned);
    SwingUtilities.invokeLater(sc::replayNow);
    eventually("both replayed", () -> sc.waiting() == 0 && seen.size() >= 2);
    assertThat(asked)
        .containsExactly(
            a.assetTag()
                + " was reassigned after this scan. Apply it to Waiting A (owner at scan time),"
                + " to Waiting B (owner now), or skip it?");
    // applied to Waiting A through its code now, not to the new owner
    eventually("A applied", () -> seen.stream().anyMatch(m -> m.equals(aNow + " Waiting A")));
    eventually("C applied", () -> seen.stream().anyMatch(m -> m.contains("Untouched C")));
    assertThat(seen).noneMatch(m -> m.contains("Waiting B"));

    // skip: nothing is applied
    asked.clear();
    seen.clear();
    sc.driftChooser(d -> ScanController.DriftChoice.SKIP);
    sc.enqueue(a.assetTag(), scanned);
    SwingUtilities.invokeLater(sc::replayNow);
    eventually("skipped", () -> seen.stream().anyMatch(m -> m.startsWith("Skipped waiting scan")));
  }

  @Test
  void pendingFileKeepsTheScanTimeAndReadsTheOldFormat() throws Exception {
    List<ScanController.Waiting> old = ScanController.readPending("[\"HL-000001\",\"HL-000002\"]");
    assertThat(old)
        .extracting(ScanController.Waiting::code)
        .containsExactly("HL-000001", "HL-000002");
    assertThat(old).allMatch(w -> w.at() == null);
    List<ScanController.Waiting> now =
        ScanController.readPending("[{\"code\":\"HL-000003\",\"at\":\"2026-12-09T10:00:00Z\"}]");
    assertThat(now.get(0).at()).isEqualTo(Instant.parse("2026-12-09T10:00:00Z"));
  }
}
