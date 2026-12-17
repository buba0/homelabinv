package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Phase 7 CLI: add with a purchase, inv stock, inv maint log / due. */
class CliUpkeepIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("cliupkeep");
    ed = t.configFile(dir, "editor");
    CliRun.login(ed, "editor");
    assertThat(inv(ed, "loc", "add", "--name", "Home", "--short", "HOME", "--type", "site").code())
        .isZero();
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  @Test
  void addWithPurchaseStockAndMaintenance() {
    CliRun r =
        inv(
            ed,
            "add",
            "--cat",
            "Hard drive (HDD)",
            "--name",
            "WD Red 8TB",
            "--loc",
            "HOME",
            "--price",
            "899",
            "--vendor",
            "Shop",
            "--bought",
            "2026-11-20",
            "--warranty-months",
            "36");
    assertThat(r.code()).as(r.err()).isZero();
    String tag = r.out().trim().split("\\s+")[0];
    assertThat(
            t.count(
                "SELECT COUNT(*) FROM purchase_lines WHERE warranty_end = '2029-11-20' AND unit_price = 899"))
        .isEqualTo(1);

    r =
        inv(
            ed,
            "add",
            "--cat",
            "Consumable",
            "--name",
            "Cage nuts",
            "--loc",
            "HOME",
            "--qty",
            "100");
    assertThat(r.code()).as(r.err()).isZero();
    String nuts = r.out().trim().split("\\s+")[0];
    r = inv(ed, "stock", nuts, "-12", "--reason", "used", "--note", "cage nuts for R730");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("now 88");
    assertThat(inv(ed, "stock", nuts).out()).contains("-12").contains("used");
    assertThat(inv(ed, "stock", nuts, "-999").code()).isEqualTo(Inv.VALIDATION);
    assertThat(inv(ed, "stock", nuts, "+5", "--reason", "adjustment").code())
        .isEqualTo(Inv.VALIDATION); // needs --note

    r =
        inv(
            ed,
            "maint",
            "log",
            tag,
            "--summary",
            "SMART long test passed",
            "--action",
            "test",
            "--cost",
            "0");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Logged");
    assertThat(inv(ed, "maint", "due").code()).isZero();
  }
}
