package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static dev.homelabinv.cli.CliRun.invIn;
import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Phase 6 CLI: inv scan (move mode from stdin) and inv audit start / scan / finish. */
class CliScanIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("cliscan");
    ed = t.configFile(dir, "editor");
    CliRun.login(ed, "editor");
    assertThat(inv(ed, "loc", "add", "--name", "Home", "--short", "HOME", "--type", "site").code())
        .isZero();
    assertThat(
            inv(
                    ed,
                    "loc",
                    "add",
                    "--parent",
                    "HOME",
                    "--name",
                    "Lab",
                    "--short",
                    "LAB",
                    "--type",
                    "room")
                .code())
        .isZero();
    assertThat(
            inv(
                    ed,
                    "loc",
                    "add",
                    "--parent",
                    "HOME-LAB",
                    "--name",
                    "Bin",
                    "--short",
                    "BIN",
                    "--type",
                    "container")
                .code())
        .isZero();
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  @Test
  void scanMoveThenAudit() {
    CliRun r = inv(ed, "add", "--cat", "Tool", "--name", "Wrench", "--loc", "HOME", "--count", "3");
    assertThat(r.code()).as(r.err()).isZero();
    List<String> tags = new ArrayList<>();
    r.out().lines().forEach(l -> tags.add(l.trim().split("\\s+")[0]));
    String stdin = String.join("\n", tags.get(0), tags.get(1)) + "\n";
    r = invIn(ed, stdin, "scan", "--mode", "move", "--to", "HOME-LAB-BIN");
    assertThat(r.code()).as(r.out() + r.err()).isZero();
    assertThat(r.out())
        .contains(tags.get(0) + " → HOME-LAB-BIN")
        .contains(tags.get(1) + " → HOME-LAB-BIN");

    assertThat(inv(ed, "audit", "start", "HOME-LAB-BIN").out()).contains("0 / 2 found");
    r = invIn(ed, tags.get(0) + "\n" + tags.get(2) + "\nNOPE-1\n", "audit", "scan");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out())
        .contains("✓ found " + tags.get(0))
        .contains("✗ misplaced " + tags.get(2) + " belongs in HOME")
        .contains("✗ unknown NOPE-1");
    r = inv(ed, "audit", "finish");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out())
        .contains("1 found, 1 missing, 0 moved here, 1 unknown")
        .contains("missing " + tags.get(1));
    assertThat(inv(ed, "audit", "scan").code()).isEqualTo(Inv.NOT_FOUND);
  }
}
