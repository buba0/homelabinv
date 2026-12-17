package dev.homelabinv.core.print;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.LabelJob;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.error.PrinterException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.TagPoolService;
import dev.homelabinv.core.testing.TestDb;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Phase 5: direct TCP printing, the job queue and agent, scheduler lock, tag pool (SPEC 6.6/6.7).
 */
class PrintIT {
  static TestDb t;
  static ItemService items;
  static PrintService ps;
  static Location shelf;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("print");
    items = new ItemService(t.db);
    ps = new PrintService(t.db);
    LocationService locs = new LocationService(t.db);
    Location home =
        locs.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    shelf =
        locs.create(
            t.editor,
            new LocationInput(
                "Lab", "LAB", LocationType.ROOM, home.id(), null, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    PrinterIo.hidOpener = DymoUsb::open;
    t.close();
  }

  static Item newItem(String name) {
    return items.create(
        t.editor,
        Map.of(
            "category_id",
            "Server",
            "name",
            name,
            "location_id",
            shelf.id(),
            "serial_number",
            "SN-" + name),
        Map.of(),
        List.of());
  }

  /** A fake Zebra on port 9100: records every connection's bytes. */
  static final class Sink implements AutoCloseable {
    final ServerSocket server;
    final List<String> received = new CopyOnWriteArrayList<>();
    final CountDownLatch got = new CountDownLatch(1);

    Sink() throws IOException {
      server = new ServerSocket(0);
      Thread th =
          new Thread(
              () -> {
                while (!server.isClosed()) {
                  try (Socket s = server.accept();
                      InputStream in = s.getInputStream()) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    in.transferTo(b);
                    received.add(b.toString(StandardCharsets.UTF_8));
                    got.countDown();
                  } catch (IOException e) {
                    return;
                  }
                }
              });
      th.setDaemon(true);
      th.start();
    }

    @Override
    public void close() throws IOException {
      server.close();
    }
  }

  @Test
  void zebraOverTcpRecordsHistory() throws Exception {
    Item it = newItem("Dell R730");
    try (Sink sink = new Sink()) {
      t.sql(
          "UPDATE printers SET connection = 'tcp://127.0.0.1:"
              + sink.server.getLocalPort()
              + "' WHERE name = 'Zebra 40x25'");
      Printer z = ps.printer("Zebra 40x25");
      PrintService.Outcome o = ps.print(t.editor, z, null, ps.itemTargets(List.of(it)), 2);
      assertThat(o.mode()).isEqualTo("sent");
      sink.got.await(5, java.util.concurrent.TimeUnit.SECONDS);
      assertThat(sink.received).hasSize(1);
      String zpl = sink.received.get(0);
      assertThat(zpl).startsWith("^XA").contains("^FDMA," + it.assetTag()).contains("^PQ2");
    }
    assertThat(
            t.count(
                "SELECT COUNT(*) FROM history_events WHERE action = 'print' AND entity_id = UNHEX('"
                    + it.id().toString().replace("-", "")
                    + "')"))
        .isEqualTo(1);
    // refused → printer error (exit 6), quickly
    t.sql("UPDATE printers SET connection = 'tcp://127.0.0.1:1' WHERE name = 'Zebra 40x25'");
    Printer bad = ps.printer("Zebra 40x25");
    assertThatThrownBy(() -> ps.print(t.editor, bad, null, ps.itemTargets(List.of(it)), 1))
        .isInstanceOf(PrinterException.class)
        .hasMessageContaining("127.0.0.1:1");
    // the viewer may print (SPEC 9.1: PRINT_LABELS is viewer and up), and preview renders
    assertThat(ps.render(bad, null, ps.itemTargets(List.of(it)), 1).zpl()).contains(it.assetTag());
  }

  /** A fake DYMO that records writes and answers status requests. */
  static final class FakeHid implements HidTransport {
    static final AtomicInteger labels = new AtomicInteger();
    static volatile byte status = 0;
    int writes;

    @Override
    public void write(byte[] data) {
      writes++;
    }

    @Override
    public byte[] read(int timeoutMs) {
      return new byte[] {status};
    }

