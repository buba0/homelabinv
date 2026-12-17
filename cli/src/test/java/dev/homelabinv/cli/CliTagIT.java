package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static dev.homelabinv.cli.CliRun.invIn;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.homelabinv.core.testing.TestDb;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** LABEL-REASSIGN.md 8 / 10.2 "CLI": every inv tag command and exit code, and scan pairs. */
class CliTagIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;
  static Path admin;
  static Path viewer;
  static int n;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("clitag");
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

  static String add(String name) {
    CliRun r =
        inv(ed, "add", "--cat", "Tool", "--name", name, "--loc", "HOME", "--serial", "SN" + (++n));
    assertThat(r.code()).as(r.err()).isZero();
    return r.out().trim().split("\\s+")[0];
  }

  static String owner(String code) throws Exception {
    CliRun r = inv(ed, "tag", "state", code, "--json");
    JsonNode j = Out.JSON.readTree(r.out());
    return j.path("item").path("name").asText(null);
  }

  static String id(CliRun r) {
    Matcher m = Pattern.compile("Reassignment ([0-9a-f-]{36})").matcher(r.out());
    assertThat(m.find()).as(r.out() + r.err()).isTrue();
    return m.group(1);
  }

  @Test
  void reassignAskUndoHistory() throws Exception {
    String a = add("Mouse A");
    int serialA = n;
    String b = add("Mouse B");
    // without --yes: the plan, then the question; "n" changes nothing
    CliRun r = invIn(ed, "n\n", "tag", "reassign", a, "--to", b, "--reason", "wrong mouse");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out())
        .contains("1. " + a + " moves from Mouse A")
        .contains("Reassign? [y/N]")
        .contains("Nothing changed");
    assertThat(owner(a)).isEqualTo("Mouse A");
    // "y": done, with the undo hint; B given by serial
    r = invIn(ed, "y\n", "tag", "reassign", a, "--to", "SN" + n, "--reason", "wrong mouse");
    assertThat(r.code()).as(r.err()).isZero();
    String rid = id(r);
    assertThat(r.out()).contains("(undo: inv tag undo " + rid + ")");
    assertThat(owner(a)).isEqualTo("Mouse B");
    // B's old code is retired; state and history explain it
    r = inv(ed, "tag", "state", b);
    assertThat(r.code()).isZero();
    assertThat(r.out()).contains("retired").contains("Mouse B");
    r = inv(ed, "tag", "history", a);
    assertThat(r.out())
        .contains("Mouse A")
        .contains("Mouse B")
        .contains(rid)
        .contains("wrong mouse");
    r = inv(ed, "tag", "history", "--item", "SN" + serialA);
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains(a).contains("CODE");
    // undo
    r = inv(ed, "tag", "undo", rid);
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Undone");
    assertThat(owner(a)).isEqualTo("Mouse A");
    assertThat(owner(b)).isEqualTo("Mouse B");
    // undo twice: refused (2); a bad id: 2; an unknown id: 3
    assertThat(inv(ed, "tag", "undo", rid).code()).isEqualTo(Inv.VALIDATION);
    assertThat(inv(ed, "tag", "undo", "not-an-id").code()).isEqualTo(Inv.VALIDATION);
    assertThat(inv(ed, "tag", "undo", "00000000-0000-0000-0000-000000000001").code())
        .isEqualTo(Inv.NOT_FOUND);
  }

  @Test
  void jsonWithoutYesIsADryRun() throws Exception {
    String a = add("Json A");
    String b = add("Json B");
    int before = t.count("SELECT COUNT(*) FROM tag_reassignments");
    int events = t.count("SELECT COUNT(*) FROM history_events");
    int seq = t.count("SELECT next_val FROM sequences WHERE name = 'asset_tag'");
    CliRun r = inv(ed, "tag", "reassign", a, "--to", b, "--json");
    assertThat(r.code()).as(r.err()).isZero();
    JsonNode j = Out.JSON.readTree(r.out());
    assertThat(j.get("dry_run").asBoolean()).isTrue();
    assertThat(j.get("mode").asText()).isEqualTo("move");
    assertThat(j.get("lines").size()).isGreaterThan(1);
    assertThat(r.out()).doesNotContain("Reassign?");
    // the global --json works the same
    assertThat(inv(ed, "--json", "tag", "reassign", a, "--to", b).code()).isZero();
    assertThat(t.count("SELECT COUNT(*) FROM tag_reassignments")).isEqualTo(before);
    assertThat(t.count("SELECT COUNT(*) FROM history_events")).isEqualTo(events);
    assertThat(t.count("SELECT next_val FROM sequences WHERE name = 'asset_tag'")).isEqualTo(seq);
    assertThat(owner(a)).isEqualTo("Json A");
    // --json --yes runs it and prints the result
    r = inv(ed, "tag", "reassign", a, "--to", b, "--json", "--yes", "--old-code", "pool");
    assertThat(r.code()).as(r.err()).isZero();
    j = Out.JSON.readTree(r.out());
    assertThat(j.get("dry_run").asBoolean()).isFalse();
    assertThat(j.get("reassignment_id").asText()).hasSize(36);
    assertThat(j.get("old_code_fate").asText()).isEqualTo("pool");
    assertThat(owner(a)).isEqualTo("Json B");
    assertThat(inv(ed, "tag", "state", b).out()).contains("unclaimed blank tag");
  }

  @Test
  void soldWarningNeedsAcceptWarnings() throws Exception {
    String a = add("Sold A");
    String b = add("Kept B");
    t.sql("UPDATE items SET status = 'sold' WHERE asset_tag = '" + a + "'");
    CliRun r = inv(ed, "tag", "reassign", a, "--to", b, "--yes");
    assertThat(r.code()).as(r.out() + r.err()).isEqualTo(Inv.NEEDS_ACCEPT);
    assertThat(r.out()).contains("! " + a + " was sold with Sold A");
    assertThat(r.err()).contains("--accept-warnings");
    assertThat(owner(a)).isEqualTo("Sold A");
    r = inv(ed, "tag", "reassign", a, "--to", b, "--yes", "--accept-warnings");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(owner(a)).isEqualTo("Kept B");
  }

  @Test
  void refusalsAndNotFound() {
    String a = add("Ref A");
    String c = add("Ref C");
    t.sql("UPDATE items SET status = 'disposed' WHERE asset_tag = '" + c + "'");
    // B is disposed: refused by a rule
    CliRun r = inv(ed, "tag", "reassign", a, "--to", c, "--yes");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("Change its status first");
    // the same item
    assertThat(inv(ed, "tag", "reassign", a, "--to", a, "--yes").code()).isEqualTo(Inv.VALIDATION);
    // never issued: refused, with the admin hint
    r = inv(ed, "tag", "reassign", "HL-777777", "--to", a, "--yes");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("never issued").contains("inv tag adopt");
    // a target nobody has / a code that's nothing at all: 3
    assertThat(inv(ed, "tag", "reassign", a, "--to", "NOPE-XYZ", "--yes").code())
        .isEqualTo(Inv.NOT_FOUND);
    assertThat(inv(ed, "tag", "reassign", "nothing-here", "--to", a, "--yes").code())
        .isEqualTo(Inv.NOT_FOUND);
    assertThat(inv(ed, "tag", "state", "nothing-here").code()).isEqualTo(Inv.NOT_FOUND);
    assertThat(inv(ed, "tag", "history", "nothing-here").code()).isEqualTo(Inv.NOT_FOUND);
    // a location label is explained
    r = inv(ed, "tag", "state", "HOME");
    assertThat(r.out()).contains("Location labels follow their location");
    // viewers can't
    assertThat(inv(viewer, "tag", "reassign", a, "--to", c, "--yes").code())
        .isEqualTo(Inv.VALIDATION);
    // bad option values and argument mixes: 2
    assertThat(inv(ed, "tag", "reassign", a, "--to", c, "--old-code", "burn").code())
        .isEqualTo(Inv.VALIDATION);
    assertThat(inv(ed, "tag", "reassign", a).code()).isEqualTo(Inv.VALIDATION);
    assertThat(inv(ed, "tag", "history").code()).isEqualTo(Inv.VALIDATION);
  }

  @Test
  void conflictIsExitFive() throws Exception {
    String a = add("Conf A");
    String b = add("Conf B");
    // someone changes B while the user reads the plan: the answer stream bumps B's version
    InputStream answer =
        new InputStream() {
          final InputStream y = new ByteArrayInputStream("y\n".getBytes(StandardCharsets.UTF_8));
          boolean bumped;

          @Override
          public int read() throws java.io.IOException {
            if (!bumped) {
              bumped = true;
              t.sql("UPDATE items SET version = version + 1 WHERE asset_tag = '" + b + "'");
            }
            return y.read();
          }
        };
    picocli.CommandLine cl = Inv.commandLine(answer);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out));
    cl.setErr(new PrintWriter(err));
    int code = cl.execute("--config", ed.toString(), "--no-color", "tag", "reassign", a, "--to", b);
    assertThat(code).as(out + "\n" + err).isEqualTo(Inv.CONFLICT);
    assertThat(owner(a)).isEqualTo("Conf A");
  }

  @Test
  void toNewSwapClaimAdoptReuse() throws Exception {
    // --to-new: the code moves onto a new item made with inv add's options
    String a = add("New A");
    CliRun r =
        inv(
            ed,
            "tag",
            "reassign",
            a,
            "--to-new",
            "--cat",
            "Tool",
            "--name",
            "Logitech M705",
            "--loc",
            "HOME",
            "--yes");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(owner(a)).isEqualTo("Logitech M705");
    assertThat(inv(ed, "tag", "reassign", a, "--to-new", "--yes").code())
        .isEqualTo(Inv.VALIDATION); // needs --cat and --name

    // swap: stickers already in place by default
    String s1 = add("Swap 1");
    String s2 = add("Swap 2");
    r = inv(ed, "tag", "swap", s1, s2, "--yes");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(owner(s1)).isEqualTo("Swap 2");
    assertThat(owner(s2)).isEqualTo("Swap 1");
    r = inv(ed, "tag", "swap", s1, s2, "--swap-stickers", "--json");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Stick ");
    r = inv(ed, "tag", "swap", s1, s2, "--stickers-already-swapped", "--yes");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(owner(s1)).isEqualTo("Swap 1");
    assertThat(inv(ed, "tag", "swap", s1, "HL-888888", "--yes").code()).isEqualTo(Inv.VALIDATION);

    // claim: an unclaimed blank tag onto an existing item; its old code back to the pool
    String c = add("Claim B");
    t.sql("INSERT INTO tag_pool (asset_tag, batch_id) VALUES ('HL-900001', NULL)");
    r = inv(ed, "tag", "claim", "HL-900001", "--item", c, "--old-code", "pool", "--yes");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(owner("HL-900001")).isEqualTo("Claim B");
    assertThat(inv(ed, "tag", "state", c).out()).contains("unclaimed blank tag");
    // claim of an owned code points to reassign
    r = inv(ed, "tag", "claim", s1, "--item", "HL-900001", "--yes");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("inv tag reassign");

    // adopt: admins only
    String d = add("Adopt B");
    assertThat(inv(ed, "tag", "adopt", "HL-950000", "--item", d, "--yes").code())
        .isEqualTo(Inv.VALIDATION);
    r = inv(admin, "tag", "adopt", "HL-950000", "--item", d, "--yes");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(owner("HL-950000")).isEqualTo("Adopt B");

    // reuse: d's old code d is retired now
    String e = add("Reuse B");
    assertThat(inv(ed, "tag", "reuse", d, "--item", e, "--yes").code()).isEqualTo(Inv.VALIDATION);
    r = inv(admin, "tag", "reuse", d, "--item", e, "--yes");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(owner(d)).isEqualTo("Reuse B");
  }

  @Test
  void printQueuesTheNeededLabels() {
    String a = add("Print A");
    String b = add("Print B");
    t.sql("UPDATE printers SET agent_name = 'pi-dymo-tag' WHERE name = 'DYMO LM280'");
    int jobs = t.count("SELECT COUNT(*) FROM label_jobs");
    CliRun r =
        inv(ed, "tag", "reassign", a, "--to", b, "--yes", "--print", "--printer", "DYMO LM280");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.err()).contains("Queued job");
    assertThat(t.count("SELECT COUNT(*) FROM label_jobs")).isEqualTo(jobs + 1);
  }

  @Test
  void scanModeReassignPairs() throws Exception {
    List<String> a = new ArrayList<>();
    List<String> b = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      a.add(add("Box A" + i));
      b.add(add("Box B" + i));
    }
    String stdin = a.get(0) + "\n" + b.get(0) + "\n" + a.get(1) + "\n" + b.get(1) + "\n";
    CliRun r = invIn(ed, stdin, "scan", "--mode", "reassign", "--old-code", "pool");
    assertThat(r.code()).as(r.out() + r.err()).isZero();
    assertThat(r.out())
        .contains("✓ " + a.get(0) + " → Box B0 · " + b.get(0) + " back to the blank tags")
        .contains("✓ " + a.get(1) + " → Box B1");
    assertThat(r.err()).contains("2 label(s) moved");
    assertThat(owner(a.get(1))).isEqualTo("Box B1");
    assertThat(inv(ed, "tag", "state", b.get(1)).out()).contains("unclaimed blank tag");

    // the same code twice stops with an error
    String x = add("Twice A");
    r = invIn(ed, x + "\n" + x + "\n", "scan", "--mode", "reassign");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.out()).contains("✗ That's the same label again");
    // half a pair at the end: error, nothing changed
    r = invIn(ed, x + "\n", "scan", "--mode", "reassign");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("has no second scan");
    assertThat(owner(x)).isEqualTo("Twice A");
    // a sold old owner needs a decision: stop
    String sold = add("Sold scan A");
    String y = add("Sold scan B");
    t.sql("UPDATE items SET status = 'sold' WHERE asset_tag = '" + sold + "'");
    r = invIn(ed, sold + "\n" + y + "\n", "scan", "--mode", "reassign");
    assertThat(r.code()).isEqualTo(Inv.NEEDS_ACCEPT);
    assertThat(r.out()).contains("✗").contains("inv tag reassign " + sold + " --to " + y);
    assertThat(owner(sold)).isEqualTo("Sold scan A");
    // retired code in another scan mode: the hint
    String gone = add("Retire me B");
    String mover = add("Retire me A");
    assertThat(inv(ed, "tag", "reassign", mover, "--to", gone, "--yes").code()).isZero();
    // a retired code at step 1 is an admin case: stop
    r = invIn(ed, gone + "\n", "scan", "--mode", "reassign");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.out()).contains("✗ " + gone + " is retired");
    r = invIn(ed, gone + "\n", "scan", "--mode", "view");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.out())
        .contains("✗ " + gone + " was retired")
        .contains("Retire me B")
        .contains("(see inv tag history <code>)");
    assertThat(inv(ed, "scan", "--mode", "bogus").code()).isEqualTo(Inv.VALIDATION);
  }
}
