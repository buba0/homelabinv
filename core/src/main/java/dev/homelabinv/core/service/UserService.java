package dev.homelabinv.core.service;

import com.password4j.Password;
import dev.homelabinv.core.auth.AuthConfig;
import dev.homelabinv.core.auth.AuthService;
import dev.homelabinv.core.auth.AuthUser;
import dev.homelabinv.core.auth.HashVerifier;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.error.AuthException;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.AppUserDao;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.LocalUserDao;
import dev.homelabinv.core.repo.UserSessionDao;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jdbi.v3.core.Handle;

/**
 * Admin → Users and {@code inv users} (SPEC 14.3, RELEASE-PREP 4.2). Roles live in app_users. With
 * built-in logins this also creates users and sets passwords (bcrypt, in local_users); with an
 * external users table, logins and passwords stay in that table and are only read.
 */
public final class UserService {
  public static final int MIN_PASSWORD = 8;
  private static final Pattern USERNAME = Pattern.compile("[\\p{L}\\p{N}._@-]{1,80}");

  private final Database db;
  private final AuthService auth;

  public UserService(Database db, AuthService auth) {
    this.db = db;
    this.auth = auth;
  }

  public boolean builtin() {
    return auth.config().builtin();
  }

  public List<AppUser> list(Actor actor) {
    Permissions.require(actor, Action.MANAGE_USERS);
    return db.jdbi().withExtension(AppUserDao.class, AppUserDao::list);
  }

  /**
   * Gives an existing login a role. Creates the app_users row if the person never logged in, and
   * re-enables a disabled user.
   */
  public AppUser grant(Actor actor, String username, Role role) {
    Permissions.require(actor, Action.MANAGE_USERS);
    if (username == null || username.isBlank()) {
      throw new ValidationException("username_required", "username", "Enter a username.");
    }
    return db.tx(
        h -> {
          AppUserDao users = h.attach(AppUserDao.class);
          AuthUser au =
              auth.users(h)
                  .findByUsername(username.trim())
                  .orElseThrow(
                      () ->
                          new NotFoundException(
                              builtin()
                                  ? "No user '" + username + "' (add it first: inv users add)"
                                  : "No account '"
                                      + username
                                      + "' in "
                                      + auth.config().schema()
                                      + "."
                                      + auth.config().table()));
          Optional<AppUser> existing = users.findByAuthId(auth.config().mode().source(), au.id());
          if (existing.isEmpty()) {
            return insertAppUser(h, actor, au, role);
          }
          AppUser u = existing.get();
          return update(h, actor, u, role, true, u.displayName());
        });
  }

  /** Built-in logins only: a new user with a password and a role. */
  public AppUser addLocal(Actor actor, String username, String password, Role role) {
    Permissions.require(actor, Action.MANAGE_USERS);
    requireBuiltin();
    return db.tx(h -> addLocal(h, actor, username, password, role));
  }

  /**
   * The setup wizard's first admin (built-in logins). Allowed only while the database has no active
   * admin with a built-in login, so it can't be used to take over a running install.
   */
  public static AppUser createFirstAdmin(AuthService auth, String username, String password) {
    if (!auth.config().builtin()) {
      throw new IllegalStateException("createFirstAdmin is for built-in logins");
    }
    return auth.db()
        .tx(
            h -> {
              requireNoAdmin(h, auth.config());
              UUID id = Ids.newId();
              Actor setup = new Actor(id, username.trim(), Role.ADMIN, Source.DESKTOP, "setup");
              return addLocal(h, setup, username, password, Role.ADMIN, id, auth);
            });
  }

