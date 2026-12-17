package dev.homelabinv.core.db;

import com.zaxxer.hikari.HikariDataSource;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.DataSourceFactory;
import dev.homelabinv.core.config.PoolPurpose;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

/** Runs the Flyway migrations in {@code classpath:db/migration} (SPEC 15.5). */
public final class Migrator {
  /** What {@link #migrate} did. */
  public record Result(
      String account, String fromVersion, String toVersion, List<String> applied, int expected) {}

  private Migrator() {}

  /** Migrates with the migrate account if configured, else the app account. */
  public static Result migrate(AppConfig cfg) {
    return migrate(cfg, cfg.dbName());
  }

  public static Result migrate(AppConfig cfg, String database) {
    String account = cfg.migrateUser().orElse(cfg.dbUser());
    try (HikariDataSource ds =
        DataSourceFactory.create(
            cfg, PoolPurpose.CLI, DataSourceFactory.Account.MIGRATE, database)) {
      return migrate(ds, account);
    }
  }

  public static Result migrate(DataSource ds, String account) {
    Flyway flyway =
        Flyway.configure()
            .dataSource(ds)
            .locations("classpath:db/migration")
            .validateMigrationNaming(true)
            .cleanDisabled(true)
            .load();
    MigrateResult r = flyway.migrate();
    List<String> applied =
        r.migrations.stream().map(m -> "V" + m.version + " " + m.description).toList();
    return new Result(
        account,
        r.initialSchemaVersion == null ? "none" : r.initialSchemaVersion,
        r.targetSchemaVersion == null
            ? (r.initialSchemaVersion == null ? "none" : r.initialSchemaVersion)
            : r.targetSchemaVersion,
        applied,
        Schema.EXPECTED_VERSION);
  }
}
