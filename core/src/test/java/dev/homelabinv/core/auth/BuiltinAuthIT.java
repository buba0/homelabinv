package dev.homelabinv.core.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.password4j.Password;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.error.AuthException;
import dev.homelabinv.core.error.AuthException.Reason;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.UserService;
import dev.homelabinv.core.testing.TestDb;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * RELEASE-PREP 4.2: built-in logins (local_users, V18) and an external users table with names from
 * the config. Runs as the least-privilege app account.
 */
class BuiltinAuthIT {
  TestDb t;
  AuthService auth;
  UserService users;

  @BeforeEach
  void setUp() {
    t = TestDb.fresh("builtin");
    t.sql("DELETE FROM history_events; DELETE FROM app_users;"); // no fixture users: a new install
    auth = new AuthService(t.db, AuthConfig.builtin(t.name));
    users = new UserService(t.db, auth);
  }

  @AfterEach
  void tearDown() {
    t.close();
  }

  AppUser login(String u, String p) {
    return auth.login(u, p, "test-host", Source.DESKTOP);
  }

  @Test
  void wizardCreatesTheFirstAdminOnlyOnce() {
    assertThat(UserService.hasAdmin(t.db, auth.config())).isFalse();
    AppUser alice = UserService.createFirstAdmin(auth, "alice", "alice-password");
    assertThat(alice.role()).isEqualTo(Role.ADMIN);
    assertThat(UserService.hasAdmin(t.db, auth.config())).isTrue();
    assertThat(t.count("SELECT COUNT(*) FROM app_users WHERE auth_source = 'builtin'"))
        .isEqualTo(1);
    assertThat(t.count("SELECT COUNT(*) FROM local_users WHERE password_hash LIKE '$2b$12$%'"))
        .isEqualTo(1);
    assertThatThrownBy(() -> UserService.createFirstAdmin(auth, "mallory", "mallory-pw"))
        .isInstanceOf(ConflictException.class);
    assertThat(login("alice", "alice-password").role()).isEqualTo(Role.ADMIN);
    assertThatThrownBy(() -> login("alice", "wrong-password"))
        .isInstanceOf(AuthException.class)
        .hasFieldOrPropertyWithValue("reason", Reason.INVALID_CREDENTIALS);
  }

  @Test
  void aLoginWithoutAnAppUserNeverBecomesAdmin() {
    t.sql(
        "INSERT INTO local_users (username, password_hash) VALUES ('bob', '"
            + Password.hash("bob-password").withBcrypt().getResult()
            + "')");
    assertThatThrownBy(() -> login("bob", "bob-password"))
        .isInstanceOf(AuthException.class)
        .hasFieldOrPropertyWithValue("reason", Reason.NO_ACCESS);
    assertThat(t.count("SELECT COUNT(*) FROM app_users")).isZero();
  }

  @Test
  void adminAddsUsersWithRolesAndPasswords() {
    Actor alice =
        Actor.of(UserService.createFirstAdmin(auth, "alice", "alice-password"), Source.DESKTOP);
    AppUser bob = users.addLocal(alice, "bob", "bob-password", Role.EDITOR);
    assertThat(bob.role()).isEqualTo(Role.EDITOR);
    assertThat(login("bob", "bob-password").role()).isEqualTo(Role.EDITOR);
    Actor bobActor = Actor.of(bob, Source.DESKTOP);
    assertThatThrownBy(() -> users.addLocal(bobActor, "carol", "carol-password", Role.ADMIN))
        .isInstanceOf(PermissionDeniedException.class);
    assertThatThrownBy(() -> users.addLocal(alice, "BOB", "another-pw", Role.VIEWER))
        .isInstanceOf(ConflictException.class);
    assertThatThrownBy(() -> users.addLocal(alice, "carol", "short", Role.VIEWER))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> users.addLocal(alice, "two words", "long-enough", Role.VIEWER))
        .isInstanceOf(ValidationException.class);

    // own password: allowed; someone else's: admin only
    users.setPassword(bobActor, "bob", "new-bob-password");
    assertThat(login("bob", "new-bob-password").username()).isEqualTo("bob");
    assertThatThrownBy(() -> users.setPassword(bobActor, "alice", "hijacked-pw"))
        .isInstanceOf(PermissionDeniedException.class);
    users.setPassword(alice, "bob", "reset-by-admin");
    assertThat(login("bob", "reset-by-admin").username()).isEqualTo("bob");

