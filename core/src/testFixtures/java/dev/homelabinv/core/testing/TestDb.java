package dev.homelabinv.core.testing;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.Migrator;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.service.Actor;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.testcontainers.mysql.MySQLContainer;

/**
 * One MySQL 8.4 container per test JVM; each {@link #fresh} call creates and migrates its own
 * database, opened as the least-privilege app account (SPEC 14.4).
 */
public final class TestDb implements AutoCloseable {
  private static MySQLContainer container;
  private static final AtomicInteger COUNTER = new AtomicInteger();

  public final Database db;
  public final String name;
  public final AppConfig cfg;
  public final Actor admin;
  public final Actor editor;
  public final Actor viewer;

  private TestDb(Database db, String name, AppConfig cfg, Actor admin, Actor editor, Actor viewer) {
    this.db = db;
    this.name = name;
    this.cfg = cfg;
    this.admin = admin;
    this.editor = editor;
    this.viewer = viewer;
  }

  public static synchronized MySQLContainer container() {
    if (container == null) {
      container =
          new MySQLContainer("mysql:8.4")
              .withDatabaseName("scratch")
              .withCommand(
                  "--innodb_ft_min_token_size=2",
                  "--default-time-zone=+01:00",
                  "--max_allowed_packet=64M");
      container.start();
      root(
          "CREATE DATABASE IF NOT EXISTS auth;"
              + " CREATE TABLE IF NOT EXISTS auth.users ("
              + " id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,"
              + " username VARCHAR(48) NOT NULL UNIQUE, password_hash VARCHAR(255) NOT NULL);"
              + "CREATE USER 'homelabinv_app'@'%' IDENTIFIED BY 'app-pw' REQUIRE SSL;"
              + "GRANT SELECT, INSERT, UPDATE, DELETE ON `hl\\_%`.* TO 'homelabinv_app'@'%';"
              + "GRANT SELECT (id, username, password_hash) ON auth.users"
              + " TO 'homelabinv_app'@'%';");
      // auth.users rows matching the app_users that fresh() creates (ids 1, 2, 3), password
      // "<name>-pw"
      for (String u : new String[] {"admin", "editor", "viewer"}) {
        root(
            "INSERT INTO auth.users (username, password_hash) VALUES ('"
                + u
                + "', '"
                + com.password4j.Password.hash(u + "-pw").withBcrypt().getResult()
                + "')");
      }
    }
    return container;
  }

  public static String rootUrl() {
    MySQLContainer c = container();
    return "jdbc:mysql://"
        + c.getHost()
        + ":"
        + c.getMappedPort(3306)
        + "/?sslMode=REQUIRED&allowMultiQueries=true";
  }

  public static void root(String sql) {
    try (Connection c = DriverManager.getConnection(rootUrl(), "root", container.getPassword());
        Statement st = c.createStatement()) {
      st.execute(sql);
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  public static AppConfig config(String database, String user, String password) {
    MySQLContainer c = container();
    return AppConfig.load(
        null,
        Map.of(
            "HLINV_DB_HOST",
            c.getHost(),
            "HLINV_DB_PORT",
            String.valueOf(c.getMappedPort(3306)),
            "HLINV_DB_NAME",
            database,
            "HLINV_DB_USER",
            user,
            "HLINV_DB_PASSWORD",
            password,
            // the fixture logins live in an external table (auth.mode = external-table)
            "HLINV_AUTH_MODE",
            "external-table",
            "HLINV_AUTH_DB",
            "auth",
            "HLINV_AUTH_TABLE",
            "users"));
  }

  /** A new, migrated database with three app users (admin, editor, viewer). */
  public static TestDb fresh(String label) {
    container();
    String name = "hl_" + label.replaceAll("[^a-z0-9]", "") + "_" + COUNTER.incrementAndGet();
    root("CREATE DATABASE `" + name + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
    Migrator.migrate(config(name, "root", container.getPassword()), name);
    AppConfig cfg = config(name, "homelabinv_app", "app-pw");
    Database db = Database.open(cfg, PoolPurpose.CLI, name);
    Actor admin = user(db, 1, "admin", Role.ADMIN);
    Actor editor = user(db, 2, "editor", Role.EDITOR);
    Actor viewer = user(db, 3, "viewer", Role.VIEWER);
    return new TestDb(db, name, cfg, admin, editor, viewer);
  }

  private static Actor user(Database db, long authId, String name, Role role) {
    UUID id = Ids.newId();
    db.jdbi()
        .useHandle(
            h ->
                h.createUpdate(
                        "INSERT INTO app_users (id, auth_user_id, username, role)"
                            + " VALUES (:id, :a, :u, :r)")
                    .bind("id", id)
                    .bind("a", authId)
                    .bind("u", name)
                    .bind("r", role.db())
                    .execute());
    return new Actor(id, name, role, Source.DESKTOP, "test-host");
  }

  /** Writes a config file for this database (for CLI tests). */
  public java.nio.file.Path configFile(java.nio.file.Path dir, String label) {
    try {
      java.nio.file.Path f = dir.resolve(name + "-" + label + ".toml");
      MySQLContainer c = container();
      java.nio.file.Files.writeString(
          f,
          "[db]\nhost = \""
              + c.getHost()
              + "\"\nport = "
              + c.getMappedPort(3306)
              + "\nname = \""
              + name
              + "\"\nuser = \"homelabinv_app\"\npassword = \"app-pw\"\ntls = \"required\"\n"
              + "\n[auth]\nmode = \"external-table\"\ndb = \"auth\"\ntable = \"users\"\n"
              + "\n[secrets]\nstore = \"file\"\n");
      return f;
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** Runs SQL as root inside this test database. */
  public void sql(String sql) {
    root("USE `" + name + "`; " + sql);
  }

  public int count(String sql) {
    return db.jdbi().withHandle(h -> h.createQuery(sql).mapTo(Integer.class).one());
  }

  @Override
  public void close() {
    db.close();
  }
}
