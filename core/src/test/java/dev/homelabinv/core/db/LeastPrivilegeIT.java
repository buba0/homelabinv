package dev.homelabinv.core.db;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * Runs migrate and status with the exact MySQL accounts and grants from SPEC 14.4, so the grants
 * are exercised before they reach production.
 */
@Testcontainers
class LeastPrivilegeIT {
  @Container
  static final MySQLContainer MYSQL =
      new MySQLContainer("mysql:8.4")
          .withDatabaseName("scratch")
          .withCommand("--innodb_ft_min_token_size=2", "--default-time-zone=SYSTEM");

  @BeforeAll
  static void createAccounts() throws Exception {
    String url =
        "jdbc:mysql://"
            + MYSQL.getHost()
            + ":"
            + MYSQL.getMappedPort(3306)
            + "/?sslMode=REQUIRED&allowMultiQueries=true";
    try (Connection c = DriverManager.getConnection(url, "root", MYSQL.getPassword());
        Statement st = c.createStatement()) {
      // auth.users as it is on db.example.lan (SPEC 14.1)
      st.execute(
          "CREATE DATABASE auth; CREATE TABLE auth.users ("
              + " id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,"
              + " username VARCHAR(48) NOT NULL UNIQUE, password_hash VARCHAR(255) NOT NULL,"
              + " created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)");
      // SPEC 14.4, with '%' instead of the LAN pattern
      st.execute(
          "CREATE DATABASE homelabinv CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"
              + "CREATE USER 'homelabinv_app'@'%' IDENTIFIED BY 'app-pw' REQUIRE SSL;"
              + "GRANT SELECT, INSERT, UPDATE, DELETE ON homelabinv.* TO 'homelabinv_app'@'%';"
              + "GRANT SELECT (id, username, password_hash) ON auth.users TO 'homelabinv_app'@'%';"
              + "CREATE USER 'homelabinv_migrate'@'%' IDENTIFIED BY 'migrate-pw' REQUIRE SSL;"
              + "GRANT ALL PRIVILEGES ON homelabinv.* TO 'homelabinv_migrate'@'%';");
    }
  }

  static AppConfig config(boolean withMigrate) {
    Map<String, String> env = new HashMap<>();
    env.put("HLINV_DB_HOST", MYSQL.getHost());
    env.put("HLINV_DB_PORT", String.valueOf(MYSQL.getMappedPort(3306)));
    env.put("HLINV_DB_USER", "homelabinv_app");
    env.put("HLINV_DB_PASSWORD", "app-pw");
    if (withMigrate) {
      env.put("HLINV_DB_MIGRATE_USER", "homelabinv_migrate");
      env.put("HLINV_DB_MIGRATE_PASSWORD", "migrate-pw");
    }
    return AppConfig.load(null, env);
  }

  @Test
  void migrateAsMigrateAccountThenStatusAsAppAccount() {
    Migrator.Result r = Migrator.migrate(config(true));
    assertThat(r.account()).isEqualTo("homelabinv_migrate");
    assertThat(r.toVersion()).isEqualTo(String.valueOf(Schema.EXPECTED_VERSION));

    try (Database d = Database.open(config(false), PoolPurpose.CLI)) {
      DbStatus s = new DbStatusService(d).status();
      assertThat(s.schema().kind()).isEqualTo(SchemaState.Kind.CURRENT);
      assertThat(s.tlsCipher()).isNotBlank();
      assertThat(s.rowCounts()).containsEntry("categories", 28L);
      // the column-level grant is enough to read the login columns
      int n =
          d.jdbi()
              .withHandle(
                  h ->
                      h.createQuery("SELECT COUNT(*) FROM auth.users WHERE username = 'x'")
                          .mapTo(Integer.class)
                          .one());
      assertThat(n).isZero();
    }
  }
}
