package dev.homelabinv.core.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.password4j.Password;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.Migrator;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.error.AuthException;
import dev.homelabinv.core.error.AuthException.Reason;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.HistoryDao;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.UserService;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * SPEC 16.3 "Auth": an auth schema created in the test, bcrypt and Argon2 rows; login success,
 * wrong password, lockout after 5, inactive user, first-user-becomes-admin. Runs as the
 * least-privilege homelabinv_app account from SPEC 14.4.
 */
@Testcontainers
class AuthIT {
  @Container
  static final MySQLContainer MYSQL =
      new MySQLContainer("mysql:8.4")
          .withDatabaseName("scratch")
          // like a remote server: server not in UTC (CET there), so session time zone handling
          // matters
          .withCommand("--innodb_ft_min_token_size=2", "--default-time-zone=+01:00");

  static Database db;
  static AuthService auth;
  static SessionService sessions;
  static UserService users;

  static String rootUrl() {
    return "jdbc:mysql://"
        + MYSQL.getHost()
        + ":"
        + MYSQL.getMappedPort(3306)
        + "/?sslMode=REQUIRED&allowMultiQueries=true";
  }

  static void root(String sql) throws Exception {
    try (Connection c = DriverManager.getConnection(rootUrl(), "root", MYSQL.getPassword());
        Statement st = c.createStatement()) {
      st.execute(sql);
    }
  }

  static void addAuthUser(String name, String hash) throws Exception {
    try (Connection c = DriverManager.getConnection(rootUrl(), "root", MYSQL.getPassword());
        PreparedStatement ps =
            c.prepareStatement("INSERT INTO auth.users (username, password_hash) VALUES (?, ?)")) {
      ps.setString(1, name);
      ps.setString(2, hash);
      ps.executeUpdate();
    }
  }

  static AppConfig cfg(String user, String pw) {
    return AppConfig.load(
        null,
        Map.of(
            "HLINV_DB_HOST",
            MYSQL.getHost(),
            "HLINV_DB_PORT",
            String.valueOf(MYSQL.getMappedPort(3306)),
            "HLINV_DB_USER",
            user,
            "HLINV_DB_PASSWORD",
            pw));
  }

  @BeforeAll
  static void setUp() throws Exception {
    root(
        "CREATE DATABASE auth; CREATE TABLE auth.users ("
            + " id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,"
            + " username VARCHAR(48) COLLATE utf8mb4_unicode_ci NOT NULL UNIQUE,"
            + " password_hash VARCHAR(255) NOT NULL,"
            + " created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP);"
            + "CREATE DATABASE homelabinv;"
            + "CREATE USER 'homelabinv_app'@'%' IDENTIFIED BY 'app-pw' REQUIRE SSL;"
            + "GRANT SELECT, INSERT, UPDATE, DELETE ON homelabinv.* TO 'homelabinv_app'@'%';"
            + "GRANT SELECT (id, username, password_hash) ON auth.users TO 'homelabinv_app'@'%';");
    Migrator.migrate(cfg("root", MYSQL.getPassword()));
    addAuthUser("marek", HashVerifierTest.BCRYPT_2Y); // "correct horse ąę", PHP $2y$
    addAuthUser("anna", HashVerifierTest.ARGON2ID); // "pw-argon"
    addAuthUser("piotr", Password.hash("piotr-pw").withBcrypt().getResult());
    addAuthUser("lock", Password.hash("lock-pw").withBcrypt().getResult());
    addAuthUser("plain", "plain-text-pw"); // must never log in
    db = Database.open(cfg("homelabinv_app", "app-pw"), PoolPurpose.CLI);
    auth =
        new AuthService(
            db,
            AuthConfig.external(
                "auth", "users", "username", "password_hash", "id", java.util.Optional.empty()));
    sessions = new SessionService(db, auth);
    users = new UserService(db, auth);
  }

  @AfterAll
  static void tearDown() {
    db.close();
  }

