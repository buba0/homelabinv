package dev.homelabinv.cli;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mysql.MySQLContainer;

/** {@code inv setup} without questions (RELEASE-PREP 4.3), then built-in users from the CLI. */
class CliSetupIT {
  @TempDir Path dir;

  /** A config file that keeps passwords in a file next to it, never in a real keychain. */
  Path fileStoreConfig(String name) throws Exception {
    Path cfg = dir.resolve(name + "/config.toml");
    Files.createDirectories(cfg.getParent());
    Files.writeString(cfg, "[secrets]\nstore = \"file\"\n");
    return cfg;
  }

  static String[] dbArgs(String db) {
    MySQLContainer c = TestDb.container();
    return new String[] {
      "setup",
      "-y",
      "--db-host",
      c.getHost(),
      "--db-port",
      String.valueOf(c.getMappedPort(3306)),
      "--db-name",
      db,
      "--db-user",
      "homelabinv_app",
      "--db-tls",
      "required",
      "--password-stdin"
    };
  }

  static String[] concat(String[] a, String... b) {
    String[] out = java.util.Arrays.copyOf(a, a.length + b.length);
    System.arraycopy(b, 0, out, a.length, b.length);
    return out;
  }

  @Test
  void newDatabaseWithBuiltinAdmin() throws Exception {
    TestDb.root("CREATE DATABASE hl_cli_setup_new");
    Path cfg = fileStoreConfig("new");
    String rootPw = TestDb.container().getPassword();

    CliRun noSchema = CliRun.invIn(cfg, "app-pw\n", dbArgs("hl_cli_setup_new"));
    assertThat(noSchema.code()).isEqualTo(Inv.VALIDATION);
    assertThat(noSchema.err()).contains("--create-schema");

    CliRun r =
        CliRun.invIn(
            cfg,
            "app-pw\n" + rootPw + "\nalice-password\n",
            concat(
                dbArgs("hl_cli_setup_new"),
                "--migrate-user",
                "root",
                "--create-schema",
                "--admin-user",
                "alice",
                "--prefix",
                "LAB",
                "--updates",
                "false",
                "--language",
                "en"));
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(r.out()).contains("Schema ready").contains("Tag prefix LAB").contains("alice");
    String text = Files.readString(cfg);
    assertThat(text)
        .contains("host = ")
        .contains("mode = \"builtin\"")
        .contains("enabled = false")
        .contains("store = \"file\"")
        .doesNotContain("app-pw")
        .doesNotContain(rootPw);
    assertThat(Files.readString(cfg.resolveSibling("secrets.properties"))).contains("app-pw");

    // the admin signs in and manages built-in users
    assertThat(CliRun.invIn(cfg, "alice-password\n", "login", "alice", "--password-stdin").code())
        .isZero();
    CliRun add =
        CliRun.invIn(cfg, "bob-password\n", "users", "add", "bob", "editor", "--password-stdin");
    assertThat(add.code()).as(add.err()).isZero();
    assertThat(CliRun.inv(cfg, "users", "ls").out()).contains("bob").contains("Editor");
    assertThat(CliRun.invIn(cfg, "new-alice-pw\n", "users", "passwd", "--password-stdin").code())
        .isZero();
    assertThat(CliRun.invIn(cfg, "new-alice-pw\n", "login", "alice", "--password-stdin").code())
        .isZero();
    assertThat(CliRun.invIn(cfg, "bob-password\n", "login", "bob", "--password-stdin").code())
        .isZero();
    assertThat(CliRun.inv(cfg, "whoami").out()).contains("bob");
  }

  @Test
  void existingDatabaseWithExternalTable() throws Exception {
    try (TestDb t = TestDb.fresh("clisetup")) {
      Path cfg = fileStoreConfig("old");
      CliRun r =
          CliRun.invIn(
              cfg,
              "app-pw\n",
              concat(
                  dbArgs(t.name),
                  "--auth",
                  "external-table",
                  "--auth-db",
                  "auth",
                  "--auth-table",
                  "users"));
      assertThat(r.code()).as(r.err()).isZero();
      assertThat(r.out()).contains("used as it is").contains("Tag prefix kept: HL");
      assertThat(Files.readString(cfg))
          .contains("mode = \"external-table\"")
          .contains("db = \"auth\"")
          .contains("table = \"users\"");
      CliRun.login(cfg, "editor");
      assertThat(CliRun.inv(cfg, "whoami").out()).contains("editor");
    }
  }

  @Test
  void missingValuesFailWithoutAsking() throws Exception {
    Path cfg = fileStoreConfig("missing");
    CliRun r = CliRun.invIn(cfg, "", "setup", "-y");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("database host");
    assertThat(Files.readString(cfg)).doesNotContain("[db]");
  }
}
