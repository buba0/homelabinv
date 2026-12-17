package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Phase 9 CLI: inv export/import csv, inv report, inv disk import-smart, inv webhooks. */
class CliExtrasIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;
  static Path adm;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("cliextras");
    ed = t.configFile(dir, "editor");
    adm = t.configFile(dir, "admin");
    CliRun.login(ed, "editor");
    CliRun.login(adm, "admin");
    assertThat(inv(ed, "loc", "add", "--name", "Home", "--short", "HOME", "--type", "site").code())
        .isZero();
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  @Test
  void csvRoundTripReportsSmartWebhooks() throws Exception {
    CliRun r =
        inv(
            ed,
            "add",
            "--cat",
            "Hard drive (HDD)",
            "--name",
            "Disk one",
            "--serial",
            "CLI-SN-1",
            "--loc",
            "HOME");
    assertThat(r.code()).as(r.err()).isZero();
    String tag = r.out().trim().split("\\s+")[0];
    r = inv(ed, "export", "csv", "Disk");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).startsWith("asset_tag,name,").contains(tag).contains("CLI-SN-1");
    Path csv = dir.resolve("items.csv");
    Files.writeString(csv, r.out().replace("Disk one", "Disk one renamed"));
    r = inv(adm, "import", "csv", csv.toString(), "--dry-run");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Dry run: 0 to create, 1 to update, 0 unchanged.");
    assertThat(inv(ed, "show", tag).out()).contains("Disk one").doesNotContain("renamed");
    assertThat(inv(ed, "import", "csv", csv.toString()).code()).isNotZero(); // admin only
    assertThat(inv(adm, "import", "csv", csv.toString()).code()).isZero();
    assertThat(inv(ed, "show", tag).out()).contains("Disk one renamed");
    Path bad = dir.resolve("bad.csv");
    Files.writeString(bad, "name,category,location_code\nX,Nope,HOME\n");
    r = inv(adm, "import", "csv", bad.toString());
    assertThat(r.code()).isEqualTo(2);
    assertThat(r.err()).contains("line 2 [category]").contains("Nothing was changed");

    Path smart = dir.resolve("sda.json");
    Files.writeString(
        smart,
        "{\"serial_number\":\"CLI-SN-1\",\"smart_status\":{\"passed\":true},\"power_on_time\":{\"hours\":777}}");
    r = inv(ed, "disk", "import-smart", smart.toString());
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains(tag).contains("OK").contains("777");

    r = inv(ed, "report", "disks");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains(tag).contains("777");
    Path pdf = dir.resolve("disks.pdf");
    assertThat(inv(ed, "report", "disks", "--pdf", pdf.toString()).code()).isZero();
    assertThat(Files.readAllBytes(pdf)).startsWith("%PDF".getBytes());
    assertThat(inv(ed, "report", "nope").code()).isEqualTo(2);

    r =
        inv(
            adm,
            "webhooks",
            "add",
            "http://127.0.0.1:9/hook",
            "--secret",
            "longenough",
            "--event",
            "item.created");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(inv(adm, "webhooks", "ls").out())
        .contains("http://127.0.0.1:9/hook")
        .contains("item.created");
    assertThat(inv(adm, "webhooks", "rm", r.out().trim()).code()).isZero();
    assertThat(inv(adm, "webhooks", "ls").out()).doesNotContain("127.0.0.1:9");
  }
}