  @BeforeEach
  void resetAppData() throws Exception {
    root(
        "DELETE FROM homelabinv.user_sessions; DELETE FROM homelabinv.app_users;"
            + " DELETE FROM homelabinv.login_attempts; DELETE FROM homelabinv.history_events;"
            + " UPDATE homelabinv.settings SET value = CAST('true' AS JSON)"
            + " WHERE setting_key = 'auth.auto_create'");
  }

  AppUser login(String u, String p) {
    return auth.login(u, p, "test-host", Source.CLI);
  }

  @Test
  void firstLoginBecomesAdminThenViewers() {
    AppUser first = login("marek", "correct horse ąę");
    assertThat(first.role()).isEqualTo(Role.ADMIN);
    assertThat(first.lastLoginAt()).isNotNull();
    AppUser second = login("anna", "pw-argon");
    assertThat(second.role()).isEqualTo(Role.VIEWER);
    // second login reuses the row
    assertThat(login("marek", "correct horse ąę").id()).isEqualTo(first.id());
    int created =
        db.jdbi().withExtension(HistoryDao.class, d -> d.countFor("app_user", first.id()));
    assertThat(created).isEqualTo(1);
    // DATETIME defaults are written in the UTC session zone even though the server is +01:00
    java.time.Instant at =
        db.jdbi()
            .withHandle(
                h ->
                    h.createQuery("SELECT occurred_at FROM history_events WHERE entity_id = :id")
                        .bind("id", first.id())
                        .mapTo(java.time.Instant.class)
                        .one());
    assertThat(java.time.Duration.between(at, java.time.Instant.now()).abs())
        .isLessThan(java.time.Duration.ofMinutes(2));
    assertThat(java.time.Duration.between(first.lastLoginAt(), java.time.Instant.now()).abs())
        .isLessThan(java.time.Duration.ofMinutes(2));
  }

  @Test
  void wrongPasswordAndUnknownUserLookTheSame() {
    login("marek", "correct horse ąę");
    assertThatThrownBy(() -> login("marek", "nope"))
        .isInstanceOf(AuthException.class)
        .hasMessage(AuthService.BAD_LOGIN);
    assertThatThrownBy(() -> login("nobody", "nope"))
        .isInstanceOf(AuthException.class)
        .hasMessage(AuthService.BAD_LOGIN);
    assertThatThrownBy(() -> login("plain", "plain-text-pw"))
        .isInstanceOf(AuthException.class)
        .hasMessage(AuthService.BAD_LOGIN);
    assertThatThrownBy(() -> login("marek", ""))
        .isInstanceOf(AuthException.class)
        .hasMessage(AuthService.BAD_LOGIN);
  }

  @Test
  void lockoutAfterFiveFailuresAndExpiry() throws Exception {
    for (int i = 0; i < 5; i++) {
      assertThatThrownBy(() -> login("lock", "bad"))
          .extracting(e -> ((AuthException) e).reason())
          .isEqualTo(Reason.INVALID_CREDENTIALS);
    }
    // even the right password is refused while locked
    assertThatThrownBy(() -> login("lock", "lock-pw"))
        .extracting(e -> ((AuthException) e).reason())
        .isEqualTo(Reason.LOCKED_OUT);
    // other names are not affected
    login("piotr", "piotr-pw");
    // 6 minutes later the lock is over
    root("UPDATE homelabinv.login_attempts SET at = at - INTERVAL 6 MINUTE WHERE username='lock'");
    assertThat(login("lock", "lock-pw").username()).isEqualTo("lock");
  }

  @Test
  void failuresOlderThanTenMinutesDontCount() throws Exception {
    for (int i = 0; i < 4; i++) {
      assertThatThrownBy(() -> login("lock", "bad")).isInstanceOf(AuthException.class);
    }
    root("UPDATE homelabinv.login_attempts SET at = at - INTERVAL 11 MINUTE WHERE username='lock'");
    for (int i = 0; i < 4; i++) {
      assertThatThrownBy(() -> login("lock", "bad")).isInstanceOf(AuthException.class);
    }
    assertThat(login("lock", "lock-pw").username()).isEqualTo("lock");
  }

