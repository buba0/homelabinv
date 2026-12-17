package dev.homelabinv.core.config;

import dev.homelabinv.core.config.secrets.SecretStore;
import dev.homelabinv.core.config.secrets.SecretStores;
import dev.homelabinv.core.error.ConfigException;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The local config (RELEASE-PREP 3.3, 4.2): built-in defaults (no host, no password), then {@code
 * config.toml} in the per-OS config folder, then environment variables, then CLI flags (the
 * caller's). {@code db.password} is read from env {@code HOMELABINV_DB_PASSWORD} (or the older
 * {@code HLINV_DB_PASSWORD}), then the file, then the OS keychain ({@link SecretStores}).
 *
 * <p>Keys are dotted: {@code db.host} is {@code host} in the file's {@code [db]} table. A file
 * named {@code *.properties} given with {@code --config} is still read and written as properties
 * (scripts and tests); the default file is always {@code config.toml}. Nothing is migrated from the
 * old {@code config.properties}: the setup wizard only offers its values as a starting point.
 */
public final class AppConfig {
  private static final Logger log = LoggerFactory.getLogger(AppConfig.class);

  public static final String ENV_PREFIX = "HOMELABINV_";

  /** Accepted too, so existing agent unit files and scripts keep working. */
  public static final String LEGACY_ENV_PREFIX = "HLINV_";

  public static final String FILE_NAME = "config.toml";

  /** Config keys that hold passwords: never written to the config file by {@link #save}. */
  public static final Set<String> SECRET_KEYS = Set.of("db.password", "db.migrate_password");

  /** {@code db.tls} values and their MySQL Connector/J {@code sslMode}. */
  private static final Map<String, String> TLS =
      Map.of(
          "disabled", "DISABLED",
          "preferred", "PREFERRED",
          "required", "REQUIRED",
          "verify", "VERIFY_IDENTITY",
          "verify_identity", "VERIFY_IDENTITY",
          "verify_ca", "VERIFY_CA");

  private final Path path;
  private final Map<String, String> file;
  private final Map<String, String> env;
  private SecretStore secrets;
  private final Set<String> warnedPlain = new java.util.HashSet<>();
  private boolean secretsResolved;

  private AppConfig(Path path, Map<String, String> file, Map<String, String> env) {
    this.path = path;
    this.file = file;
    this.env = env;
  }

  /** Loads the config from {@code path} (may be missing: then only env vars and defaults apply). */
  public static AppConfig load(Path path) {
    return load(path, System.getenv());
  }

  public static AppConfig load(Path path, Map<String, String> env) {
    Map<String, String> values = new LinkedHashMap<>();
    if (path != null && Files.isRegularFile(path)) {
      values.putAll(isProperties(path) ? readProperties(path) : TomlFile.read(path));
    }
    return new AppConfig(path, values, Map.copyOf(env));
  }

  /** A config from plain key/values (e.g. the setup wizard's fields), with no file behind it. */
  public static AppConfig ofValues(Map<String, String> values) {
    Map<String, String> m = new LinkedHashMap<>();
    values.forEach(
        (k, v) -> {
          if (v != null) {
            m.put(k, v);
          }
        });
    return new AppConfig(null, m, Map.of());
  }

  /** Per-OS default location of {@code config.toml} (RELEASE-PREP 3.3). */
  public static Path defaultPath() {
    return defaultDir().resolve(FILE_NAME);
  }

  /** The per-OS config folder: {@code %APPDATA%\HomelabInv}, {@code ~/Library/Application …}. */
  public static Path defaultDir() {
    String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    String home = System.getProperty("user.home");
    if (os.contains("win")) {
      String appData = System.getenv("APPDATA");
      Path base = appData != null ? Path.of(appData) : Path.of(home, "AppData", "Roaming");
      return base.resolve("HomelabInv");
    }
    if (os.contains("mac")) {
      return Path.of(home, "Library", "Application Support", "HomelabInv");
    }
    String xdg = System.getenv("XDG_CONFIG_HOME");
    Path base = xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(home, ".config");
    return base.resolve("homelabinv");
  }

  private static boolean isProperties(Path p) {
    return p.getFileName().toString().endsWith(".properties");
  }

