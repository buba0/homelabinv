package dev.homelabinv.core.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * PENDING-LABELS 8.4 / 10.2: old-style blank tags (schema 13 flags) come out of V14 with the right
 * state, one batch per old batch, print counts and a migration event each. A tag retired by a
 * reassignment (voided + reason 'retired') is retired, not voided.
 */
@Testcontainers
class PendingLabelsMigrationIT {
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
  void oldBlankTagsGetTheirStates() throws Exception {
    HikariConfig hc = new HikariConfig();
    hc.setJdbcUrl(MYSQL.getJdbcUrl() + "?connectionTimeZone=UTC");
    hc.setUsername("root");
    hc.setPassword(MYSQL.getPassword());
    try (HikariDataSource ds = new HikariDataSource(hc)) {
      Flyway.configure()
          .dataSource(ds)
          .locations("classpath:db/migration")
          .target("13")
          .load()
          .migrate();
      try (Connection c = ds.getConnection();
          Statement s = c.createStatement()) {
        s.execute(
            "INSERT INTO locations (id, name, short_code, code, type, path) VALUES"
                + " (UUID_TO_BIN('00000000-0000-0000-0000-0000000000a1'), 'Home', 'HOME', 'HOME', 'site', '/')");
        s.execute(
            "INSERT INTO items (id, asset_tag, name, category_id, location_id) VALUES"
                + " (UUID_TO_BIN('00000000-0000-0000-0000-000000000001'), 'HL-000003', 'Drill',"
                + " (SELECT id FROM categories WHERE name = 'Tool'),"
                + " UUID_TO_BIN('00000000-0000-0000-0000-0000000000a1'))");
        String b = "UUID_TO_BIN('00000000-0000-0000-0000-0000000000b1')";
        s.execute(
            "INSERT INTO tag_pool (asset_tag, batch_id, printed_at, claimed_item_id, claimed_at, voided,"
                + " voided_reason, voided_at) VALUES"
                + " ('HL-000001', "
                + b
                + ", NULL, NULL, NULL, FALSE, NULL, NULL),"
                + " ('HL-000002', "
                + b
                + ", UTC_TIMESTAMP(6), NULL, NULL, FALSE, NULL, NULL),"
                + " ('HL-000003', "
                + b
                + ", UTC_TIMESTAMP(6),"
                + " UUID_TO_BIN('00000000-0000-0000-0000-000000000001'), UTC_TIMESTAMP(6), FALSE, NULL, NULL),"
                + " ('HL-000004', "
                + b
                + ", UTC_TIMESTAMP(6), NULL, NULL, TRUE, 'damaged', UTC_TIMESTAMP(6)),"
                + " ('HL-000005', NULL, UTC_TIMESTAMP(6), NULL, NULL, TRUE, 'retired', UTC_TIMESTAMP(6))");
      }
      Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
      try (Connection c = ds.getConnection();
          Statement s = c.createStatement()) {
        Map<String, String> states = new LinkedHashMap<>();
        try (ResultSet rs =
            s.executeQuery("SELECT asset_tag, state FROM tag_pool ORDER BY asset_tag")) {
          while (rs.next()) {
            states.put(rs.getString(1), rs.getString(2));
          }
        }
        assertThat(states)
            .containsExactly(
                Map.entry("HL-000001", "reserved"),
                Map.entry("HL-000002", "pending"),
                Map.entry("HL-000003", "filled"),
                Map.entry("HL-000004", "voided"),
                Map.entry("HL-000005", "retired"));
        assertThat(
                one(
                    s,
                    "SELECT CONCAT(label_count, ' ', first_tag, ' ', last_tag, ' ', note) FROM tag_batches"))
            .isEqualTo("4 HL-000001 HL-000004 migrated");
        assertThat(one(s, "SELECT SUM(print_count) FROM tag_pool")).isEqualTo("4");
        assertThat(one(s, "SELECT COUNT(*) FROM tag_pool_events WHERE reason = 'migration'"))
            .isEqualTo("5");
        // an old client still writing only the flags keeps the state right (it is generated)
        s.execute(
            "UPDATE tag_pool SET printed_at = UTC_TIMESTAMP(6) WHERE asset_tag = 'HL-000001'");
        assertThat(one(s, "SELECT state FROM tag_pool WHERE asset_tag = 'HL-000001'"))
            .isEqualTo("pending");
      }
    }
  }

  static String one(Statement s, String sql) throws Exception {
    try (ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getString(1);
    }
  }
}