  @Test
  void inactiveUserIsRefused() {
    AppUser admin = login("marek", "correct horse ąę");
    login("anna", "pw-argon");
    Actor a = Actor.of(admin, Source.CLI);
    users.setActive(a, "anna", false);
    assertThatThrownBy(() -> login("anna", "pw-argon"))
        .isInstanceOf(AuthException.class)
        .hasMessage(AuthService.DISABLED);
    // changing only the role keeps her blocked
    AppUser still = users.setRole(a, "anna", Role.EDITOR);
    assertThat(still.active()).isFalse();
    assertThat(still.role()).isEqualTo(Role.EDITOR);
    assertThatThrownBy(() -> login("anna", "pw-argon"))
        .isInstanceOf(AuthException.class)
        .hasMessage(AuthService.DISABLED);
    users.grant(a, "anna", Role.EDITOR); // grant re-enables
    assertThat(login("anna", "pw-argon").role()).isEqualTo(Role.EDITOR);
  }

  @Test
  void noAutoCreateMeansAskAnAdmin() throws Exception {
    AppUser admin = login("marek", "correct horse ąę");
    root(
        "UPDATE homelabinv.settings SET value = CAST('false' AS JSON)"
            + " WHERE setting_key = 'auth.auto_create'");
    assertThatThrownBy(() -> login("piotr", "piotr-pw"))
        .extracting(e -> ((AuthException) e).reason())
        .isEqualTo(Reason.NO_ACCESS);
    users.grant(Actor.of(admin, Source.CLI), "piotr", Role.EDITOR);
    assertThat(login("piotr", "piotr-pw").role()).isEqualTo(Role.EDITOR);
  }

  @Test
  void viewerCantSaveAndLastAdminIsProtected() {
    AppUser admin = login("marek", "correct horse ąę");
    AppUser viewer = login("anna", "pw-argon");
    Actor v = Actor.of(viewer, Source.CLI);
    assertThatThrownBy(() -> users.grant(v, "anna", Role.ADMIN))
        .isInstanceOf(PermissionDeniedException.class);
    assertThatThrownBy(() -> users.list(v)).isInstanceOf(PermissionDeniedException.class);
    Actor a = Actor.of(admin, Source.CLI);
    assertThatThrownBy(() -> users.grant(a, "marek", Role.VIEWER))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("last_admin");
    assertThat(users.list(a)).extracting(AppUser::username).containsExactly("anna", "marek");
  }

  @Test
  void sessionsRememberAndExpireWithAccess() throws Exception {
    AppUser admin = login("marek", "correct horse ąę");
    AppUser piotr = login("piotr", "piotr-pw");
    String token = sessions.create(piotr, "test-host");
    assertThat(token).hasSizeGreaterThanOrEqualTo(43);
    assertThat(sessions.resume(token).id()).isEqualTo(piotr.id());
    // disabled in HomelabInv -> session dies
    users.setActive(Actor.of(admin, Source.CLI), "piotr", false);
    assertThatThrownBy(() -> sessions.resume(token))
        .extracting(e -> ((AuthException) e).reason())
        .isEqualTo(Reason.SESSION_INVALID);
    // deleted from auth.users -> session dies
    String t2 = sessions.create(admin, "test-host");
    assertThat(sessions.resume(t2).username()).isEqualTo("marek");
    root("UPDATE auth.users SET username = 'marek2' WHERE username = 'marek'");
    assertThat(sessions.resume(t2).username()).isEqualTo("marek"); // rename is fine
    root("DELETE FROM auth.users WHERE username = 'marek2'");
    assertThatThrownBy(() -> sessions.resume(t2)).isInstanceOf(AuthException.class);
    root(
        "INSERT INTO auth.users (username, password_hash) VALUES ('marek', '"
            + HashVerifierTest.BCRYPT_2Y.replace("$", "\\$")
            + "')");
    assertThatThrownBy(() -> sessions.resume("not-a-token")).isInstanceOf(AuthException.class);
    sessions.revoke(token);
  }

  @Test
  void appAccountCannotWriteAuthUsers() {
    assertThatThrownBy(
            () ->
                db.jdbi()
                    .useHandle(
                        h -> h.execute("UPDATE auth.users SET password_hash = 'x' WHERE id = 1")))
        .hasMessageContaining("denied");
  }
}
