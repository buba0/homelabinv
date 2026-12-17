package dev.homelabinv.cli.commands;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.DbStatus;
import dev.homelabinv.core.db.DbStatusService;
import dev.homelabinv.core.db.Migrator;
import dev.homelabinv.core.db.SchemaState;
import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/** {@code inv db status} and {@code inv db migrate} (SPEC 11.2). */
@Command(
    name = "db",
    mixinStandardHelpOptions = true,
    description = "Database status and migrations.",
    subcommands = {DbCommand.Status.class, DbCommand.Migrate.class})
public final class DbCommand implements Runnable {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

  static String json(Object o) {
    try {
      return JSON.writeValueAsString(o);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  /** {@code inv db status}: host, MySQL version, schema version, row counts, latency. */
  @Command(
      name = "status",
      mixinStandardHelpOptions = true,
      description = "Show host, MySQL version, schema version, row counts.")
  static final class Status implements Callable<Integer> {
    @ParentCommand DbCommand db;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(
        names = "--database",
        description = "Database to inspect (default: db.name), e.g. a restore test.")
    String database;

    @Override
    public Integer call() {
      Inv root = db.root;
      AppConfig cfg = root.config();
      String name = database != null ? database : cfg.dbName();
      DbStatus s;
      try (Database d = Database.open(cfg, PoolPurpose.CLI, name)) {
        s = new DbStatusService(d).status();
      }
      PrintWriter out = spec.commandLine().getOut();
      if (root.json()) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("host", s.host());
        m.put("port", s.port());
        m.put("database", s.database());
        m.put("server_hostname", s.serverHostname());
        m.put("mysql_version", s.mysqlVersion());
        m.put("tls_cipher", s.tlsCipher());
        m.put("ft_min_token_size", s.ftMinTokenSize());
        m.put("schema_version", s.schema().current());
        m.put("expected_schema_version", s.schema().expected());
        m.put("schema_state", s.schema().kind().name().toLowerCase(java.util.Locale.ROOT));
        m.put("row_counts", s.rowCounts());
        m.put("latency_ms", s.latencyMs());
        out.println(json(m));
        return Inv.OK;
      }
      CommandLine.Help.Ansi ansi = root.ansi();
      String schemaColor =
          switch (s.schema().kind()) {
            case CURRENT -> "green";
            case EMPTY, OLDER -> "yellow";
            case NEWER -> "red";
          };
      out.printf("Host       %s:%d (%s)%n", s.host(), s.port(), s.serverHostname());
      out.printf("Database   %s%n", s.database());
      out.printf("MySQL      %s%n", s.mysqlVersion());
      out.println(
          ansi.string(
              "TLS        "
                  + (s.tlsCipher() == null ? "@|red off|@" : "@|green " + s.tlsCipher() + "|@")));
      String schemaNote =
          s.schema().kind() == SchemaState.Kind.CURRENT ? "up to date" : s.schema().describe();
      out.println(
          ansi.string(
              "Schema     @|bold,"
                  + schemaColor
                  + " "
                  + s.schema().current()
                  + "|@ ("
                  + schemaNote
                  + ")"));
      out.printf("Latency    %.1f ms%n", s.latencyMs());
      if (!s.rowCounts().isEmpty()) {
        out.println(
            "Rows       "
                + s.rowCounts().entrySet().stream()
                    .map(e -> e.getKey() + " " + e.getValue())
                    .collect(Collectors.joining(" · ")));
      }
      if (s.ftMinTokenSize() != 2) {
        out.println(
            ansi.string(
                "@|yellow Warning|@    innodb_ft_min_token_size = "
                    + s.ftMinTokenSize()
                    + " (SPEC 15.1 wants 2; short words like \"r7\" won't be found by"
                    + " full-text search)"));
      }
      return Inv.OK;
    }
  }

  /** {@code inv db migrate}: runs Flyway with the migrate account (SPEC 14.4). */
  @Command(
      name = "migrate",
      mixinStandardHelpOptions = true,
      description = "Run schema migrations (uses db.migrate_user if set).")
  static final class Migrate implements Callable<Integer> {
    @ParentCommand DbCommand db;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--database", description = "Database to migrate (default: db.name).")
    String database;

    @Override
    public Integer call() {
      Inv root = db.root;
      AppConfig cfg = root.config();
      String name = database != null ? database : cfg.dbName();
      PrintWriter out = spec.commandLine().getOut();
      PrintWriter err = spec.commandLine().getErr();
      if (cfg.migrateUser().isEmpty() && !root.quiet()) {
        err.println("note: db.migrate_user is not set, migrating with the app account");
      }
      Migrator.Result r = Migrator.migrate(cfg, name);
      if (root.json()) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("database", name);
        m.put("account", r.account());
        m.put("from_version", r.fromVersion());
        m.put("to_version", r.toVersion());
        m.put("applied", r.applied());
        out.println(json(m));
      } else if (r.applied().isEmpty()) {
        out.println(
            new SchemaState(Integer.parseInt(r.toVersion()), r.expected()).describe()
                + ". Nothing to migrate.");
      } else {
        out.printf(
            "Migrated %s as %s: %s -> %s%n", name, r.account(), r.fromVersion(), r.toVersion());
        r.applied().forEach(a -> out.println("  applied " + a));
      }
      return Inv.OK;
    }
  }
}
