package dev.homelabinv.core.db;

import dev.homelabinv.core.repo.DbStatusDao;
import dev.homelabinv.core.repo.SchemaDao;
import java.util.Map;

/** Read-only facts about the database connection and schema. */
public final class DbStatusService {
  private final Database db;

  public DbStatusService(Database db) {
    this.db = db;
  }

  public SchemaState schemaState() {
    return db.jdbi()
        .withHandle(
            h -> {
              SchemaDao dao = h.attach(SchemaDao.class);
              int current =
                  dao.historyTableCount(db.name()) == 0 ? 0 : dao.latestVersion().orElse(0);
              int minClient = Integer.MAX_VALUE;
              if (current > 0) {
                try {
                  minClient =
                      Integer.parseInt(
                          dev.homelabinv.core.service.SettingsService.getString(
                              h, "schema.min_client_schema", String.valueOf(Integer.MAX_VALUE)));
                } catch (RuntimeException e) {
                  // no settings table yet, or a bad value: keep the strict rule
                }
              }
              return new SchemaState(
                  current, Schema.EXPECTED_VERSION, Schema.MIN_VERSION, minClient);
            });
  }

  /** Throws {@link dev.homelabinv.core.error.SchemaMismatchException} unless the schema matches. */
  public SchemaState requireCurrent() {
    SchemaState s = schemaState();
    if (!s.writable()) {
      throw new dev.homelabinv.core.error.SchemaMismatchException(s);
    }
    return s;
  }

  public DbStatus status() {
    SchemaState schema = schemaState();
    return db.jdbi()
        .withExtension(
            DbStatusDao.class,
            dao -> {
              // Round-trip latency: best of three pings, so pool warm-up doesn't count.
              double best = Double.MAX_VALUE;
              for (int i = 0; i < 3; i++) {
                long t0 = System.nanoTime();
                dao.ping();
                best = Math.min(best, (System.nanoTime() - t0) / 1_000_000.0);
              }
              String cipher = dao.sslCipher();
              Map<String, Long> counts =
                  schema.kind() == SchemaState.Kind.EMPTY ? Map.of() : dao.rowCounts();
              return new DbStatus(
                  db.host(),
                  db.port(),
                  db.name(),
                  dao.serverHostname(),
                  dao.mysqlVersion(),
                  cipher == null || cipher.isBlank() ? null : cipher,
                  dao.ftMinTokenSize(),
                  schema,
                  counts,
                  Math.round(best * 10) / 10.0);
            });
  }
}
