package dev.homelabinv.core.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.DataSourceFactory;
import dev.homelabinv.core.config.PoolPurpose;
import java.util.Map;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/** Migrations apply cleanly on MySQL 8.4 and the seed data is there (SPEC 16.3, phase 0). */
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MigrationIT {
  @Container
  static final MySQLContainer MYSQL =
      new MySQLContainer("mysql:8.4")
          .withDatabaseName("homelabinv")
          .withCommand(
              "--innodb_ft_min_token_size=2",
              "--character-set-server=utf8mb4",
              "--collation-server=utf8mb4_0900_ai_ci",
              "--default-time-zone=+00:00");

  static AppConfig config() {
    return AppConfig.load(
        null,
        Map.of(
            "HLINV_DB_HOST",
            MYSQL.getHost(),
            "HLINV_DB_PORT",
            String.valueOf(MYSQL.getMappedPort(3306)),
            "HLINV_DB_NAME",
            "homelabinv",
            "HLINV_DB_USER",
            "root",
            "HLINV_DB_PASSWORD",
            MYSQL.getPassword(),
            "HLINV_DB_SSL_MODE",
            "REQUIRED"));
  }

  /** Version numbers may have gaps (V17 is reserved for a parallel branch). */
  static int migrationCount() {
    try (var files =
        java.util.stream.Stream.concat(
            java.nio.file.Files.list(java.nio.file.Path.of("src/main/resources/db/migration")),
            java.nio.file.Files.list(java.nio.file.Path.of("src/main/java/db/migration")))) {
      return (int)
          files.filter(f -> f.getFileName().toString().matches("V\\d+__\\w+\\.(sql|java)")).count();
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  @Test
  @Order(1)
  void emptyDatabaseReportsEmpty() {
    try (Database d = Database.open(config(), PoolPurpose.CLI)) {
      assertThat(new DbStatusService(d).schemaState().kind()).isEqualTo(SchemaState.Kind.EMPTY);
    }
  }

  @Test
  @Order(2)
  void migrateAppliesAllMigrations() {
    Migrator.Result r = Migrator.migrate(config());
    assertThat(r.fromVersion()).isEqualTo("none");
    assertThat(r.toVersion()).isEqualTo(String.valueOf(Schema.EXPECTED_VERSION));
    assertThat(r.applied())
        .startsWith("V1 init", "V2 seed", "V3 self update", "V4 category fields")
        .hasSize(migrationCount())
        .last()
        .isEqualTo("V" + Schema.EXPECTED_VERSION + " builtin users");
  }

  @Test
  @Order(3)
  void statusShowsCurrentSchemaAndSeedCounts() {
    try (Database d = Database.open(config(), PoolPurpose.CLI)) {
      DbStatus s = new DbStatusService(d).status();
      assertThat(s.schema().current()).isEqualTo(Schema.EXPECTED_VERSION);
      assertThat(s.schema().kind()).isEqualTo(SchemaState.Kind.CURRENT);
      assertThat(s.mysqlVersion()).startsWith("8.4");
      assertThat(s.tlsCipher()).isNotBlank();
      assertThat(s.ftMinTokenSize()).isEqualTo(2);
      assertThat(s.rowCounts())
          .containsEntry("categories", 28L)
          .containsEntry("label_templates", 14L)
          .containsEntry("printers", 3L)
          .containsEntry("items", 0L);
    }
  }

  @Test
  @Order(4)
  void secondMigrateIsNoOp() {
    Migrator.Result r = Migrator.migrate(config());
    assertThat(r.applied()).isEmpty();
    assertThat(r.toVersion()).isEqualTo(String.valueOf(Schema.EXPECTED_VERSION));
  }

  @Test
  @Order(5)
  void seedDataIsConsistent() {
    try (HikariDataSource ds = DataSourceFactory.create(config(), PoolPurpose.CLI);
        Database d = new Database(ds, "x", 0, "homelabinv")) {
      var jdbi = d.jdbi();
      // every category points at existing DYMO and Zebra templates of the right family
      int bad =
          jdbi.withHandle(
              h ->
                  h.createQuery(
                          "SELECT COUNT(*) FROM categories c"
                              + " LEFT JOIN label_templates td ON td.id = c.default_template_dymo_id"
                              + " LEFT JOIN label_templates tz ON tz.id = c.default_template_zebra_id"
                              + " WHERE td.printer_family <> 'dymo_d1' OR tz.printer_family <> 'zebra'"
                              + " OR td.id IS NULL OR tz.id IS NULL")
                      .mapTo(Integer.class)
                      .one());
      assertThat(bad).isZero();
      int hddFields =
          jdbi.withHandle(
              h ->
                  h.createQuery(
                          "SELECT COUNT(*) FROM custom_field_defs f JOIN categories c"
                              + " ON c.id = f.category_id WHERE c.name = 'Hard drive (HDD)'")
                      .mapTo(Integer.class)
                      .one());
      assertThat(hddFields).isEqualTo(9);
      String prefix =
          jdbi.withHandle(
              h ->
                  h.createQuery("SELECT value->>'$' FROM settings WHERE setting_key = 'tag.prefix'")
                      .mapTo(String.class)
                      .one());
      assertThat(prefix).isEqualTo("HL");
      // the generated column + unique index allow only one open loan per item (SPEC 3)
      int openLoanIndex =
          jdbi.withHandle(
              h ->
                  h.createQuery(
                          "SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics"
                              + " WHERE table_schema = 'homelabinv' AND table_name = 'loans'"
                              + " AND index_name = 'uq_one_open_loan'")
                      .mapTo(Integer.class)
                      .one());
      assertThat(openLoanIndex).isEqualTo(1);
    }
  }
}
