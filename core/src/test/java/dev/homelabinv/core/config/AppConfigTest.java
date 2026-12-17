package dev.homelabinv.core.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.config.secrets.FileSecretStore;
import dev.homelabinv.core.error.ConfigException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AppConfigTest {
  @TempDir Path dir;

  @Test
  void noPersonalDefaultsWhenFileMissing() {
    AppConfig cfg = AppConfig.load(dir.resolve("config.toml"), Map.of());
    assertThat(cfg.fileExists()).isFalse();
    assertThatThrownBy(cfg::dbHost)
        .isInstanceOf(ConfigException.class)
        .hasMessageContaining("db.host");
    assertThat(cfg.dbPort()).isEqualTo(3306);
    assertThat(cfg.dbName()).isEqualTo("homelabinv");
    assertThat(cfg.sslMode()).isEqualTo("PREFERRED");
    assertThat(cfg.language()).isEqualTo("system");
    assertThatThrownBy(cfg::dbUser)
        .isInstanceOf(ConfigException.class)
        .hasMessageContaining("db.user");
  }

  @Test
  void defaultPathIsConfigToml() {
    assertThat(AppConfig.defaultPath().getFileName().toString()).isEqualTo("config.toml");
    assertThat(AppConfig.defaultPath().getParent()).isEqualTo(AppConfig.defaultDir());
  }

  @Test
  void readsTomlTables() throws Exception {
    Path f = dir.resolve("config.toml");
    Files.writeString(
        f,
        """
        # a comment
        [db]
        host = "db.example.lan"
        port = 3307
        name = "inv"
        user = "app"
        tls = "verify"

        [auth]
        mode = "external-table"
        col_username = "login"

        [update]
        enabled = false
        """);
    AppConfig cfg = AppConfig.load(f, Map.of());
    assertThat(cfg.dbHost()).isEqualTo("db.example.lan");
    assertThat(cfg.dbPort()).isEqualTo(3307);
    assertThat(cfg.dbName()).isEqualTo("inv");
    assertThat(cfg.sslMode()).isEqualTo("VERIFY_IDENTITY");
    assertThat(cfg.get("auth.mode")).contains("external-table");
    assertThat(cfg.get("auth.col_username")).contains("login");
    assertThat(cfg.getBool("update.enabled", true)).isFalse();
  }

  @Test
  void envOverridesFileBothPrefixes() throws Exception {
    Path f = dir.resolve("config.toml");
    Files.writeString(f, "[db]\nuser = \"homelabinv_app\"\npassword = \"fromfile\"\nport = 3307\n");
    AppConfig cfg = AppConfig.load(f, Map.of("HOMELABINV_DB_PASSWORD", "fromenv"));
    assertThat(cfg.dbUser()).isEqualTo("homelabinv_app");
    assertThat(cfg.dbPassword()).isEqualTo("fromenv");
    assertThat(cfg.dbPort()).isEqualTo(3307);
    AppConfig legacy = AppConfig.load(f, Map.of("HLINV_DB_PORT", "3310"));
    assertThat(legacy.dbPort()).isEqualTo(3310);
    assertThat(legacy.dbPassword()).isEqualTo("fromfile");
    assertThat(AppConfig.envName("db.migrate_user")).isEqualTo("HOMELABINV_DB_MIGRATE_USER");
  }

  @Test
  void tlsWordsAndLegacySslMode() {
    assertThat(AppConfig.ofValues(Map.of("db.tls", "disabled")).sslMode()).isEqualTo("DISABLED");
    assertThat(AppConfig.ofValues(Map.of("db.tls", "Required")).sslMode()).isEqualTo("REQUIRED");
    assertThat(AppConfig.ofValues(Map.of("db.ssl_mode", "VERIFY_CA")).sslMode())
        .isEqualTo("VERIFY_CA");
    assertThat(AppConfig.tlsWord("VERIFY_IDENTITY")).isEqualTo("verify");
    assertThat(AppConfig.tlsWord("PREFERRED")).isEqualTo("preferred");
  }

  @Test
  void rejectsBadTlsAndPort() throws Exception {
    Path f = dir.resolve("config.toml");
    Files.writeString(f, "[db]\ntls = \"sometimes\"\nport = \"abc\"\n");
    AppConfig cfg = AppConfig.load(f, Map.of());
    assertThatThrownBy(cfg::sslMode).isInstanceOf(ConfigException.class);
    assertThatThrownBy(cfg::dbPort).isInstanceOf(ConfigException.class);
  }

  @Test
  void jdbcUrlMatchesSpec() {
    AppConfig cfg = AppConfig.ofValues(Map.of("db.host", "db.example.lan", "db.tls", "required"));
    assertThat(DataSourceFactory.jdbcUrl(cfg, "homelabinv"))
        .isEqualTo(
            "jdbc:mysql://db.example.lan:3306/homelabinv?sslMode=REQUIRED&connectionTimeZone=UTC"
                + "&forceConnectionTimeZoneToSession=true&characterEncoding=UTF-8&useUnicode=true"
                + "&rewriteBatchedStatements=true&cachePrepStmts=true&useServerPrepStmts=true"
                + "&tcpKeepAlive=true&connectTimeout=5000&socketTimeout=30000");
  }

  @Test
  void saveWritesTomlMode600AndPasswordToStore() throws Exception {
    Path f = dir.resolve("sub/config.toml");
    FileSecretStore store = new FileSecretStore(dir.resolve("sub/secrets.properties"));
    Map<String, String> m = new HashMap<>();
    m.put("db.host", "db.example.lan");
    m.put("db.user", "u1");
    m.put("db.password", "p1 with \"quotes\"");
    m.put("db.port", "3306");
    m.put("auth.mode", "builtin");
    m.put("update.enabled", "true");
    m.put("ui.last_user", "carol");
    AppConfig.load(f, Map.of()).withSecretStore(store).save(m);
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(f)))
        .isEqualTo("rw-------");
    String text = Files.readString(f);
    assertThat(text)
        .contains("[db]\n")
        .contains("host = \"db.example.lan\"")
        .contains("port = 3306")
        .contains("[update]\nenabled = true")
        .doesNotContain("p1");
    assertThat(store.get("db.password")).contains("p1 with \"quotes\"");
    AppConfig again = AppConfig.load(f, Map.of()).withSecretStore(store);
    assertThat(again.dbUser()).isEqualTo("u1");
    assertThat(again.dbPassword()).isEqualTo("p1 with \"quotes\"");
    assertThat(again.get("ui.last_user")).contains("carol");
    again.save(Map.of("ui.last_user", "dave"));
    assertThat(AppConfig.load(f, Map.of()).get("db.host")).contains("db.example.lan");
  }

  @Test
  void savingAPasswordRemovesAPlainTextCopy() throws Exception {
    Path f = dir.resolve("config.toml");
    Files.writeString(f, "[db]\nuser = \"u\"\npassword = \"old\"\n");
    FileSecretStore store = new FileSecretStore(dir.resolve("secrets.properties"));
    AppConfig cfg = AppConfig.load(f, Map.of()).withSecretStore(store);
    assertThat(cfg.dbPassword()).isEqualTo("old");
    cfg.save(Map.of("db.password", "new"));
    assertThat(Files.readString(f)).doesNotContain("old").doesNotContain("password");
    assertThat(AppConfig.load(f, Map.of()).withSecretStore(store).dbPassword()).isEqualTo("new");
  }

  @Test
  void propertiesFileStillReadWhenGivenExplicitly() throws Exception {
    Path f = dir.resolve("legacy.properties");
    Files.writeString(f, "db.host=db.example.lan\ndb.user=u\ndb.password=p\n");
    AppConfig cfg = AppConfig.load(f, Map.of());
    assertThat(cfg.dbHost()).isEqualTo("db.example.lan");
    assertThat(cfg.dbPassword()).isEqualTo("p");
    cfg.save(Map.of("session.token", "t"));
    assertThat(Files.readString(f)).contains("session.token=t").contains("db.host=");
  }

  @Test
  void tomlRoundTripOfOddValues() {
    Map<String, String> m = new HashMap<>();
    m.put("a.b", "line1\nline2\t\\ \"x\"");
    m.put("a.c", "007");
    m.put("top", "1");
    m.put("auth.col.username", "user name");
    Map<String, String> back = TomlFile.parse(TomlFile.write(m, "h"));
    assertThat(back).containsAllEntriesOf(m);
  }
}