  /**
   * External users table: the setup wizard's "Test login" makes that person the admin when the
   * database has no active admin yet (explicit, unlike the old first-login rule).
   */
  public static AppUser claimFirstAdmin(AuthService auth, String username, String password) {
    if (auth.config().builtin()) {
      throw new IllegalStateException("claimFirstAdmin is for an external users table");
    }
    AuthUser au =
        auth.db()
            .jdbi()
            .withHandle(h -> auth.users(h).findByUsername(username == null ? "" : username.trim()))
            .filter(u -> u.active() && HashVerifier.verify(password, u.passwordHash()))
            .orElseThrow(
                () ->
                    new AuthException(
                        AuthException.Reason.INVALID_CREDENTIALS, "Wrong username or password."));
    return auth.db()
        .tx(
            h -> {
              AppUserDao users = h.attach(AppUserDao.class);
              Optional<AppUser> existing =
                  users.findByAuthId(auth.config().mode().source(), au.id());
              if (existing.isPresent() && existing.get().role() == Role.ADMIN) {
                return existing.get();
              }
              requireNoAdmin(h, auth.config());
              Actor setup =
                  new Actor(
                      existing.map(AppUser::id).orElseGet(Ids::newId),
                      au.username(),
                      Role.ADMIN,
                      Source.DESKTOP,
                      "setup");
              if (existing.isPresent()) {
                AppUser u = existing.get();
                return update(h, setup, u, Role.ADMIN, true, u.displayName());
              }
              return insertAppUser(h, setup, au, Role.ADMIN, setup.userId());
            });
  }

  /** True when the database has an active admin who signs in with logins of this kind. */
  public static boolean hasAdmin(Database db, AuthConfig auth) {
    return db.jdbi()
        .withExtension(AppUserDao.class, d -> d.countActiveAdminsOf(auth.mode().source()) > 0);
  }

  private static void requireNoAdmin(Handle h, AuthConfig auth) {
    if (h.attach(AppUserDao.class).countActiveAdminsOf(auth.mode().source()) > 0) {
      throw new ConflictException("This database already has an admin. Sign in as them instead.");
    }
  }

  /**
   * Built-in logins: an admin sets anyone's password; everyone may set their own (the old one is
   * not asked for: the session already proves who it is).
   */
  public void setPassword(Actor actor, String username, String password) {
    requireBuiltin();
    AppUser target =
        db.jdbi()
            .withExtension(AppUserDao.class, d -> d.findByUsername(username.trim()))
            .orElseThrow(() -> new NotFoundException("No user '" + username + "'"));
    if (!target.id().equals(actor.userId())) {
      Permissions.require(actor, Action.MANAGE_USERS);
    }
    checkPassword(password);
    String hash = hash(password);
    db.useTransaction(
        h -> {
          if (h.attach(LocalUserDao.class).setHash(target.authUserId(), hash) == 0) {
            throw new NotFoundException("No built-in login for '" + username + "'");
          }
          HistoryRecorder.record(
              h,
              actor,
              "app_user",
              target.id(),
              "update",
              Map.of("password", java.util.Arrays.asList("…", "changed")));
        });
  }

  private AppUser addLocal(Handle h, Actor actor, String username, String password, Role role) {
    return addLocal(h, actor, username, password, role, Ids.newId(), auth);
  }

  private static AppUser addLocal(
      Handle h,
      Actor actor,
      String username,
      String password,
      Role role,
      UUID appUserId,
      AuthService auth) {
    String name = username == null ? "" : username.trim();
    if (!USERNAME.matcher(name).matches()) {
      throw new ValidationException(
          "username_invalid",
          "username",
          "1 to 80 letters, digits or . _ @ - (no spaces) for the username.");
    }
    checkPassword(password);
    LocalUserDao local = h.attach(LocalUserDao.class);
    if (local.idOf(name).isPresent()
        || h.attach(AppUserDao.class).findByUsername(name).isPresent()) {
      throw new ConflictException("There is already a user named '" + name + "'.");
    }
    long id = local.insert(name, hash(password));
    AuthUser au = new AuthUser(id, name, "", true);
    return insertAppUser(h, actor, au, role, appUserId, auth.config().mode().source());
  }

  private AppUser insertAppUser(Handle h, Actor actor, AuthUser au, Role role) {
    return insertAppUser(h, actor, au, role, Ids.newId(), auth.config().mode().source());
  }

