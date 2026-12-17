package dev.homelabinv.core.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.homelabinv.core.domain.LocationType;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * V13: a schema-12 location tree comes through unchanged (every row kind NULL, same types), the
 * type ENUM is untouched (schema-12 clients keep reading every row) and min_client_schema stays.
 */
@Testcontainers
class LocationStreetsMigrationIT {
  @Container
  static final MySQLContainer MYSQL =
      new MySQLContainer("mysql:8.4")
          .withDatabaseName("homelabinv")
          .withCommand(
              "--innodb_ft_min_token_size=2",
              "--character-set-server=utf8mb4",
              "--collation-server=utf8mb4_0900_ai_ci",
              "--default-time-zone=+00:00");

  @Test
  void expandOnlyKeepsExistingTree() throws Exception {
    HikariConfig hc = new HikariConfig();
    hc.setJdbcUrl(MYSQL.getJdbcUrl() + "?connectionTimeZone=UTC&allowMultiQueries=true");
    hc.setUsername("root");
    hc.setPassword(MYSQL.getPassword());
    try (HikariDataSource ds = new HikariDataSource(hc)) {
      Flyway.configure()
          .dataSource(ds)
          .locations("classpath:db/migration")
          .target("12")
          .load()
          .migrate();
      String typeEnumBefore;
      String minClientBefore;
      try (Connection c = ds.getConnection();
          Statement s = c.createStatement()) {
        s.execute(
            "INSERT INTO locations (id, name, short_code, code, type, parent_id, path, depth,"
                + " address) VALUES"
                + " (UUID_TO_BIN('00000000-0000-0000-0000-0000000000a1'), 'Home', 'HOME', 'HOME',"
                + " 'site', NULL, '/000000000000000000000000000000a1/', 0, 'Elm 10A'),"
                + " (UUID_TO_BIN('00000000-0000-0000-0000-0000000000a2'), 'Garage', 'GAR',"
                + " 'HOME-GAR', 'building', UUID_TO_BIN('00000000-0000-0000-0000-0000000000a1'),"
                + " '/000000000000000000000000000000a1/000000000000000000000000000000a2/', 1, NULL)");
        typeEnumBefore = columnType(s, "type");
        minClientBefore =
            one(
                s,
                "SELECT CAST(value AS CHAR) FROM settings"
                    + " WHERE setting_key = 'schema.min_client_schema'");
      }
      Flyway.configure()
          .dataSource(ds)
          .locations("classpath:db/migration")
          .target("13")
          .load()
          .migrate();
      try (Connection c = ds.getConnection();
          Statement s = c.createStatement()) {
        assertThat(one(s, "SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history"))
            .isEqualTo("13");
        assertThat(Schema.EXPECTED_VERSION).isGreaterThanOrEqualTo(13);
        assertThat(columnType(s, "type")).isEqualTo(typeEnumBefore);
        assertThat(columnType(s, "kind")).isEqualTo("enum('street')");
        assertThat(
                one(
                    s,
                    "SELECT IS_NULLABLE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA ="
                        + " DATABASE() AND TABLE_NAME = 'locations' AND COLUMN_NAME = 'kind'"))
            .isEqualTo("YES");
        assertThat(one(s, "SELECT COUNT(*) FROM locations WHERE kind IS NOT NULL")).isEqualTo("0");
        assertThat(one(s, "SELECT GROUP_CONCAT(type ORDER BY code) FROM locations"))
            .isEqualTo("site,building");
        assertThat(one(s, "SELECT address FROM locations WHERE code = 'HOME'"))
            .isEqualTo("Elm 10A");
        assertThat(
                one(
                    s,
                    "SELECT CAST(value AS CHAR) FROM settings"
                        + " WHERE setting_key = 'schema.min_client_schema'"))
            .isEqualTo(minClientBefore);
        // a schema-12 client's INSERT (no kind column) still works and reads as a plain site
        s.execute(
            "INSERT INTO locations (id, name, short_code, code, type, path)"
                + " VALUES (UUID_TO_BIN(UUID()), 'Office', 'OFC', 'OFC', 'site', '/x/')");
        try (ResultSet rs = s.executeQuery("SELECT type, kind FROM locations WHERE code = 'OFC'")) {
          rs.next();
          assertThat(LocationType.fromColumns(rs.getString(1), rs.getString(2)))
              .isEqualTo(LocationType.SITE);
        }
        // what a street looks like to a schema-12 client: a plain 'site' it can map
        s.execute(
            "INSERT INTO locations (id, name, short_code, code, type, kind, path)"
                + " VALUES (UUID_TO_BIN(UUID()), 'Elm', 'ELM', 'ELM', 'site', 'street',"
                + " '/y/')");
        try (ResultSet rs = s.executeQuery("SELECT type, kind FROM locations WHERE code = 'ELM'")) {
          rs.next();
          assertThat(rs.getString(1)).isEqualTo("site");
          assertThat(LocationType.fromColumns(rs.getString(1), rs.getString(2)))
              .isEqualTo(LocationType.STREET);
        }
      }
    }
  }

  private static String columnType(Statement s, String col) throws Exception {
    return one(
        s,
        "SELECT COLUMN_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE()"
            + " AND TABLE_NAME = 'locations' AND COLUMN_NAME = '"
            + col
            + "'");
  }

  private static String one(Statement s, String sql) throws Exception {
    try (ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getString(1);
    }
  }
}