  private static Map<String, String> readProperties(Path path) {
    Properties p = new Properties();
    try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
      p.load(r);
    } catch (IOException e) {
      throw new ConfigException("Cannot read config file " + path + ": " + e.getMessage());
    }
    Map<String, String> m = new LinkedHashMap<>();
    p.stringPropertyNames().forEach(k -> m.put(k, p.getProperty(k)));
    return m;
  }

  public Path path() {
    return path;
  }

  public boolean fileExists() {
    return path != null && Files.isRegularFile(path);
  }

  /** Value of {@code key}, env override first. Blank values count as missing. */
  public Optional<String> get(String key) {
    for (String name : new String[] {envName(key), legacyEnvName(key)}) {
      String fromEnv = env.get(name);
      if (fromEnv != null && !fromEnv.isBlank()) {
        return Optional.of(fromEnv.trim());
      }
    }
    String v = file.get(key);
    return v == null || v.isBlank() ? Optional.empty() : Optional.of(v.trim());
  }

  public String get(String key, String def) {
    return get(key).orElse(def);
  }

  public String require(String key) {
    return get(key)
        .orElseThrow(
            () ->
                new ConfigException(
                    "Missing config value '"
                        + key
                        + "' (run the setup wizard or 'inv setup', set it in "
                        + (path == null ? "config.toml" : path)
                        + " or env "
                        + envName(key)
                        + ")"));
  }

  public int getInt(String key, int def) {
    Optional<String> v = get(key);
    if (v.isEmpty()) {
      return def;
    }
    try {
      return Integer.parseInt(v.get());
    } catch (NumberFormatException e) {
      throw new ConfigException("Config value '" + key + "' must be a number, got: " + v.get());
    }
  }

  public boolean getBool(String key, boolean def) {
    Optional<String> v = get(key);
    if (v.isEmpty()) {
      return def;
    }
    return switch (v.get().toLowerCase(Locale.ROOT)) {
      case "true", "yes", "on", "1" -> true;
      case "false", "no", "off", "0" -> false;
      default ->
          throw new ConfigException("Config value '" + key + "' must be true or false: " + v.get());
    };
  }

  /** {@code db.password} → {@code HOMELABINV_DB_PASSWORD}. */
  public static String envName(String key) {
    return ENV_PREFIX + key.toUpperCase(Locale.ROOT).replace('.', '_');
  }

  static String legacyEnvName(String key) {
    return LEGACY_ENV_PREFIX + key.toUpperCase(Locale.ROOT).replace('.', '_');
  }

  // ---- passwords ----

  /** The password store of this config file, or null when there is no file path. */
  public synchronized SecretStore secretStore() {
    if (!secretsResolved) {
      secretsResolved = true;
      secrets = SecretStores.forConfig(path, get("secrets.store", "auto"));
    }
    return secrets;
  }

  /** For tests and tools: use this store instead of the OS one. */
  public synchronized AppConfig withSecretStore(SecretStore store) {
    secrets = store;
    secretsResolved = true;
    return this;
  }

  /** A password: env, then the config file itself (scripts, with a warning), then the store. */
  public Optional<String> secret(String key) {
    for (String name : new String[] {envName(key), legacyEnvName(key)}) {
      String fromEnv = env.get(name);
      if (fromEnv != null && !fromEnv.isEmpty()) {
        return Optional.of(fromEnv); // passwords are not trimmed
      }
    }
    String inFile = file.get(key);
    if (inFile != null && !inFile.isEmpty()) {
      if (path != null && !isProperties(path) && warnedPlain.add(key)) {
        log.warn("{} is in {} in plain text; the OS keychain is safer", key, path);
      }
      return Optional.of(inFile);
    }
    SecretStore s = secretStore();
    return s == null ? Optional.empty() : s.get(key);
  }

  /** Stores a password in the keychain (or its fallback); null/empty deletes it. */
  public void saveSecret(String key, String value) {
    SecretStore s = secretStore();
    if (s == null) {
      throw new ConfigException("No config file, so nowhere to store " + key);
    }
    if (value == null || value.isEmpty()) {
      s.delete(key);
    } else {
      s.put(key, value);
    }
    if (file.containsKey(key) && path != null) {
      Map<String, String> m = new LinkedHashMap<>();
      m.put(key, null);
      writeFile(m); // a plain-text copy must not stay in the file
    }
  }

  // ---- typed accessors ----

  public String dbHost() {
    return require("db.host");
  }

  public int dbPort() {
    return getInt("db.port", 3306);
  }

  public String dbName() {
    return get("db.name", "homelabinv");
  }

  public String dbUser() {
    return require("db.user");
  }

  public String dbPassword() {
    return secret("db.password").orElse("");
  }

  /**
   * Connector/J {@code sslMode} from {@code db.tls} (disabled, preferred, required, verify) or the
   * older {@code db.ssl_mode}. Default preferred (RELEASE-PREP 5.4; docs recommend verify).
   */
  public String sslMode() {
    Optional<String> tls = get("db.tls");
    if (tls.isEmpty()) {
      tls = get("db.ssl_mode");
    }
    String t = tls.orElse("preferred").toLowerCase(Locale.ROOT);
    String mode = TLS.get(t);
    if (mode == null) {
      throw new ConfigException(
          "db.tls must be one of disabled, preferred, required, verify; got: " + t);
    }
    return mode;
  }

  /** The {@code db.tls} word for a Connector/J mode (for the wizard's TLS box). */
  public static String tlsWord(String sslMode) {
    return switch (sslMode) {
      case "DISABLED" -> "disabled";
      case "REQUIRED" -> "required";
      case "VERIFY_IDENTITY" -> "verify";
      case "VERIFY_CA" -> "verify_ca";
      default -> "preferred";
    };
  }

  public Optional<String> sslCa() {
    return get("db.tls_ca").or(() -> get("db.ssl_ca"));
  }

  public Optional<String> migrateUser() {
    return get("db.migrate_user");
  }

  public String migratePassword() {
    return secret("db.migrate_password").orElse("");
  }

  /** {@code ui.language}: system, en or pl. */
  public String language() {
    String l = get("ui.language", "system").toLowerCase(Locale.ROOT);
    return Set.of("system", "en", "pl").contains(l) ? l : "system";
  }

  /** The locale for {@code ui.language} (system = the JVM default). */
  public Locale locale() {
    return switch (language()) {
      case "en" -> Locale.ENGLISH;
      case "pl" -> Locale.forLanguageTag("pl-PL");
      default -> Locale.getDefault();
    };
  }

  /**
   * Writes {@code updates} (null removes a key) to the file, mode 600 on POSIX systems. Password
   * keys go to the keychain instead ({@link #saveSecret}).
   */
  public void save(Map<String, String> updates) {
    if (path == null) {
      throw new ConfigException("No config file path");
    }
    Map<String, String> plain = new LinkedHashMap<>();
    updates.forEach(
        (k, v) -> {
          if (SECRET_KEYS.contains(k) && !isProperties(path)) {
            saveSecret(k, v);
          } else {
            plain.put(k, v);
          }
        });
    writeFile(plain);
  }

  private synchronized void writeFile(Map<String, String> updates) {
    updates.forEach(
        (k, v) -> {
          if (v == null) {
            file.remove(k);
          } else {
            file.put(k, v);
          }
        });
    try {
      Files.createDirectories(path.toAbsolutePath().getParent());
      if (!Files.exists(path)) {
        Files.createFile(path);
      }
      try {
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
      } catch (UnsupportedOperationException ignored) {
        // Windows: the file lives in the user's own %APPDATA%.
      }
      if (isProperties(path)) {
        Properties p = new Properties();
        p.putAll(file);
        try (Writer w = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
          p.store(w, "HomelabInv config");
        }
      } else {
        Files.writeString(
            path,
            TomlFile.write(
                file,
                "HomelabInv settings for this computer (docs/configuration.md).\n"
                    + "Passwords are not here: they are in the OS keychain."),
            StandardCharsets.UTF_8);
      }
    } catch (IOException e) {
      throw new ConfigException("Cannot write config file " + path + ": " + e.getMessage());
    }
  }

  /** The file's own values (no env), e.g. to show in Settings. */
  public Map<String, String> fileValues() {
    return Map.copyOf(file);
  }
}
