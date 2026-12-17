package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static dev.homelabinv.cli.CliRun.invIn;
import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Phase 8 CLI: inv note, inv attach, interfaces in inv show. */
class CliFilesIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("clifiles");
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
  void noteAttachShow() throws Exception {
    CliRun r = inv(ed, "add", "--cat", "Server", "--name", "Dell R730", "--loc", "HOME");
    String tag = r.out().trim().split("\\s+")[0];
    r = inv(ed, "note", tag, "--kind", "issue", "Fan 3 noisy above 40% PWM");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(
            invIn(ed, "## Config\n\n```\nauto eth0\n```\n", "note", tag, "-", "--kind", "config")
                .code())
        .isZero();
    assertThat(inv(ed, "note", tag, "--list").out())
        .contains("[issue]")
        .contains("Fan 3 noisy")
        .contains("auto eth0");
    Path f = dir.resolve("invoice.txt");
    Files.writeString(f, "Invoice 123");
    r = inv(ed, "attach", tag, f.toString(), "--kind", "invoice");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Attached invoice.txt");
    assertThat(inv(ed, "attach", tag, "--list").out()).contains("invoice.txt").contains("invoice");
    Path back = dir.resolve("back.txt");
    assertThat(inv(ed, "attach", tag, "--get", "invoice.txt", "--out", back.toString()).code())
        .isZero();
    assertThat(Files.readString(back)).isEqualTo("Invoice 123");
    assertThat(inv(ed, "attach", tag, dir.resolve("x.heic").toString()).code()).isNotZero();
    t.sql(
        "INSERT INTO interfaces (id, item_id, name, mac) SELECT UNHEX(REPLACE(UUID(),'-','')), id, 'eth0', 'aa:bb:cc:dd:ee:ff' FROM items WHERE asset_tag = '"
            + tag
            + "'");
    assertThat(inv(ed, "show", tag).out())
        .contains("Interfaces")
        .contains("eth0")
        .contains("aa:bb:cc:dd:ee:ff");
  }
}
