package dev.homelabinv.core.setup;

import dev.homelabinv.core.auth.AuthConfig;
import dev.homelabinv.core.auth.AuthService;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.DbStatus;
import dev.homelabinv.core.db.DbStatusService;
import dev.homelabinv.core.db.Migrator;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.UserService;
import java.time.ZoneId;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jdbi.v3.core.Handle;

/**
 * The steps of the setup wizard and {@code inv setup} (RELEASE-PREP 4.3), shared by both: connect
 * and look at the database, create or upgrade its schema, set up a new database's defaults, create
 * the first admin, and write {@code config.toml}. Nothing here holds a value for one particular
 * install: everything comes from what the user entered.
 */
public final class SetupService {
  /** Default tag prefix for a new database (RELEASE-PREP 7.3). */
  public static final String DEFAULT_PREFIX = "INV";

  private static final Pattern PREFIX = Pattern.compile("[A-Z]{1,6}");

  /** V2's sample printers; a new database starts without any (RELEASE-PREP 4.2). */
  static final String SEED_DYMO = "01a243802066759c8fe925dd03fb8ca5";

  static final String SEED_ZEBRA = "01a24380206775c3ab011d25468ab927";

  private SetupService() {}

  /**
   * What the wizard learns from a test connection.
   *
   * @param legacyAuth the database's old {@code auth.schema/table/col.*} settings rows, only for a
   *     database that already had a schema (a new one gets V2's sample rows, which mean nothing)
   * @param externalUsers app_users rows linked to an external users table
   * @param builtinUsers app_users rows with built-in logins
   * @param builtinAdmin an active admin with a built-in login exists
   */
  public record Probe(
      DbStatus status,
      SchemaState schema,
      Optional<String> tagPrefix,
      Map<String, String> legacyAuth,
      boolean hasAdmin,
      int externalUsers,
      int builtinUsers,
      boolean builtinAdmin) {
    public boolean empty() {
      return schema.kind() == SchemaState.Kind.EMPTY;
    }

    /** The login source an existing database was used with, if it tells. */
    public Optional<AuthConfig.Mode> likelyMode() {
      if (builtinUsers > 0) {
        return Optional.of(AuthConfig.Mode.BUILTIN);
      }
      if (externalUsers > 0) {
        return Optional.of(AuthConfig.Mode.EXTERNAL_TABLE);
      }
      return Optional.empty();
    }
  }

  /** Connects with the app account and reports what is there (no writes). */
  public static Probe probe(AppConfig trial) {
    try (Database d = Database.open(trial, PoolPurpose.CLI)) {
      DbStatus st = new DbStatusService(d).status();
      SchemaState s = st.schema();
      if (s.kind() == SchemaState.Kind.EMPTY) {
        return new Probe(st, s, Optional.empty(), Map.of(), false, 0, 0, false);
      }
      return d.jdbi()
          .withHandle(
              h -> {
                Map<String, String> auth = new LinkedHashMap<>();
                dev.homelabinv.core.service.SettingsService.strings(h, "auth.")
                    .forEach(
                        (k, v) -> {
                          if (k.equals("auth.schema")
                              || k.equals("auth.table")
                              || k.startsWith("auth.col.")) {
                            auth.put(k, v);
                          }
                        });
                Optional<String> prefix =
                    Optional.ofNullable(
                        dev.homelabinv.core.service.SettingsService.getString(
                            h, "tag.prefix", null));
                boolean admin =
                    count(
                            h,
                            "SELECT COUNT(*) FROM app_users WHERE role = 'admin' AND active"
                                + " AND deleted_at IS NULL")
                        > 0;
                boolean hasSource = s.current() >= 18;
                int builtin =
                    hasSource
                        ? count(h, "SELECT COUNT(*) FROM app_users WHERE auth_source = 'builtin'")
                        : 0;
                int external =
                    hasSource
                        ? count(h, "SELECT COUNT(*) FROM app_users WHERE auth_source = 'external'")
                        : count(h, "SELECT COUNT(*) FROM app_users");
                boolean builtinAdmin =
                    hasSource
                        && count(
                                h,
                                "SELECT COUNT(*) FROM app_users WHERE role = 'admin' AND active"
                                    + " AND deleted_at IS NULL AND auth_source = 'builtin'")
                            > 0;
                return new Probe(st, s, prefix, auth, admin, external, builtin, builtinAdmin);
              });
    }
  }

