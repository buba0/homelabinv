package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.Inv;
import dev.homelabinv.core.auth.AuthConfig;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.db.Schema;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.setup.SetupService;
import dev.homelabinv.core.update.Upstream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv setup} (RELEASE-PREP 4.3): the setup wizard's steps on the command line. Asks for what
 * is missing at a terminal; with {@code --non-interactive} every value comes from options and the
 * passwords from env ({@code HOMELABINV_DB_PASSWORD}, {@code HOMELABINV_DB_MIGRATE_PASSWORD},
 * {@code HOMELABINV_ADMIN_PASSWORD}) or {@code --password-stdin} (one per line, in that order, only
 * those that are needed). Writes config.toml; passwords go to the OS keychain.
 */
@Command(
    name = "setup",
    mixinStandardHelpOptions = true,
    description = "Set up this computer: database, logins, labels, updates (writes config.toml).")
public final class SetupCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Option(names = "--db-host", description = "MySQL server name or address.")
  String dbHost;

  @Option(names = "--db-port", description = "Port (default 3306).")
  Integer dbPort;

  @Option(names = "--db-name", description = "Database (default homelabinv).")
  String dbName;

  @Option(names = "--db-user", description = "MySQL account HomelabInv uses.")
  String dbUser;

  @Option(names = "--db-tls", description = "disabled, preferred (default), required or verify.")
  String dbTls;

  @Option(
      names = "--migrate-user",
      description = "Account that may create/change tables (schema creation and upgrades).")
  String migrateUser;

  @Option(
      names = "--create-schema",
      description = "Create the tables in an empty database, or upgrade an older schema.")
  boolean createSchema;

  @Option(names = "--auth", description = "builtin (default) or external-table.")
  String auth;

  @Option(names = "--auth-db", description = "External users table: its database.")
  String authDb;

  @Option(names = "--auth-table", description = "External users table: its name.")
  String authTable;

  @Option(names = "--auth-col-username", description = "Username column (default username).")
  String authColUsername;

  @Option(names = "--auth-col-hash", description = "Password hash column (default password_hash).")
  String authColHash;

  @Option(names = "--auth-col-id", description = "Id column (default id).")
  String authColId;

  @Option(names = "--auth-col-active", description = "Optional active-flag column.")
  String authColActive;

  @Option(
      names = "--admin-user",
      description =
          "First admin: a new built-in user, or the external-table user who becomes admin.")
  String adminUser;

  @Option(names = "--prefix", description = "Tag prefix for a new database (default INV).")
  String prefix;

  @Option(
      names = "--updates",
      arity = "1",
      description = "Check for updates: true (default) or false.")
  Boolean updates;

  @Option(names = "--update-repo", description = "Release repository owner/name.")
  String updateRepo;

  @Option(names = "--update-public-key", description = "Signing key PEM file for that repository.")
  String updatePublicKey;

  @Option(names = "--language", description = "system (default), en or pl.")
  String language;

  @Option(names = "--password-stdin", description = "Read the passwords from stdin, one per line.")
  boolean passwordStdin;

  @Option(
      names = {"-y", "--non-interactive"},
      description = "Never ask; fail when a value is missing.")
  boolean nonInteractive;

  private BufferedReader in;
  private PrintWriter out;

  @Override
  public Integer call() {
    out = spec.commandLine().getOut();
    in = new BufferedReader(new InputStreamReader(root.stdin(), StandardCharsets.UTF_8));
    boolean ask = !nonInteractive && !passwordStdin && root.terminal();

    // 1. database
    String host = value(dbHost, "Database host", null, ask);
    int port = dbPort != null ? dbPort : Integer.parseInt(value(null, "Port", "3306", ask));
    String name = value(dbName, "Database name", "homelabinv", ask);
    String user = value(dbUser, "Database user", null, ask);
    String tls = value(dbTls, "TLS (disabled, preferred, required, verify)", "preferred", ask);
    AppConfig.ofValues(Map.of("db.tls", tls)).sslMode(); // validates
    String pw = secret("HOMELABINV_DB_PASSWORD", "Database password for " + user, ask);
    String mPw =
        migrateUser == null
            ? ""
            : secret("HOMELABINV_DB_MIGRATE_PASSWORD", "Password for " + migrateUser, ask);
    Map<String, String> db = SetupService.dbValues(host, port, name, user, tls, migrateUser);
    AppConfig trial = SetupService.trial(db, pw, mPw);
    SetupService.Probe p = SetupService.probe(trial);
    say(
        "Connected: MySQL "
            + p.status().mysqlVersion()
            + (p.status().tlsCipher() == null ? ", not encrypted" : ", encrypted"));
    boolean created = false;
    SchemaState.Kind kind = p.schema().kind();
    if (kind == SchemaState.Kind.NEWER) {
      throw new ValidationException(
          "schema_newer",
          "database",
          p.schema().describe() + " Install the newer HomelabInv first.");
    }
    if (kind == SchemaState.Kind.EMPTY || kind == SchemaState.Kind.OLDER) {
      String what =
          kind == SchemaState.Kind.EMPTY
              ? "The database is empty. Create the HomelabInv tables?"
              : "Schema "
                  + p.schema().current()
                  + " needs upgrading to "
                  + Schema.EXPECTED_VERSION
                  + ".";
      if (!createSchema && !(ask && yes(what))) {
        throw new ValidationException(
            "schema_missing", "database", what + " Run again with --create-schema.");
      }
      SetupService.migrate(trial);
      created = kind == SchemaState.Kind.EMPTY;
      p = SetupService.probe(trial);
      say("Schema ready (version " + p.schema().current() + ").");
    } else {
      say("HomelabInv database found (schema " + p.schema().current() + "); used as it is.");
    }

    // 2. logins
    String mode =
        auth != null
            ? auth
            : ask
                ? value(
                    null,
                    "Logins: builtin or external-table",
                    p.likelyMode().orElse(AuthConfig.Mode.BUILTIN).configValue(),
                    true)
                : p.likelyMode().orElse(AuthConfig.Mode.BUILTIN).configValue();
    AuthConfig a;
    if (AuthConfig.Mode.parse(mode) == AuthConfig.Mode.BUILTIN) {
      a = AuthConfig.builtin(name);
    } else {
      Map<String, String> sug = SetupService.suggestedExternal(p);
      a =
          AuthConfig.external(
              value(authDb, "Users table: database", sug.get("auth.db"), ask),
              value(authTable, "Users table: name", sug.get("auth.table"), ask),
              value(
                  authColUsername,
                  "Username column",
                  sug.getOrDefault("auth.col_username", "username"),
                  ask),
              value(
                  authColHash,
                  "Password hash column",
                  sug.getOrDefault("auth.col_hash", "password_hash"),
                  ask),
              authColId != null ? authColId : sug.getOrDefault("auth.col_id", "id"),
              Optional.ofNullable(
                  authColActive != null ? authColActive : sug.get("auth.col_active")));
    }
    boolean adminExists = a.builtin() ? p.builtinAdmin() : p.hasAdmin() && p.externalUsers() > 0;
    String admin = null;
    String adminPw = null;
    if (!adminExists) {
      admin =
          value(
              adminUser,
              a.builtin()
                  ? "First admin username"
                  : "Username in the users table who becomes admin",
              null,
              ask);
      adminPw = secret("HOMELABINV_ADMIN_PASSWORD", "Password for " + admin, ask);
      if (!a.builtin() && !SetupService.testLogin(trial, a, admin, adminPw)) {
        throw new ValidationException(
            "login_failed", "admin", "Wrong username or password in " + a.qualifiedTable() + ".");
      }
    }

    // 3. labels (new databases only), 4. updates
    if (created) {
      String pre =
          SetupService.checkPrefix(value(prefix, "Tag prefix", SetupService.DEFAULT_PREFIX, ask));
      SetupService.initNewDatabase(trial, pre, ZoneId.systemDefault(), Locale.getDefault());
      say("Tag prefix " + pre + ".");
    } else {
      say("Tag prefix kept: " + p.tagPrefix().orElse("?") + ".");
    }
    if (admin != null) {
      SetupService.ensureAdmin(trial, a, admin, adminPw);
      say((a.builtin() ? "Admin " : "Admin (from the users table) ") + admin + " created.");
    }
    boolean upd = updates != null ? updates : !ask || yes("Check for updates?");
    String lang = language != null ? language : "system";
    if (!lang.matches("system|en|pl")) {
      throw new ValidationException("language_invalid", "language", "Use system, en or pl.");
    }
    AppConfig target = AppConfig.load(root.configPath());
    String where =
        SetupService.writeConfig(
            target,
            new SetupService.Answers(
                lang,
                db,
                pw,
                mPw,
                a,
                upd,
                updateRepo == null ? Upstream.REPO : updateRepo,
                updatePublicKey));
    say("Wrote " + root.configPath() + "; passwords in " + where + ".");
    say("Next: inv login");
    return Inv.OK;
  }

  private void say(String s) {
    if (!root.quiet()) {
      out.println(s);
    }
  }

  private String value(String given, String prompt, String def, boolean ask) {
    if (given != null && !given.isBlank()) {
      return given.trim();
    }
    if (ask) {
      out.print(prompt + (def == null ? "" : " [" + def + "]") + ": ");
      out.flush();
      String line = readLine();
      if (line != null && !line.isBlank()) {
        return line.trim();
      }
    }
    if (def != null) {
      return def;
    }
    throw new ValidationException(
        "missing",
        prompt,
        "Missing: " + prompt.toLowerCase(Locale.ROOT) + " (see inv setup --help)");
  }

  private boolean yes(String question) {
    out.print(question + " [Y/n]: ");
    out.flush();
    String l = readLine();
    return l == null || l.isBlank() || l.trim().toLowerCase(Locale.ROOT).startsWith("y");
  }

  private String secret(String env, String prompt, boolean ask) {
    if (passwordStdin) {
      String l = readLine();
      if (l == null) {
        throw new ValidationException("missing", "password", "Missing a password line on stdin");
      }
      return l;
    }
    String e = System.getenv(env);
    if (e != null && !e.isEmpty()) {
      return e;
    }
    if (ask) {
      java.io.Console c = System.console();
      if (c != null) {
        char[] pw = c.readPassword("%s: ", prompt);
        return pw == null ? "" : new String(pw);
      }
      out.print(prompt + ": ");
      out.flush();
      String l = readLine();
      return l == null ? "" : l;
    }
    throw new ValidationException(
        "missing",
        "password",
        "Missing " + prompt.toLowerCase(Locale.ROOT) + ": set " + env + " or use --password-stdin");
  }

  private String readLine() {
    try {
      return in.readLine();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
