package dev.homelabinv.core.repo;

import java.util.Optional;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/** Reads Flyway's history table without needing Flyway (works with the read/write app account). */
public interface SchemaDao {
  @SqlQuery(
      "SELECT COUNT(*) FROM information_schema.tables"
          + " WHERE table_schema = :db AND table_name = 'flyway_schema_history'")
  int historyTableCount(@Bind("db") String database);

  /** Latest successfully applied versioned migration. Only call when the table exists. */
  @SqlQuery(
      "SELECT CAST(version AS UNSIGNED) FROM flyway_schema_history"
          + " WHERE success = 1 AND version IS NOT NULL"
          + " ORDER BY installed_rank DESC LIMIT 1")
  Optional<Integer> latestVersion();
}
