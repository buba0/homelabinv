package dev.homelabinv.core.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.homelabinv.core.testing.TestDb;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/**
 * RELEASE-PREP 4.3 / 5.5: the public schema applies cleanly to an empty database and to an existing
 * one at the previous release's schema (16), keeping its data; V18 is expand-only.
 */
class BuiltinUsersMigrationIT {
  static HikariDataSource root(String db) {
    var c = TestDb.container();
    HikariConfig hc = new HikariConfig();
    hc.setJdbcUrl(
        "jdbc:mysql://"
            + c.getHost()
            + ":"
            + c.getMappedPort(3306)
            + "/"
            + db
            + "?sslMode=REQUIRED&connectionTimeZone=UTC");
    hc.setUsername("root");
    hc.setPassword(c.getPassword());
    return new HikariDataSource(hc);
  }

  static Flyway flyway(HikariDataSource ds, String target) {
    var f = Flyway.configure().dataSource(ds).locations("classpath:db/migration");
    return (target == null ? f : f.target(target)).load();
  }

  @Test
  void emptyDatabaseGetsTheWholeSchema() throws Exception {
    TestDb.root("CREATE DATABASE hl_upg_empty");
    try (HikariDataSource ds = root("hl_upg_empty")) {
      Migrator.Result r = Migrator.migrate(ds, "root");
      assertThat(r.fromVersion()).isEqualTo("none");
      assertThat(r.toVersion()).isEqualTo(String.valueOf(Schema.EXPECTED_VERSION));
      try (Connection c = ds.getConnection();
          Statement s = c.createStatement()) {
        assertThat(count(s, "SELECT COUNT(*) FROM local_users")).isZero();
        assertThat(
                count(
                    s,
                    "SELECT AUTO_INCREMENT FROM information_schema.tables"
                        + " WHERE table_schema = 'hl_upg_empty' AND table_name = 'local_users'"))
            .isGreaterThanOrEqualTo(1_000_000_000_000L);
      }
    }
  }

  @Test
  void existingSchema16DatabaseKeepsItsDataAndUsers() throws Exception {
    TestDb.root("CREATE DATABASE hl_upg_16");
    try (HikariDataSource ds = root("hl_upg_16")) {
      flyway(ds, "16").migrate();
      try (Connection c = ds.getConnection();
          Statement s = c.createStatement()) {
        s.execute(
            "INSERT INTO app_users (id, auth_user_id, username, role) VALUES"
                + " (UUID_TO_BIN('00000000-0000-0000-0000-0000000000c1'), 7, 'carol', 'admin')");
        s.execute(
            "INSERT INTO locations (id, name, short_code, code, type, path) VALUES"
                + " (UUID_TO_BIN('00000000-0000-0000-0000-0000000000a1'), 'Lab', 'LAB', 'LAB',"
                + " 'site', '/')");
        s.execute(
            "INSERT INTO items (id, asset_tag, name, category_id, location_id) VALUES"
                + " (UUID_TO_BIN('00000000-0000-0000-0000-000000000001'), 'HL-000001', 'Switch',"
                + " (SELECT id FROM categories WHERE name = 'Network switch'),"
                + " UUID_TO_BIN('00000000-0000-0000-0000-0000000000a1'))");
      }
      Migrator.Result r = Migrator.migrate(ds, "root");
      assertThat(r.fromVersion()).isEqualTo("16");
      assertThat(r.applied()).containsExactly("V17 view last used", "V18 builtin users");
      assertThat(flyway(ds, null).validateWithResult().validationSuccessful).isTrue();
      try (Connection c = ds.getConnection();
          Statement s = c.createStatement()) {
        try (ResultSet rs =
            s.executeQuery("SELECT auth_source, role FROM app_users WHERE username = 'carol'")) {
          assertThat(rs.next()).isTrue();
          assertThat(rs.getString(1)).isEqualTo("external");
          assertThat(rs.getString(2)).isEqualTo("admin");
        }
        assertThat(count(s, "SELECT COUNT(*) FROM items WHERE asset_tag = 'HL-000001'"))
            .isEqualTo(1);
        assertThat(
                count(
                    s, "SELECT value->>'$' = 'HL' FROM settings WHERE setting_key = 'tag.prefix'"))
            .isEqualTo(1);
      }
      assertThat(Migrator.migrate(ds, "root").applied()).isEmpty();
    }
  }

  static long count(Statement s, String sql) throws Exception {
    try (ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }
}
