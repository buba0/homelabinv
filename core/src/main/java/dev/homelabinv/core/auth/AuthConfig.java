package dev.homelabinv.core.auth;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.error.ConfigException;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Where logins live (RELEASE-PREP 4.2), from {@code config.toml} only:
 *
 * <ul>
 *   <li>{@code auth.mode = "builtin"} (default): {@code local_users} in the app's own database
 *       (V18), managed in Settings → Users and {@code inv users add}.
 *   <li>{@code auth.mode = "external-table"}: an existing users table, read only. {@code auth.db}
 *       and {@code auth.table} are required; {@code auth.col_username} (default {@code username}),
 *       {@code auth.col_hash} ({@code password_hash}), {@code auth.col_id} ({@code id}) and an
 *       optional {@code auth.col_active} name its columns.
 * </ul>
 *
 * The {@code auth.schema}/{@code auth.table}/{@code auth.col.*} rows in the {@code settings} table
 * (seeded by V2) are no longer read: older programs still use them, so they are left alone.
 * Identifiers are validated and back-quoted, because they can't be bound as parameters.
 */
public record AuthConfig(
    Mode mode,
    String schema,
    String table,
    String colId,
    String colUsername,
    String colPasswordHash,
    Optional<String> colActive) {
  private static final Pattern IDENT = Pattern.compile("^[A-Za-z0-9_]{1,64}$");

  public static final String LOCAL_TABLE = "local_users";

  /** Built-in users or an external table. */
  public enum Mode {
    BUILTIN("builtin", "builtin"),
    EXTERNAL_TABLE("external-table", "external");

    private final String configValue;
    private final String source;

    Mode(String configValue, String source) {
      this.configValue = configValue;
      this.source = source;
    }

    /** The {@code auth.mode} value. */
    public String configValue() {
      return configValue;
    }

    /** The {@code app_users.auth_source} value. */
    public String source() {
      return source;
    }

    public static Mode parse(String s) {
      String v = s == null ? "builtin" : s.trim().toLowerCase(Locale.ROOT).replace('_', '-');
      return switch (v) {
        case "", "builtin", "built-in" -> BUILTIN;
        case "external-table", "external" -> EXTERNAL_TABLE;
        default ->
            throw new ConfigException("auth.mode must be builtin or external-table, got: " + s);
      };
    }
  }

  public AuthConfig {
    check("auth.db", schema);
    check("auth.table", table);
    check("auth.col_id", colId);
    check("auth.col_username", colUsername);
    check("auth.col_hash", colPasswordHash);
    colActive.ifPresent(c -> check("auth.col_active", c));
  }

  /** Built-in logins in {@code database}. */
  public static AuthConfig builtin(String database) {
    return new AuthConfig(
        Mode.BUILTIN,
        database,
        LOCAL_TABLE,
        "id",
        "username",
        "password_hash",
        Optional.of("active"));
  }

  /** An external users table. */
  public static AuthConfig external(
      String database,
      String table,
      String colUsername,
      String colHash,
      String colId,
      Optional<String> colActive) {
    return new AuthConfig(
        Mode.EXTERNAL_TABLE, database, table, colId, colUsername, colHash, colActive);
  }

  public static AuthConfig from(AppConfig cfg) {
    Mode mode = Mode.parse(cfg.get("auth.mode", "builtin"));
    if (mode == Mode.BUILTIN) {
      return builtin(cfg.dbName());
    }
    return external(
        cfg.require("auth.db"),
        cfg.require("auth.table"),
        cfg.get("auth.col_username", "username"),
        cfg.get("auth.col_hash", "password_hash"),
        cfg.get("auth.col_id", "id"),
        cfg.get("auth.col_active"));
  }

  public boolean builtin() {
    return mode == Mode.BUILTIN;
  }

  /** The config keys and values for this mapping (what the wizard writes). */
  public java.util.Map<String, String> toConfig() {
    java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
    m.put("auth.mode", mode.configValue());
    if (mode == Mode.EXTERNAL_TABLE) {
      m.put("auth.db", schema);
      m.put("auth.table", table);
      m.put("auth.col_username", colUsername);
      m.put("auth.col_hash", colPasswordHash);
      m.put("auth.col_id", colId);
      m.put("auth.col_active", colActive.orElse(null));
    } else {
      for (String k :
          new String[] {
            "auth.db",
            "auth.table",
            "auth.col_username",
            "auth.col_hash",
            "auth.col_id",
            "auth.col_active"
          }) {
        m.put(k, null);
      }
    }
    return m;
  }

  private static void check(String key, String value) {
    if (value == null || !IDENT.matcher(value).matches()) {
      throw new ConfigException(key + " must match ^[A-Za-z0-9_]{1,64}$ (got: " + value + ")");
    }
  }

  public static String quote(String ident) {
    return "`" + ident + "`";
  }

  /** {@code `db`.`table`} */
  public String qualifiedTable() {
    return quote(schema) + "." + quote(table);
  }
}
