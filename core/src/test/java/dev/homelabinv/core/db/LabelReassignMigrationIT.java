package dev.homelabinv.core.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * LABEL-REASSIGN.md 7.2 / 10.2: a schema-10 database with items, a finished print job, a pool tag
 * and a note mention comes out of V11/V12 with one open history row per item, label states from the
 * job, the pool template and note mentions by item.
 */
@Testcontainers
class LabelReassignMigrationIT {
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
  void backfillsHistoryLabelStatesPoolTemplatesAndMentions() throws Exception {
    HikariConfig hc = new HikariConfig();
    hc.setJdbcUrl(MYSQL.getJdbcUrl() + "?connectionTimeZone=UTC&allowMultiQueries=true");
    hc.setUsername("root");
    hc.setPassword(MYSQL.getPassword());
    try (HikariDataSource ds = new HikariDataSource(hc)) {
      Flyway.configure()
          .dataSource(ds)
          .locations("classpath:db/migration")
          .target("10")
          .load()
          .migrate();
      try (Connection c = ds.getConnection();
          Statement s = c.createStatement()) {
        s.execute(
            "INSERT INTO locations (id, name, short_code, code, type, path)"
                + " VALUES (UUID_TO_BIN('00000000-0000-0000-0000-0000000000a1'), 'Home', 'HOME',"
                + " 'HOME', 'site', '/')");
        String cat = "(SELECT id FROM categories WHERE name = 'Tool')";
        s.execute(
            "INSERT INTO items (id, asset_tag, name, category_id, location_id) VALUES"
                + " (UUID_TO_BIN('00000000-0000-0000-0000-000000000001'), 'HL-000001', 'Drill', "
                + cat
                + ", UUID_TO_BIN('00000000-0000-0000-0000-0000000000a1')),"
                + " (UUID_TO_BIN('00000000-0000-0000-0000-000000000002'), 'HL-000002', 'Saw', "
                + cat
                + ", UUID_TO_BIN('00000000-0000-0000-0000-0000000000a1'))");
        s.execute(
            "INSERT INTO label_jobs (id, printer_id, template_id, target_ids, copies, payload,"
                + " payload_kind, status, finished_at) SELECT UUID_TO_BIN(UUID()),"
                + " (SELECT id FROM printers LIMIT 1),"
                + " (SELECT id FROM label_templates WHERE name = 'DYMO – tag only'),"
                + " JSON_ARRAY('00000000-0000-0000-0000-000000000001', 'HL-000050'), 1, '', 'zpl',"
                + " 'printed', UTC_TIMESTAMP(6)");
        s.execute(
            "INSERT INTO tag_pool (asset_tag, batch_id) VALUES ('HL-000050', UUID_TO_BIN(UUID()))");
        s.execute(
            "INSERT INTO notes (id, item_id, body) VALUES (UUID_TO_BIN(UUID()),"
                + " UUID_TO_BIN('00000000-0000-0000-0000-000000000002'), 'Blade from #HL-1 fits')");
      }
      Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
      try (Connection c = ds.getConnection();
          Statement s = c.createStatement()) {
        assertThat(one(s, "SELECT COUNT(*) FROM asset_tag_history WHERE unassigned_at IS NULL"))
            .isEqualTo("2");
        assertThat(
                one(s, "SELECT how_assigned FROM asset_tag_history WHERE asset_tag = 'HL-000001'"))
            .isEqualTo("migration");
        assertThat(one(s, "SELECT label_state FROM items WHERE asset_tag = 'HL-000001'"))
            .isEqualTo("printed");
        assertThat(one(s, "SELECT label_state FROM items WHERE asset_tag = 'HL-000002'"))
            .isEqualTo("none");
        assertThat(
                one(
                    s,
                    "SELECT t.name FROM tag_pool p JOIN label_templates t ON t.id = p.template_id"
                        + " WHERE p.asset_tag = 'HL-000050'"))
            .isEqualTo("DYMO – tag only");
        assertThat(
                one(s, "SELECT CONCAT(BIN_TO_UUID(item_id), ' ', code_at_save) FROM note_mentions"))
            .isEqualTo("00000000-0000-0000-0000-000000000001 HL-000001");
        assertThat(one(s, "SELECT COUNT(*) FROM saved_views WHERE name = 'Needs a label'"))
            .isEqualTo("1");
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