    @Override
    public void close() {
      labels.incrementAndGet();
    }
  }

  @Test
  void testPrintFollowsTheRoutingRule() {
    // FIXES B-01: a printer on another machine's agent gets a queued job; on this machine, direct
    PrinterIo.hidOpener = c -> new FakeHid();
    t.sql("UPDATE printers SET agent_name = 'pi-dymo' WHERE name = 'DYMO LM280'");
    Printer dymo = ps.printer("DYMO LM280");
    try {
      PrintService.localAgentName("studio");
      PrintService.Outcome queued = ps.test(t.viewer, dymo);
      assertThat(queued.mode()).isEqualTo("queued");
      assertThat(ps.job(queued.jobId()).status()).isEqualTo("queued");
      PrintService.localAgentName("pi-dymo");
      assertThat(ps.test(t.viewer, dymo).mode()).isEqualTo("sent");
      ps.cancel(t.viewer, queued.jobId());
    } finally {
      PrintService.localAgentName(null);
      t.sql("UPDATE printers SET agent_name = NULL WHERE name = 'DYMO LM280'");
    }
  }

  @Test
  void agentRaceStaleRequeueAndNoTape() throws Exception {
    PrinterIo.hidOpener = c -> new FakeHid();
    t.sql("UPDATE printers SET agent_name = 'pi-dymo' WHERE name = 'DYMO LM280'");
    Printer dymo = ps.printer("DYMO LM280");
    List<UUID> queued = new ArrayList<>();
    for (int i = 0; i < 12; i++) {
      Item it = newItem("Box " + i);
      PrintService.Outcome o = ps.print(t.viewer, dymo, null, ps.itemTargets(List.of(it)), 1);
      assertThat(o.mode()).isEqualTo("queued");
      assertThat(o.warning()).contains("offline");
      queued.add(o.jobId());
    }
    // two agents with the same name race for the same queue: each job is claimed once
    PrintAgent a = new PrintAgent(t.db, "pi-dymo", false);
    PrintAgent b = new PrintAgent(t.db, "pi-dymo", false);
    a.register();
    List<UUID> claimed = Collections.synchronizedList(new ArrayList<>());
    CountDownLatch go = new CountDownLatch(1);
    List<Thread> ths = new ArrayList<>();
    for (PrintAgent ag : List.of(a, b, a, b)) {
      Thread th =
          Thread.ofVirtual()
              .start(
                  () -> {
                    try {
                      go.await();
                    } catch (InterruptedException e) {
                      return;
                    }
                    List<UUID> got;
                    do {
                      got = ag.claim();
                      claimed.addAll(got);
                      got.forEach(ag::printJob);
                    } while (!got.isEmpty());
                  });
      ths.add(th);
    }
    go.countDown();
    for (Thread th : ths) {
      th.join(30_000);
    }
    assertThat(claimed).hasSize(12);
    assertThat(new HashSet<>(claimed)).containsExactlyInAnyOrderElementsOf(queued);
    assertThat(ps.jobs("printed", 100)).hasSize(12);
    assertThat(ps.agents()).extracting(x -> x.name()).contains("pi-dymo");

    // stale claim → back to queued
    Item it = newItem("Stale");
    UUID job = ps.print(t.editor, dymo, null, ps.itemTargets(List.of(it)), 1).jobId();
    t.sql(
        "UPDATE label_jobs SET status = 'claimed', claimed_by = 'dead', finished_at = UTC_TIMESTAMP(6) - INTERVAL 6 MINUTE"
            + " WHERE id = UNHEX('"
            + job.toString().replace("-", "")
            + "')");
    assertThat(a.requeueStale()).isEqualTo(1);
    assertThat(ps.job(job).status()).isEqualTo("queued");

    // no tape → failed with a readable error, then retry puts it back in the queue
    FakeHid.status = 0x04;
    assertThat(a.pollOnce()).isZero();
    LabelJob failed = ps.job(job);
    assertThat(failed.status()).isEqualTo("failed");
    assertThat(failed.error()).contains("No tape");
    ps.retry(t.editor, job);
    FakeHid.status = 0;
    assertThat(a.pollOnce()).isEqualTo(1);
    assertThat(ps.job(job).status()).isEqualTo("printed");
    t.sql("UPDATE printers SET agent_name = NULL WHERE name = 'DYMO LM280'");
  }