  private static int count(Handle h, String sql) {
    return h.createQuery(sql).mapTo(Integer.class).one();
  }

  /**
   * Creates the schema of an empty database or upgrades an older one with Flyway, using {@code
   * db.migrate_user} when set (the app account usually may not change tables).
   */
  public static Migrator.Result migrate(AppConfig trial) {
    return Migrator.migrate(trial);
  }

  /**
   * Neutral defaults for a database whose schema was just created: the chosen tag prefix, this
   * computer's time zone and currency, and no printer (V2 seeds sample ones). Never run on a
   * database that had data.
   */
  public static void initNewDatabase(AppConfig trial, String prefix, ZoneId zone, Locale locale) {
    String p = checkPrefix(prefix);
    try (Database d = Database.open(trial, PoolPurpose.CLI)) {
      d.useTransaction(
          h -> {
            if (count(h, "SELECT COUNT(*) FROM items") > 0
                || count(h, "SELECT COUNT(*) FROM app_users") > 0) {
              throw new ValidationException(
                  "not_new", "database", "This database already has users or items; it isn't new.");
            }
            put(h, "tag.prefix", quote(p));
            put(h, "display_timezone", quote(zone.getId()));
            currency(locale).ifPresent(c -> put(h, "currency", quote(c)));
            put(h, "labels.default_printer", "null");
            h.createUpdate(
                    "DELETE FROM printers WHERE id IN (UNHEX(:a), UNHEX(:b))"
                        + " AND NOT EXISTS (SELECT 1 FROM label_jobs j WHERE j.printer_id = printers.id)")
                .bind("a", SEED_DYMO)
                .bind("b", SEED_ZEBRA)
                .execute();
          });
    }
  }

  /** A valid tag prefix (1 to 6 capital letters) or a ValidationException. */
  public static String checkPrefix(String prefix) {
    String p = prefix == null ? "" : prefix.trim();
    if (!PREFIX.matcher(p).matches()) {
      throw new ValidationException("prefix_invalid", "prefix", "1 to 6 capital letters, e.g. INV");
    }
    return p;
  }

