package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Phase 4 CLI: inv status / lend / return and their exit codes. */
class CliStatusIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;
  static Path admin;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("clistatus");
    ed = t.configFile(dir, "editor");
    admin = t.configFile(dir, "admin");
    CliRun.login(ed, "editor");
    CliRun.login(admin, "admin");
    inv(ed, "loc", "add", "--name", "Home", "--short", "HOME", "--type", "site");
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static String add(String name, String status) {
    CliRun r =
        inv(
            ed,
            "add",
            "--cat",
            "Hard drive (HDD)",
            "--name",
            name,
            "--loc",
            "HOME",
            "--status",
            status);
    assertThat(r.code()).as(r.err()).isZero();
    return r.out().trim().split("\\s+")[0];
  }

  @Test
  void statusWithFieldsAndMissingFields() {
    String d = add("Disk A", "received");
    CliRun r = inv(ed, "status", d, "rma");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("vendor").contains("case_number");
    r =
        inv(
            ed,
            "status",
            d,
            "rma",
            "--field",
            "vendor=Shop",
            "--field",
            "case_number=RMA-5521",
            "--field",
            "sent_on=2026-12-05");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("received → rma");
    assertThat(inv(ed, "show", d).out()).contains("RMA RMA-5521 with Shop");
    // not allowed from rma: exit 2 with the allowed list
    r = inv(ed, "status", d, "sold");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("Allowed: Received, In stock, Disposed, Lost");
    // no target: lists what is allowed and the fields
    assertThat(inv(ed, "status", d).out()).contains("Allowed:").contains("outcome*");
    assertThat(inv(ed, "status", d, "in_stock", "--field", "outcome=repaired").code()).isZero();
  }

  @Test
  void lendAndReturn() {
    String d = add("Disk B", "in_stock");
    CliRun r = inv(ed, "lend", d, "--to", "Piotr", "--due", "2099-12-20");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(inv(ed, "show", d).out()).contains("Lent to Piotr");
    assertThat(inv(ed, "lend", d, "--to", "Anna").code()).isEqualTo(Inv.VALIDATION); // already lent
    r = inv(ed, "return", d, "--condition", "worn");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("is back (In stock)");
  }

  @Test
  void overrideIsAdminOnly() {
    String d = add("Disk C", "in_stock");
    inv(ed, "status", d, "lost", "--field", "last_seen=2026-01-01");
    inv(ed, "status", d, "disposed", "--field", "method=binned", "--field", "data_wiped=yes");
    assertThat(
            inv(ed, "status", d, "in_stock", "--override", "--reason", "found it after all").code())
        .isEqualTo(Inv.VALIDATION);
    CliRun r = inv(admin, "status", d, "in_stock", "--override", "--reason", "found it after all");
    assertThat(r.code()).as(r.err()).isZero();
  }
}
