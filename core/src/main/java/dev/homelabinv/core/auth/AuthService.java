package dev.homelabinv.core.auth;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.error.AuthException;
import dev.homelabinv.core.error.AuthException.Reason;
import dev.homelabinv.core.repo.AppUserDao;
import dev.homelabinv.core.repo.AuthUserDao;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.LoginAttemptDao;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.HistoryRecorder;
import dev.homelabinv.core.service.SettingsService;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Login (SPEC 14.2) against the configured users table: built-in {@code local_users} or an external
 * table ({@link AuthConfig}). Roles live in {@code app_users} either way.
 */
public final class AuthService {
  private static final Logger log = LoggerFactory.getLogger(AuthService.class);

  public static final int MAX_FAILURES = 5;
  public static final int WINDOW_MINUTES = 10;
  public static final int LOCK_MINUTES = 5;

  static final String BAD_LOGIN = "Wrong username or password.";
  static final String DISABLED = "Your HomelabInv access is disabled.";
  static final String NO_ACCESS =
      "Ask an admin to give you access (inv users grant <name> <role>).";

  private final Database db;
  private final AuthConfig config;

  public AuthService(Database db, AppConfig cfg) {
    this(db, AuthConfig.from(cfg));
  }

  public AuthService(Database db, AuthConfig config) {
    this.db = db;
    this.config = config;
  }

  /** Where logins live (config.toml only). */
  public AuthConfig config() {
    return config;
  }

  public Database db() {
    return db;
  }

  /** Reads the configured users table. */
  public AuthUserDao users(Handle h) {
    return new AuthUserDao(h, config);
  }

  /**
   * Checks the password and returns the active app user, creating it if allowed. Throws {@link
   * AuthException} with a user-facing message otherwise.
   */
  public AppUser login(String username, String password, String host, Source source) {
    String name = username == null ? "" : username.trim();
    if (name.isEmpty() || password == null || password.isEmpty()) {
      throw new AuthException(Reason.INVALID_CREDENTIALS, BAD_LOGIN);
    }
    String attemptName = name.length() > 80 ? name.substring(0, 80) : name;
    long locked =
        db.jdbi()
            .withExtension(
                LoginAttemptDao.class,
                d -> d.lockoutSecondsLeft(attemptName, MAX_FAILURES, WINDOW_MINUTES, LOCK_MINUTES));
    if (locked > 0) {
      // Not recorded as an attempt, so waiting out the lock always works.
      throw new AuthException(
          Reason.LOCKED_OUT,
          "Too many failed logins for this name. Try again in "
              + Math.max(1, (locked + 59) / 60)
              + " min.");
    }

    Optional<AuthUser> found = db.jdbi().withHandle(h -> users(h).findByUsername(name));
    // Same work whether or not the name exists or is active: a missing user is checked against a
    // dummy bcrypt hash, so the time taken doesn't tell which names exist (security review).
    boolean ok;
    if (found.isPresent()) {
      boolean match = HashVerifier.verify(password, found.get().passwordHash());
      ok = match && found.get().active();
    } else {
      HashVerifier.verify(password, dummyHash(config.builtin() ? 12 : 10));
      ok = false;
    }
    if (found.isPresent()
        && HashVerifier.formatOf(found.get().passwordHash()) == HashVerifier.Format.UNSUPPORTED) {
      log.warn("unsupported hash format for auth user id {}", found.get().id());
    }
    recordAttempt(attemptName, host, ok);
    if (!ok) {
      throw new AuthException(Reason.INVALID_CREDENTIALS, BAD_LOGIN);
    }
    return linkAppUser(found.get(), host, source);
  }

  private static final java.util.Map<Integer, String> DUMMY =
      new java.util.concurrent.ConcurrentHashMap<>();

  /**
   * A bcrypt hash of a random password at {@code cost}: built-in users use 12, PHP's default 10.
   */
  static String dummyHash(int cost) {
    return DUMMY.computeIfAbsent(
        cost,
        c ->
            com.password4j.Password.hash(java.util.UUID.randomUUID().toString())
                .with(com.password4j.BcryptFunction.getInstance(com.password4j.types.Bcrypt.B, c))
                .getResult());
  }

  private void recordAttempt(String name, String host, boolean ok) {
    db.jdbi().useExtension(LoginAttemptDao.class, d -> d.insert(Ids.newId(), name, host, ok));
  }

  /** Step 4 of SPEC 14.2: find or create the app_users row. */
  private AppUser linkAppUser(AuthUser au, String host, Source source) {
    return db.tx(
        h -> {
          AppUserDao users = h.attach(AppUserDao.class);
          String authSource = config.mode().source();
          Optional<AppUser> existing = users.findByAuthId(authSource, au.id());
          if (existing.isPresent()) {
            AppUser u = existing.get();
            if (!u.active()) {
              throw new AuthException(Reason.ACCESS_DISABLED, DISABLED);
            }
            users.recordLogin(u.id(), au.username());
            return users.findById(u.id()).orElseThrow();
          }
          if (config.builtin()) {
            // Built-in logins get their app_users row when they are created (wizard, Settings →
            // Users, inv users add); a login never creates one, so nobody silently becomes admin.
            throw new AuthException(Reason.NO_ACCESS, NO_ACCESS);
          }
          // Serialise creation so two simultaneous first logins can't both become admin.
          Integer got =
              h.createQuery("SELECT GET_LOCK('homelabinv_app_user_create', 10)")
                  .mapTo(Integer.class)
                  .one();
          if (got == null || got != 1) {
            throw new IllegalStateException("Could not get the user-creation lock");
          }
          try {
            Optional<AppUser> raced = users.findByAuthId(authSource, au.id());
            if (raced.isPresent()) {
              return raced.get();
            }
            Role role;
            if (users.countAll() == 0) {
              role = Role.ADMIN; // the first person to log in sets the system up
            } else if (SettingsService.getBool(h, "auth.auto_create", true)) {
              role = parseRole(SettingsService.getString(h, "auth.default_role", "viewer"));
            } else {
              throw new AuthException(Reason.NO_ACCESS, NO_ACCESS);
            }
            UUID id = Ids.newId();
            users.insert(
                id,
                au.id(),
                authSource,
                au.username(),
                role.db(),
                Timestamp.from(Instant.now()),
                id);
            AppUser created = users.findById(id).orElseThrow();
            HistoryRecorder.record(
                h,
                new Actor(id, au.username(), role, source, host),
                "app_user",
                id,
                "create",
                Map.of(
                    "username", java.util.Arrays.asList(null, au.username()),
                    "role", java.util.Arrays.asList(null, role.db()),
                    "reason", role == Role.ADMIN ? "first login" : "auto-create"));
            return created;
          } finally {
            h.createQuery("SELECT RELEASE_LOCK('homelabinv_app_user_create')")
                .mapTo(Integer.class)
                .findOne();
          }
        });
  }

  private static Role parseRole(String s) {
    try {
      return Role.parse(s);
    } catch (IllegalArgumentException e) {
      log.warn("settings auth.default_role is invalid ({}), using viewer", s);
      return Role.VIEWER;
    }
  }
}