  static Optional<String> currency(Locale locale) {
    try {
      return locale == null || locale.getCountry().isEmpty()
          ? Optional.empty()
          : Optional.of(Currency.getInstance(locale).getCurrencyCode());
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  private static void put(Handle h, String key, String json) {
    h.createUpdate(
            "INSERT INTO settings (setting_key, value) VALUES (:k, CAST(:v AS JSON))"
                + " ON DUPLICATE KEY UPDATE value = CAST(:v AS JSON)")
        .bind("k", key)
        .bind("v", json)
        .execute();
  }

  private static String quote(String s) {
    return com.fasterxml.jackson.databind.node.TextNode.valueOf(s).toString();
  }

  /**
   * The first admin, unless the database has one with this kind of login already: built-in logins
   * create the user; an external table's user (password checked) becomes admin.
   */
  public static Optional<AppUser> ensureAdmin(
      AppConfig trial, AuthConfig auth, String username, String password) {
    try (Database d = Database.open(trial, PoolPurpose.CLI)) {
      if (UserService.hasAdmin(d, auth)) {
        return Optional.empty();
      }
      AuthService as = new AuthService(d, auth);
      return Optional.of(
          auth.builtin()
              ? UserService.createFirstAdmin(as, username, password)
              : UserService.claimFirstAdmin(as, username, password));
    }
  }

  /** "Test login" against an external users table (no writes). */
  public static boolean testLogin(AppConfig trial, AuthConfig auth, String username, String pw) {
    try (Database d = Database.open(trial, PoolPurpose.CLI)) {
      return d.jdbi()
          .withHandle(
              h ->
                  new AuthService(d, auth)
                      .users(h)
                      .findByUsername(username == null ? "" : username.trim())
                      .filter(
                          u ->
                              u.active()
                                  && dev.homelabinv.core.auth.HashVerifier.verify(
                                      pw, u.passwordHash()))
                      .isPresent());
    }
  }

  /** Suggested external-table fields from an existing database's old settings rows. */
  public static Map<String, String> suggestedExternal(Probe p) {
    Map<String, String> m = new LinkedHashMap<>();
    if (p.empty()) {
      return m;
    }
    Optional.ofNullable(p.legacyAuth().get("auth.schema")).ifPresent(v -> m.put("auth.db", v));
    Optional.ofNullable(p.legacyAuth().get("auth.table")).ifPresent(v -> m.put("auth.table", v));
    Optional.ofNullable(p.legacyAuth().get("auth.col.username"))
        .ifPresent(v -> m.put("auth.col_username", v));
    Optional.ofNullable(p.legacyAuth().get("auth.col.password_hash"))
        .ifPresent(v -> m.put("auth.col_hash", v));
    Optional.ofNullable(p.legacyAuth().get("auth.col.id")).ifPresent(v -> m.put("auth.col_id", v));
    Optional.ofNullable(p.legacyAuth().get("auth.col.active"))
        .ifPresent(v -> m.put("auth.col_active", v));
    return m;
  }

  /** Everything the wizard collected. Passwords go to the keychain, the rest to config.toml. */
  public record Answers(
      String language,
      Map<String, String> db,
      String dbPassword,
      String migratePassword,
      AuthConfig auth,
      boolean updatesEnabled,
      String updateRepo,
      String updatePublicKey) {}

  /** Writes config.toml (and passwords to the store). Returns where the passwords went. */
  public static String writeConfig(AppConfig target, Answers a) {
    Map<String, String> m = new LinkedHashMap<>(a.db());
    m.put("ui.language", a.language() == null ? "system" : a.language());
    m.putAll(a.auth().toConfig());
    m.put("update.enabled", String.valueOf(a.updatesEnabled()));
    m.put(
        "update.repo",
        a.updateRepo() == null
                || a.updateRepo().isBlank()
                || a.updateRepo().trim().equals(dev.homelabinv.core.update.Upstream.REPO)
            ? null
            : a.updateRepo().trim());
    m.put(
        "update.public_key",
        a.updatePublicKey() == null || a.updatePublicKey().isBlank()
            ? null
            : a.updatePublicKey().trim());
    target.save(m);
    target.saveSecret("db.password", a.dbPassword());
    target.saveSecret("db.migrate_password", a.migratePassword());
    var store = target.secretStore();
    return store == null ? "config file" : store.describe();
  }

  /** The {@code db.*} keys for the connection fields (no password). */
  public static Map<String, String> dbValues(
      String host, int port, String name, String user, String tls, String migrateUser) {
    Map<String, String> m = new LinkedHashMap<>();
    m.put("db.host", host == null ? null : host.trim());
    m.put("db.port", String.valueOf(port));
    m.put("db.name", name == null ? null : name.trim());
    m.put("db.user", user == null ? null : user.trim());
    m.put("db.tls", tls);
    m.put(
        "db.migrate_user",
        migrateUser == null || migrateUser.isBlank() ? null : migrateUser.trim());
    m.put("db.ssl_mode", null); // the old key; db.tls replaces it
    return m;
  }

  /** A trial config (no file) for testing a connection with typed-in values. */
  public static AppConfig trial(Map<String, String> db, String password, String migratePassword) {
    Map<String, String> m = new LinkedHashMap<>();
    db.forEach(
        (k, v) -> {
          if (v != null) {
            m.put(k, v);
          }
        });
    if (password != null) {
      m.put("db.password", password);
    }
    if (migratePassword != null && !migratePassword.isEmpty()) {
      m.put("db.migrate_password", migratePassword);
    }
    return AppConfig.ofValues(m);
  }
}