  @Test
  void oneSchedulerHolder() {
    // each agent is its own machine with its own pool
    Database da = Database.open(t.cfg, PoolPurpose.AGENT);
    Database dbb = Database.open(t.cfg, PoolPurpose.AGENT);
    PrintAgent a = new PrintAgent(da, "agent-a", true);
    PrintAgent b = new PrintAgent(dbb, "agent-b", true);
    PrintAgent c = new PrintAgent(t.db, "agent-c", false);
    try {
      boolean ha = a.tryHoldScheduler();
      boolean hb = b.tryHoldScheduler();
      assertThat(c.tryHoldScheduler()).isFalse();
      assertThat(List.of(ha, hb)).containsExactlyInAnyOrder(true, false);
      PrintAgent holder = ha ? a : b;
      PrintAgent other = ha ? b : a;
      assertThat(holder.tryHoldScheduler()).isTrue();
      assertThat(other.runDueJobs()).isEmpty();
      assertThat(holder.runDueJobs()).contains("purge_label_jobs");
      assertThat(holder.runDueJobs()).isEmpty(); // not due again yet
      holder.close();
      assertThat(other.tryHoldScheduler()).isTrue();
    } finally {
      a.close();
      b.close();
      da.close();
      dbb.close();
    }
  }

  @Test
  void tagPoolGenerateClaimVoid() throws Exception {
    TagPoolService pool = new TagPoolService(t.db);
    assertThat(
            ps.render(
                    ps.printer("Zebra 40x25"),
                    null,
                    List.of(PrintService.blankTarget("HL-000999")),
                    1)
                .first()
                .name())
        .isEqualTo("Zebra – blank tag");
    Printer pdf = ps.printer("PDF sheet");
    TagPoolService.Generated g = pool.generate(t.editor, 5, null, pdf, null);
    assertThat(g.tags()).hasSize(5);
    assertThat(g.print().mode()).isEqualTo("pdf");
    assertThat(new String(Files.readAllBytes(g.print().pdf()), 0, 5, StandardCharsets.US_ASCII))
        .isEqualTo("%PDF-");
    Set<String> unique = new HashSet<>(g.tags());
    assertThat(unique).hasSize(5);
    assertThat(pool.claimable(g.tags().get(0))).isTrue();
    // the sequence skips pool numbers: a new item gets a fresh number
    Item fresh = newItem("Fresh");
    assertThat(g.tags()).doesNotContain(fresh.assetTag());
    // claim: create an item with the pool tag
    Item claimed =
        items.create(
            t.editor,
            Map.of(
                "category_id",
                "Tool",
                "name",
                "Drill",
                "location_id",
                shelf.id(),
                "asset_tag",
                g.tags().get(0)),
            Map.of(),
            List.of());
    assertThat(claimed.assetTag()).isEqualTo(g.tags().get(0));
    assertThat(pool.find(g.tags().get(0)).orElseThrow().claimedItemId()).isEqualTo(claimed.id());
    assertThat(pool.claimable(g.tags().get(0))).isFalse();
    // void
    pool.voidTag(t.editor, g.tags().get(1));
    assertThatThrownBy(
            () ->
                items.create(
                    t.editor,
                    Map.of(
                        "category_id",
                        "Tool",
                        "name",
                        "X",
                        "location_id",
                        shelf.id(),
                        "asset_tag",
                        g.tags().get(1)),
                    Map.of(),
                    List.of()))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> pool.voidTag(t.editor, g.tags().get(0)))
        .isInstanceOf(ValidationException.class);
    assertThat(pool.batches()).hasSize(1);
    assertThat(pool.batches().get(0).claimed()).isEqualTo(1);
    assertThat(pool.batches().get(0).voided()).isEqualTo(1);
  }
}
