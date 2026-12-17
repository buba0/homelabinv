package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Phase 2 CLI: add / show / ls / mv / into / edit / tag / loc, with exit codes (SPEC 11). */
class CliItemsIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;
  static Path view;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("cliitems");
    ed = t.configFile(dir, "editor");
    view = t.configFile(dir, "viewer");
    CliRun.login(ed, "editor");
    CliRun.login(view, "viewer");
    assertThat(inv(ed, "loc", "add", "--name", "Home", "--short", "HOME", "--type", "site").code())
        .isZero();
    assertThat(inv(ed, "loc", "add", "--parent", "HOME", "--name", "Lab", "--type", "room").out())
        .contains("HOME-LAB");
    assertThat(
            inv(
                    ed,
                    "loc",
                    "add",
                    "--parent",
                    "HOME-LAB",
                    "--name",
                    "Rack A",
                    "--type",
                    "rack",
                    "--units",
                    "12")
                .out())
        .contains("HOME-LAB-RACKA");
    assertThat(
            inv(
                    ed,
                    "loc",
                    "add",
                    "--parent",
                    "HOME-LAB-RACKA",
                    "--name",
                    "Shelf 2",
                    "--short",
                    "SH2",
                    "--type",
                    "shelf")
                .code())
        .isZero();
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  @Test
  void addShowListMoveEdit() {
    CliRun r =
        inv(
            ed,
            "add",
            "--cat",
            "Hard drive (HDD)",
            "--name",
            "WD Red 8TB",
            "--loc",
            "HOME-LAB-RACKA-SH2",
            "--serial",
            "WX12",
            "--custom",
            "capacity_bytes=8TB",
            "--tag",
            "zfs:tank",
            "--count",
            "2");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("WD Red 8TB #1").contains("WD Red 8TB #2");
    String tag1 = r.out().lines().findFirst().orElseThrow().split("\\s+")[0];

    r = inv(ed, "show", tag1.replace("-0000", "-"));
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out())
        .contains("WD Red 8TB #1")
        .contains("HOME-LAB-RACKA-SH2")
        .contains("capacity_bytes")
        .contains("zfs:tank")
        .contains("editor created it");

    r = inv(ed, "ls", "cat:\"Hard drive\" tag:zfs:tank");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("WD Red 8TB #1").contains("WD Red 8TB #2");
    assertThat(inv(ed, "--json", "ls", "custom.capacity_bytes:>=8TB").out())
        .contains("\"asset_tag\":\"" + tag1 + "\"");
    assertThat(inv(ed, "ls", "custom.capacity_bytes:>8TB").out()).doesNotContain("WD Red");

    r =
        inv(
            ed,
            "add",
            "--cat",
            "Server",
            "--name",
            "Dell R730",
            "--loc",
            "HOME-LAB-RACKA",
            "--rack-u",
            "3",
            "--height",
            "2",
            "--set",
            "hostname=pve02");
    assertThat(r.code()).as(r.err()).isZero();
    String server = r.out().trim().split("\\s+")[0];
    assertThat(inv(ed, "into", server, tag1, "--slot", "Bay 1").out()).contains("inside " + server);
    assertThat(inv(ed, "show", tag1).out())
        .contains("Inside")
        .contains("Bay 1")
        .contains("Location       HOME-LAB-RACKA ");

    // rack overlap → exit 5
    r =
        inv(
            ed,
            "add",
            "--cat",
            "Network switch",
            "--name",
            "SW1",
            "--loc",
            "HOME-LAB-RACKA",
            "--rack-u",
            "4");
    assertThat(r.code()).isEqualTo(Inv.CONFLICT);
    assertThat(r.err()).contains("Dell R730");
    assertThat(inv(ed, "loc", "rack", "HOME-LAB-RACKA").out())
        .contains("Dell R730")
        .contains("2 / 12 U used");

    r = inv(ed, "edit", server, "--set", "ip=192.168.1.12", "--custom", "bmc_type=iDRAC");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(inv(ed, "edit", server, "--set", "ip=not-an-ip").code()).isEqualTo(Inv.VALIDATION);
    assertThat(inv(ed, "tag", "add", server, "10gbe").out()).contains("10gbe");
    assertThat(inv(ed, "tag", "rm", server, "10gbe").out()).contains("(no tags)");
    assertThat(inv(ed, "mv", server, "HOME-LAB").code()).isZero();
    assertThat(inv(ed, "show", tag1).out()).contains("HOME-LAB ");
    assertThat(inv(ed, "loc", "ls", "--tree").out()).contains("Lab  HOME-LAB (room)");
  }

  @Test
  void exitCodes() {
    assertThat(inv(ed, "show", "HL-999999").code()).isEqualTo(Inv.NOT_FOUND);
    assertThat(inv(ed, "ls", "bogus:1").code()).isEqualTo(Inv.VALIDATION);
    assertThat(inv(ed, "ls", "status:nope").code()).isEqualTo(Inv.VALIDATION);
    assertThat(inv(ed, "add", "--cat", "Nope", "--name", "x", "--loc", "HOME").code())
        .isEqualTo(Inv.NOT_FOUND);
    assertThat(
            inv(ed, "loc", "add", "--parent", "HOME", "--name", "Bad", "--type", "drawer").code())
        .isEqualTo(Inv.VALIDATION);
    // a viewer can read but not write
    assertThat(inv(view, "ls").code()).isZero();
    CliRun r = inv(view, "add", "--cat", "Tool", "--name", "Drill", "--loc", "HOME");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("viewer");
    assertThat(inv(ed, "completion").out()).contains("inv");
  }
}
