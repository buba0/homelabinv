package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static dev.homelabinv.cli.CliRun.invIn;
import static dev.homelabinv.cli.CliRun.invTty;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.homelabinv.cli.commands.LabelsCommand;
import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** PENDING-LABELS.md 9.1: every inv labels command and exit code, and the two scan modes. */
class CliLabelsIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;
  static Path admin;
  static Path viewer;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("clilabels");
    ed = t.configFile(dir, "editor");
    admin = t.configFile(dir, "admin");
    viewer = t.configFile(dir, "viewer");
    CliRun.login(ed, "editor");
    CliRun.login(admin, "admin");
    CliRun.login(viewer, "viewer");
    assertThat(inv(ed, "loc", "add", "--name", "Home", "--short", "HOME", "--type", "site").code())
        .isZero();
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  /** A batch marked printed; its codes. */
  static List<String> batch(int n) throws Exception {
    CliRun r = inv(ed, "--json", "labels", "batch", "-n", String.valueOf(n), "--printer", "none");
    assertThat(r.code()).as(r.err()).isZero();
    JsonNode j = Out.JSON.readTree(r.out().lines().reduce((a, b) -> b).orElseThrow());
    List<String> codes = new ArrayList<>();
    j.path("codes").forEach(c -> codes.add(c.asText()));
    assertThat(codes).hasSize(n);
    return codes;
  }

  static String str(String sql) {
    return t.db
        .jdbi()
        .withHandle(h -> h.createQuery(sql).mapTo(String.class).findOne().orElse(null));
  }

  static String state(String code) {
    return str("SELECT state FROM tag_pool WHERE asset_tag = '" + code + "'");
  }

  static int counts() {
    return t.count("SELECT COUNT(*) FROM tag_pool")
        + 1000 * t.count("SELECT COUNT(*) FROM tag_batches");
  }

  static String seq() {
    return str("SELECT CAST(GROUP_CONCAT(next_val) AS CHAR) FROM sequences");
  }

  @Test
  void dryRunChangesNothing() {
    int before = counts();
    String s = seq();
    CliRun r = inv(ed, "labels", "batch", "-n", "5", "--printer", "none", "--dry-run");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Would reserve 5 labels").contains("Dry run: nothing changed");
    assertThat(counts()).isEqualTo(before);
    assertThat(seq()).isEqualTo(s);
  }

  @Test
  void batchNonePdfAndDymo() throws Exception {
    List<String> c = batch(3);
    assertThat(c).allMatch(x -> "pending".equals(state(x)));
    // PDF: the file is the print
    Path pdf = dir.resolve("labels.pdf");
    CliRun r = inv(ed, "labels", "batch", "-n", "2", "--printer", "pdf", "--out", pdf.toString());
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(Files.size(pdf)).isPositive();
    assertThat(r.out()).contains("PDF saved: " + pdf);
    // pdf without --out: usage
    assertThat(inv(ed, "labels", "batch", "-n", "2", "--printer", "pdf").code()).isEqualTo(2);
    // DYMO piped: refused before anything is reserved
    int before = counts();
    String s = seq();
    r = inv(ed, "labels", "batch", "-n", "3", "--printer", "DYMO LM280");
    assertThat(r.code()).isEqualTo(2);
    assertThat(r.err()).contains("DYMO batches need someone to cut each label");
    assertThat(counts()).isEqualTo(before);
    assertThat(seq()).isEqualTo(s);
    // in a terminal: one label at a time; q stops, the rest stay not printed
    t.sql("UPDATE printers SET agent_name = 'pi-dymo' WHERE name = 'DYMO LM280'");
    LabelsCommand.dymoWaitMillis = 200;
    try {
      r = invTty(ed, "\nq\n", "labels", "batch", "-n", "3", "--printer", "DYMO LM280");
    } finally {
      LabelsCommand.dymoWaitMillis = 120_000;
      t.sql("UPDATE printers SET agent_name = NULL WHERE name = 'DYMO LM280'");
    }
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out())
        .contains("(1/3). Cut it, then press Enter [r=reprint, s=skip, q=stop]:")
        .contains("(2/3). Cut it")
        .doesNotContain("(3/3)")
        .contains("the rest stay not printed");
    assertThat(t.count("SELECT COUNT(*) FROM tag_pool WHERE state = 'reserved'")).isEqualTo(3);
  }

  @Test
  void lsShowDraftAndTypedCodes() throws Exception {
    List<String> c = batch(2);
    CliRun r = inv(ed, "labels", "ls");
    assertThat(r.code()).isZero();
    assertThat(r.out()).contains(c.get(0)).contains("Waiting to be filled");
    // draft by number only, then ls --no-draft leaves it out
    String num = c.get(0).substring(c.get(0).indexOf('-') + 1).replaceFirst("^0+", "");
    r = inv(ed, "labels", "draft", num, "--name", "Core switch", "--loc", "HOME", "--note", "PoE");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Core switch").contains("at HOME");
    assertThat(inv(ed, "labels", "ls", "--no-draft").out()).doesNotContain(c.get(0));
    assertThat(inv(ed, "labels", "ls", "--at", "HOME").out()).contains(c.get(0));
    JsonNode j = Out.JSON.readTree(inv(ed, "labels", "show", c.get(0), "--json").out());
    assertThat(j.path("state").asText()).isEqualTo("pending");
    assertThat(j.path("draft").path("name").asText()).isEqualTo("Core switch");
    assertThat(j.path("events").size()).isGreaterThanOrEqualTo(2);
    r = inv(ed, "labels", "show", c.get(0).toLowerCase().replace("-", ""));
    assertThat(r.out()).contains("Waiting to be filled").contains("History:");
    assertThat(inv(ed, "labels", "draft", c.get(0), "--clear").out()).contains("has no draft");
    // never issued: 1; junk: 2
    assertThat(inv(ed, "labels", "show", "HL-987654").code()).isEqualTo(1);
    assertThat(inv(ed, "labels", "show", "not a code").code()).isEqualTo(2);
    // an ambiguous number lists the matches
    String other = "CBL-" + c.get(1).substring(c.get(1).indexOf('-') + 1);
    t.sql(
        "INSERT INTO tag_pool (asset_tag, printed_at) VALUES ('" + other + "', UTC_TIMESTAMP(6))");
    String num2 = c.get(1).substring(c.get(1).indexOf('-') + 1).replaceFirst("^0+", "");
    r = inv(ed, "labels", "show", num2);
    assertThat(r.code()).isEqualTo(2);
    assertThat(r.err()).contains(c.get(1)).contains(other).contains("waiting");
  }

  @Test
  void fillExitCodesPromptsAndUndo() throws Exception {
    List<String> c = batch(4);
    // not enough fields, piped: usage error, nothing made
    CliRun r = inv(ed, "labels", "fill", c.get(0), "--cat", "Tool", "--loc", "HOME");
    assertThat(r.code()).isEqualTo(2);
    assertThat(state(c.get(0))).isEqualTo("pending");
    // in a terminal: asked for the name
    r = invTty(ed, "Prompted box\n", "labels", "fill", c.get(0), "--cat", "Tool", "--loc", "HOME");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("name:").contains(c.get(0) + " is now Prompted box");
    assertThat(state(c.get(0))).isEqualTo("filled");
    // filled again: conflict (4)
    r = inv(ed, "labels", "fill", c.get(0), "--name", "X", "--cat", "Tool", "--loc", "HOME");
    assertThat(r.code()).isEqualTo(4);
    // voided: wrong state (3)
    assertThat(inv(ed, "labels", "void", c.get(1), "--reason", "damaged").code()).isZero();
    assertThat(inv(ed, "labels", "void", c.get(1), "--reason", "damaged").code()).isEqualTo(3);
    r = inv(ed, "labels", "fill", c.get(1), "--name", "X", "--cat", "Tool", "--loc", "HOME");
    assertThat(r.code()).isEqualTo(3);
    assertThat(inv(ed, "labels", "void", c.get(2), "--reason", "nope").code()).isEqualTo(2);
    // unvoid: admin only
    assertThat(inv(ed, "labels", "unvoid", c.get(1)).code()).isEqualTo(1);
    assertThat(inv(admin, "labels", "unvoid", c.get(1)).code()).isZero();
    assertThat(state(c.get(1))).isEqualTo("pending");
    // not printed: refused (3) unless --anyway
    assertThat(inv(ed, "labels", "printed", "--not", c.get(1)).code()).isZero();
    assertThat(state(c.get(1))).isEqualTo("reserved");
    r = inv(ed, "labels", "fill", c.get(1), "--name", "NP", "--cat", "Tool", "--loc", "HOME");
    assertThat(r.code()).isEqualTo(3);
    r =
        inv(
            ed,
            "labels",
            "fill",
            c.get(1),
            "--name",
            "NP",
            "--cat",
            "Tool",
            "--loc",
            "HOME",
            "--anyway");
    assertThat(r.code()).as(r.err()).isZero();
    // undo-fill, then again: wrong state
    assertThat(inv(ed, "labels", "undo-fill", c.get(1)).code()).isZero();
    assertThat(state(c.get(1))).isEqualTo("pending");
    assertThat(inv(ed, "labels", "undo-fill", c.get(1)).code()).isEqualTo(3);
    // a viewer may not fill
    r = inv(viewer, "labels", "fill", c.get(3), "--name", "V", "--cat", "Tool", "--loc", "HOME");
    assertThat(r.code()).isEqualTo(1);
    // --into: an existing item takes the label's code
    CliRun add = inv(ed, "add", "--cat", "Tool", "--name", "Old mouse", "--loc", "HOME");
    String oldTag = add.out().trim().split("\\s+")[0];
    r = inv(ed, "labels", "fill", c.get(3), "--into", oldTag);
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(state(c.get(3))).isEqualTo("filled");
    assertThat(str("SELECT name FROM items WHERE asset_tag = '" + c.get(3) + "'"))
        .isEqualTo("Old mouse");
  }

  @Test
  void printedRangesReprintAndBatches() throws Exception {
    List<String> c = batch(3);
    String range = c.get(0) + ".." + c.get(2);
    CliRun r = inv(ed, "labels", "printed", "--not", range);
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("3 label(s) marked not printed");
    assertThat(c).allMatch(x -> "reserved".equals(state(x)));
    assertThat(inv(ed, "labels", "ls", "--state", "reserved").out()).contains(c.get(1));
    assertThat(inv(ed, "labels", "printed", range).out()).contains("3 label(s) marked printed");
    // --not on a label that isn't pending: wrong state
    assertThat(inv(ed, "labels", "printed", "--not", c.get(0)).code()).isZero();
    assertThat(inv(ed, "labels", "printed", "--not", c.get(0)).code()).isEqualTo(3);
    r = inv(ed, "labels", "reprint", c.get(1), "--printer", "PDF sheet");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("PDF saved");
    // batches and cancel
    JsonNode b = Out.JSON.readTree(inv(ed, "labels", "batches", "--json").out());
    String id = null;
    for (JsonNode x : b) {
      if (x.path("first").asText().equals(c.get(0))) {
        id = x.path("id").asText();
      }
    }
    assertThat(id).isNotNull();
    assertThat(inv(ed, "labels", "batches").out()).contains(c.get(0) + " … " + c.get(2));
    assertThat(inv(ed, "labels", "batch-cancel", "nope").code()).isEqualTo(2);
    assertThat(inv(ed, "labels", "batch-cancel", id).code()).isZero();
    assertThat(c).allMatch(x -> "voided".equals(state(x)));
  }

  @Test
  void scanFillAndTagPlaceModes() throws Exception {
    List<String> c = batch(3);
    // tag & place: drafts only
    int items = t.count("SELECT COUNT(*) FROM items");
    CliRun r =
        invIn(ed, c.get(0) + "\n" + c.get(1) + "\n", "scan", "--mode", "tag-place", "--to", "HOME");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("✓ " + c.get(0) + " tagged at Home");
    assertThat(r.err()).contains("2 labels tagged in 1 place");
    assertThat(t.count("SELECT COUNT(*) FROM items")).isEqualTo(items);
    // fill: a label, its serial, then the next label; without a name it stays a draft
    assertThat(inv(ed, "labels", "draft", c.get(0), "--name", "Scanned disk").code()).isZero();
    r =
        invIn(
            ed,
            c.get(0) + "\nSER-SCAN-1\n" + c.get(2) + "\n",
            "scan",
            "--mode",
            "fill",
            "--cat",
            "Tool");
    assertThat(r.code()).isEqualTo(2);
    assertThat(r.out())
        .contains("serial of " + c.get(0) + ": SER-SCAN-1")
        .contains("✓ " + c.get(0) + " → Scanned disk")
        .contains("(saved as a draft)");
    assertThat(r.err()).contains("1 filled, 1 saved as draft, 0 skipped");
    assertThat(str("SELECT serial_number FROM items WHERE asset_tag = '" + c.get(0) + "'"))
        .isEqualTo("SER-SCAN-1");
    assertThat(state(c.get(2))).isEqualTo("pending");
    // a pending label in a mode that needs an item
    r = invIn(ed, c.get(1) + "\n", "scan", "--mode", "status", "--status", "spare");
    assertThat(r.out()).contains(c.get(1) + " isn't an item yet · Fill…");
  }
}
