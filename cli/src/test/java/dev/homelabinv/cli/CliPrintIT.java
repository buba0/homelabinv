package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.testing.TestDb;
import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Phase 5 CLI: inv print / preview / jobs / tags generate, exit code 6 (SPEC 11). */
class CliPrintIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;
  static String tag;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("cliprint");
    ed = t.configFile(dir, "editor");
    CliRun.login(ed, "editor");
    assertThat(inv(ed, "loc", "add", "--name", "Home", "--short", "HOME", "--type", "site").code())
        .isZero();
    CliRun r =
        inv(ed, "add", "--cat", "Tool", "--name", "Drill", "--loc", "HOME", "--serial", "CN0X1234");
    assertThat(r.code()).as(r.err()).isZero();
    tag = r.out().trim().split("\\s+")[0];
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  @Test
  void previewPrintJobsTags() throws Exception {
    CliRun r = inv(ed, "print", "preview", tag, "--template", "Zebra – item", "--zpl");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).startsWith("^XA").contains("^FDMA," + tag).contains("S/N CN0X1234");
    Path png = dir.resolve("out/label.png");
    r = inv(ed, "print", "preview", tag, "--template", "DYMO – item", "--out", png.toString());
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(Files.size(png)).isGreaterThan(100);

    List<String> got = new CopyOnWriteArrayList<>();
    try (ServerSocket ss = new ServerSocket(0)) {
      Thread th =
          Thread.ofVirtual()
              .start(
                  () -> {
                    try (Socket s = ss.accept()) {
                      ByteArrayOutputStream b = new ByteArrayOutputStream();
                      s.getInputStream().transferTo(b);
                      got.add(b.toString(StandardCharsets.UTF_8));
                    } catch (Exception e) {
                      // closed
                    }
                  });
      t.sql(
          "UPDATE printers SET connection = 'tcp://127.0.0.1:"
              + ss.getLocalPort()
              + "' WHERE name = 'Zebra 40x25'");
      r = inv(ed, "print", tag, "--printer", "Zebra 40x25", "--copies", "2");
      assertThat(r.code()).as(r.err()).isZero();
      assertThat(r.out()).contains("sent to Zebra 40x25");
      th.join(5000);
      assertThat(got).hasSize(1);
      assertThat(got.get(0)).contains("^PQ2");
    }
    t.sql("UPDATE printers SET connection = 'tcp://127.0.0.1:1' WHERE name = 'Zebra 40x25'");
    r = inv(ed, "print", tag, "--printer", "Zebra 40x25");
    assertThat(r.code()).isEqualTo(Inv.PRINTER);
    assertThat(r.err()).contains("127.0.0.1:1");

    // queued for an agent
    t.sql("UPDATE printers SET agent_name = 'pi-dymo' WHERE name = 'DYMO LM280'");
    r = inv(ed, "print", tag, "--printer", "DYMO LM280");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Queued job").contains("offline");
    r = inv(ed, "print", "jobs");
    assertThat(r.out()).contains("DYMO LM280").contains("queued");

    r = inv(ed, "tags", "generate", "--count", "3", "--no-print");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Reserved 3 tags");
    assertThat(inv(ed, "tags", "ls").out()).contains("3");
    assertThat(inv(ed, "print", "loc", "HOME", "--printer", "PDF sheet").out())
        .contains("PDF saved");

    // FILTERS 6.3, 7.2: labels for a filter, asked with the count first
    r = inv(ed, "print", "--filter", "name:drill", "--printer", "PDF sheet");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("1 items match. Add --yes");
    r = CliRun.invTty(ed, "n\n", "print", "--filter", "name:drill", "--printer", "PDF sheet");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.out()).contains("Print 1 label? [y/N]");
    r = CliRun.invTty(ed, "y\n", "print", "--filter", "name:drill", "--printer", "PDF sheet");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("PDF saved");
    r = inv(ed, "print", "--view", "Recently added", "--yes", "--printer", "PDF sheet");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("PDF saved");
    assertThat(inv(ed, "print", "--filter", "name:nothing-like-this").code())
        .isEqualTo(Inv.VALIDATION);
  }
}