  private static AppUser insertAppUser(Handle h, Actor actor, AuthUser au, Role role, UUID id) {
    return insertAppUser(h, actor, au, role, id, AuthConfig.Mode.EXTERNAL_TABLE.source());
  }

  private static AppUser insertAppUser(
      Handle h, Actor actor, AuthUser au, Role role, UUID id, String source) {
    AppUserDao users = h.attach(AppUserDao.class);
    users.insert(id, au.id(), source, au.username(), role.db(), null, actor.userId());
    HistoryRecorder.record(
        h,
        actor,
        "app_user",
        id,
        "create",
        HistoryRecorder.diff("username", null, au.username(), "role", null, role.db()));
    return users.findById(id).orElseThrow();
  }

  private void requireBuiltin() {
    if (!builtin()) {
      throw new PermissionDeniedException(
          "Logins come from an external users table here; add people and set passwords there.");
    }
  }

  static void checkPassword(String password) {
    if (password == null || password.length() < MIN_PASSWORD) {
      throw new ValidationException(
          "password_short", "password", "Use at least " + MIN_PASSWORD + " characters.");
    }
    if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
      throw new ValidationException(
          "password_long", "password", "Use at most 72 bytes (bcrypt ignores the rest).");
    }
  }

  /** bcrypt, cost 12. */
  public static String hash(String password) {
    return Password.hash(password)
        .with(com.password4j.BcryptFunction.getInstance(com.password4j.types.Bcrypt.B, 12))
        .getResult();
  }

  /** Changes only the role; a disabled user stays disabled (unlike {@link #grant}). */
  public AppUser setRole(Actor actor, String username, Role role) {
    Permissions.require(actor, Action.MANAGE_USERS);
    return db.tx(
        h -> {
          AppUser u = find(h, username);
          return update(h, actor, u, role, u.active(), u.displayName());
        });
  }

  public AppUser setActive(Actor actor, String username, boolean active) {
    Permissions.require(actor, Action.MANAGE_USERS);
    return db.tx(
        h -> {
          AppUser u = find(h, username);
          AppUser updated = update(h, actor, u, u.role(), active, u.displayName());
          if (!active) {
            h.attach(UserSessionDao.class).deleteForUser(u.id());
          }
          return updated;
        });
  }

  public AppUser setDisplayName(Actor actor, String username, String displayName) {
    Permissions.require(actor, Action.MANAGE_USERS);
    String dn = displayName == null || displayName.isBlank() ? null : displayName.trim();
    if (dn != null && dn.length() > 80) {
      throw new ValidationException("display_name_too_long", "display_name", "Max 80 characters.");
    }
    return db.tx(
        h -> {
          AppUser u = find(h, username);
          return update(h, actor, u, u.role(), u.active(), dn);
        });
  }

  private static AppUser find(Handle h, String username) {
    return h.attach(AppUserDao.class)
        .findByUsername(username.trim())
        .orElseThrow(
            () ->
                new NotFoundException(
                    "'" + username + "' has no HomelabInv access yet (use: inv users grant)"));
  }

  private static AppUser update(
      Handle h, Actor actor, AppUser u, Role role, boolean active, String displayName) {
    AppUserDao users = h.attach(AppUserDao.class);
    boolean losesAdmin = u.role() == Role.ADMIN && u.active() && (role != Role.ADMIN || !active);
    if (losesAdmin && users.countActiveAdmins() <= 1) {
      throw new ValidationException(
          "last_admin",
          "role",
          "Can't remove the last active admin. Make someone else admin first.");
    }
    Map<String, Object> changes =
        HistoryRecorder.diff(
            "role",
            u.role().db(),
            role.db(),
            "active",
            u.active(),
            active,
            "display_name",
            u.displayName(),
            displayName);
    if (changes.isEmpty()) {
      return u;
    }
    int n = users.update(u.id(), u.version(), role.db(), active, displayName, actor.userId());
    if (n == 0) {
      throw new StaleDataException("User " + u.username() + " was changed by someone else.");
    }
    HistoryRecorder.record(h, actor, "app_user", u.id(), "update", changes);
    return users.findById(u.id()).orElseThrow();
  }
}
