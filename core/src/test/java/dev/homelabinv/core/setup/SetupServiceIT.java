package dev.homelabinv.core.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.auth.AuthConfig;
import dev.homelabinv.core.auth.AuthService;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.config.secrets.FileSecretStore;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.Schema;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The wizard's steps against a real MySQL (RELEASE-PREP 4.3). */
class SetupServiceIT {
  @TempDir Path dir;

  static Map<String, String> db(String name) {
    var c = TestDb.container();
    return SetupService.dbValues(
        c.getHost(), c.getMappedPort(3306), name, "homelabinv_app", "required", "root");
  }

  @Test
  void newDatabaseFromEmptyToFirstAdmin() throws Exception {
    TestDb.root("CREATE DATABASE hl_setup_new");
    AppConfig trial =
        SetupService.trial(db("hl_setup_new"), "app-pw", TestDb.container().getPassword());
    SetupService.Probe p = SetupService.probe(trial);
    assertThat(p.empty()).isTrue();
    assertThat(p.status().tlsCipher()).isNotBlank();

    SetupService.migrate(trial);
    p = SetupService.probe(trial);
    assertThat(p.schema().kind()).isEqualTo(SchemaState.Kind.CURRENT);
    assertThat(p.schema().current()).isEqualTo(Schema.EXPECTED_VERSION);

    SetupService.initNewDatabase(trial, "LAB", ZoneId.of("UTC"), Locale.GERMANY);
    try (Database d = Database.open(trial, PoolPurpose.CLI)) {
      assertThat(one(d, "SELECT value->>'$' FROM settings WHERE setting_key = 'tag.prefix'"))
          .isEqualTo("LAB");
      assertThat(one(d, "SELECT value->>'$' FROM settings WHERE setting_key = 'display_timezone'"))
          .isEqualTo("UTC");
      assertThat(one(d, "SELECT value->>'$' FROM settings WHERE setting_key = 'currency'"))
          .isEqualTo("EUR");
      assertThat(one(d, "SELECT COUNT(*) FROM printers WHERE driver <> 'pdf'")).isEqualTo("0");
      assertThat(
              one(
                  d,
                  "SELECT JSON_TYPE(value) FROM settings"
                      + " WHERE setting_key = 'labels.default_printer'"))
          .isEqualTo("NULL");
    }
    assertThatThrownBy(() -> SetupService.checkPrefix("inv1"))
        .isInstanceOf(ValidationException.class);

    AuthConfig auth = AuthConfig.builtin("hl_setup_new");
    assertThat(SetupService.ensureAdmin(trial, auth, "alice", "alice-password")).isPresent();
    assertThat(SetupService.ensureAdmin(trial, auth, "bob", "bob-password")).isEmpty();
    try (Database d = Database.open(trial, PoolPurpose.CLI)) {
      assertThat(
              new AuthService(d, auth).login("alice", "alice-password", "h", Source.DESKTOP).role())
          .isEqualTo(Role.ADMIN);
    }

    Path cfgFile = dir.resolve("config.toml");
    FileSecretStore store = new FileSecretStore(dir.resolve("secrets.properties"));
    AppConfig target = AppConfig.load(cfgFile, Map.of()).withSecretStore(store);
    String where =
        SetupService.writeConfig(
            target,
            new SetupService.Answers(
                "pl",
                db("hl_setup_new"),
                "app-pw",
                TestDb.container().getPassword(),
                auth,
                true,
                dev.homelabinv.core.update.Upstream.REPO,
                ""));
    assertThat(where).contains("secrets.properties");
    String text = Files.readString(cfgFile);
    assertThat(text)
        .contains("[db]")
        .contains("name = \"hl_setup_new\"")
        .contains("tls = \"required\"")
        .contains("mode = \"builtin\"")
        .contains("language = \"pl\"")
        .doesNotContain("app-pw")
        .doesNotContain("repo"); // the official repo is the default, not written
    AppConfig back = AppConfig.load(cfgFile, Map.of()).withSecretStore(store);
    assertThat(back.dbPassword()).isEqualTo("app-pw");
    assertThat(AuthConfig.from(back)).isEqualTo(auth);
    try (Database d = Database.open(back, PoolPurpose.CLI)) {
      assertThat(d.name()).isEqualTo("hl_setup_new");
    }
  }

  @Test
  void existingDatabaseIsDetectedAndKept() {
    try (TestDb t = TestDb.fresh("setupold")) {
      AppConfig trial = SetupService.trial(db(t.name), "app-pw", null);
      SetupService.Probe p = SetupService.probe(trial);
      assertThat(p.empty()).isFalse();
      assertThat(p.schema().kind()).isEqualTo(SchemaState.Kind.CURRENT);
      assertThat(p.tagPrefix()).contains("HL");
      assertThat(p.hasAdmin()).isTrue();
      assertThat(p.likelyMode()).contains(AuthConfig.Mode.EXTERNAL_TABLE);
      // the database's own old settings suggest the external table (no values in code)
      assertThat(SetupService.suggestedExternal(p))
          .containsEntry("auth.db", "auth")
          .containsEntry("auth.table", "users")
          .containsEntry("auth.col_username", "username");
      AuthConfig ext =
          AuthConfig.external("auth", "users", "username", "password_hash", "id", Optional.empty());
      assertThat(SetupService.testLogin(trial, ext, "admin", "admin-pw")).isTrue();
      assertThat(SetupService.testLogin(trial, ext, "admin", "nope")).isFalse();
      // an admin exists already: nothing is created
      assertThat(SetupService.ensureAdmin(trial, ext, "editor", "editor-pw")).isEmpty();
      assertThatThrownBy(
              () -> SetupService.initNewDatabase(trial, "INV", ZoneId.of("UTC"), Locale.ROOT))
          .isInstanceOf(ValidationException.class);
    }
  }

  static String one(Database d, String sql) {
    String v = d.jdbi().withHandle(h -> h.createQuery(sql).mapTo(String.class).one());
    return v;
  }
}