    // roles and disabling work as for external logins
    users.setRole(alice, "bob", Role.VIEWER);
    assertThat(login("bob", "reset-by-admin").role()).isEqualTo(Role.VIEWER);
    users.setActive(alice, "bob", false);
    assertThatThrownBy(() -> login("bob", "reset-by-admin"))
        .isInstanceOf(AuthException.class)
        .hasFieldOrPropertyWithValue("reason", Reason.ACCESS_DISABLED);
  }

  /** Security review: an unknown name takes about as long as a wrong password. */
  @Test
  void unknownUserTakesAsLongAsAWrongPassword() {
    UserService.createFirstAdmin(auth, "alice", "alice-password");
    for (int i = 0; i < 2; i++) { // warm up; also keeps both names under the lockout limit
      tryLogin("alice", "wrong-" + i);
      tryLogin("nobody", "wrong-" + i);
    }
    long known = timeLogin("alice", "wrong-x");
    long unknown = timeLogin("nobody", "wrong-x");
    assertThat(unknown).as("unknown %d ns vs known %d ns", unknown, known).isGreaterThan(known / 2);
  }

  long timeLogin(String u, String p) {
    long t0 = System.nanoTime();
    tryLogin(u, p);
    return System.nanoTime() - t0;
  }

  void tryLogin(String u, String p) {
    try {
      login(u, p);
    } catch (AuthException e) {
      // expected
    }
  }

  @Test
  void phpStyle2yHashesAreAccepted() {
    Actor alice =
        Actor.of(UserService.createFirstAdmin(auth, "alice", "alice-password"), Source.DESKTOP);
    users.addLocal(alice, "dave", "placeholder-pw", Role.VIEWER);
    t.sql(
        "UPDATE local_users SET password_hash = '"
            + HashVerifierTest.BCRYPT_2Y
            + "' WHERE username = 'dave'");
    assertThat(login("dave", "correct horse ąę").username()).isEqualTo("dave");
  }

  @Test
  void sessionsDontCarryOverToTheOtherMode() {
    AppUser alice = UserService.createFirstAdmin(auth, "alice", "alice-password");
    SessionService sessions = new SessionService(t.db, auth);
    String token = sessions.create(alice, "test-host");
    assertThat(sessions.resume(token).username()).isEqualTo("alice");
    AuthService external =
        new AuthService(
            t.db,
            AuthConfig.external(
                "auth", "users", "username", "password_hash", "id", Optional.empty()));
    assertThatThrownBy(() -> new SessionService(t.db, external).resume(token))
        .isInstanceOf(AuthException.class);
  }

  @Test
  void externalTableWithItsOwnNames() {
    TestDb.root(
        "CREATE DATABASE IF NOT EXISTS people;"
            + " CREATE TABLE IF NOT EXISTS people.accounts ("
            + " uid BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,"
            + " login VARCHAR(48) NOT NULL UNIQUE, pw_hash VARCHAR(255) NOT NULL,"
            + " enabled BOOLEAN NOT NULL DEFAULT TRUE);"
            + " DELETE FROM people.accounts;"
            + " GRANT SELECT (uid, login, pw_hash, enabled) ON people.accounts"
            + " TO 'homelabinv_app'@'%';");
    TestDb.root(
        "INSERT INTO people.accounts (login, pw_hash) VALUES ('erin', '"
            + Password.hash("erin-password").withBcrypt().getResult()
            + "'), ('frank', '"
            + Password.hash("frank-password").withBcrypt().getResult()
            + "')");
    AuthService ext =
        new AuthService(
            t.db,
            AuthConfig.external(
                "people", "accounts", "login", "pw_hash", "uid", Optional.of("enabled")));
    assertThatThrownBy(() -> UserService.claimFirstAdmin(ext, "erin", "nope"))
        .isInstanceOf(AuthException.class);
    AppUser erin = UserService.claimFirstAdmin(ext, "erin", "erin-password");
    assertThat(erin.role()).isEqualTo(Role.ADMIN);
    assertThat(t.count("SELECT COUNT(*) FROM app_users WHERE auth_source = 'external'"))
        .isEqualTo(1);
    assertThat(ext.login("erin", "erin-password", "h", Source.CLI).role()).isEqualTo(Role.ADMIN);
    // auth.auto_create (default true): others get the default role on first login
    assertThat(ext.login("frank", "frank-password", "h", Source.CLI).role()).isEqualTo(Role.VIEWER);
    assertThatThrownBy(() -> UserService.claimFirstAdmin(ext, "frank", "frank-password"))
        .isInstanceOf(ConflictException.class);
    TestDb.root("UPDATE people.accounts SET enabled = FALSE WHERE login = 'frank'");
    assertThatThrownBy(() -> ext.login("frank", "frank-password", "h", Source.CLI))
        .isInstanceOf(AuthException.class);
    // passwords stay in the external table: no add/reset here
    assertThatThrownBy(
            () ->
                new UserService(t.db, ext)
                    .addLocal(Actor.of(erin, Source.CLI), "gina", "gina-password", Role.VIEWER))
        .isInstanceOf(PermissionDeniedException.class);
  }
}
