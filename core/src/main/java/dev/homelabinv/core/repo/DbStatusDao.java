package dev.homelabinv.core.repo;

import java.util.Map;
import org.jdbi.v3.sqlobject.config.KeyColumn;
import org.jdbi.v3.sqlobject.config.ValueColumn;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/** Server facts and row counts for {@code inv db status}. */
public interface DbStatusDao {
  @SqlQuery("SELECT 1")
  int ping();

  @SqlQuery("SELECT VERSION()")
  String mysqlVersion();

  @SqlQuery("SELECT @@hostname")
  String serverHostname();

  @SqlQuery(
      "SELECT VARIABLE_VALUE FROM performance_schema.session_status"
          + " WHERE VARIABLE_NAME = 'Ssl_cipher'")
  String sslCipher();

  @SqlQuery("SELECT @@innodb_ft_min_token_size")
  int ftMinTokenSize();

  /** Exact counts of the main tables. Only valid once the schema exists. */
  @SqlQuery(
      "SELECT 'items' AS t, COUNT(*) AS n FROM items WHERE deleted_at IS NULL"
          + " UNION ALL SELECT 'locations', COUNT(*) FROM locations WHERE deleted_at IS NULL"
          + " UNION ALL SELECT 'categories', COUNT(*) FROM categories WHERE deleted_at IS NULL"
          + " UNION ALL SELECT 'app_users', COUNT(*) FROM app_users WHERE deleted_at IS NULL"
          + " UNION ALL SELECT 'label_templates', COUNT(*) FROM label_templates"
          + " WHERE deleted_at IS NULL"
          + " UNION ALL SELECT 'printers', COUNT(*) FROM printers WHERE deleted_at IS NULL"
          + " UNION ALL SELECT 'purchases', COUNT(*) FROM purchases WHERE deleted_at IS NULL"
          + " UNION ALL SELECT 'attachments', COUNT(*) FROM attachments WHERE deleted_at IS NULL"
          + " UNION ALL SELECT 'history_events', COUNT(*) FROM history_events"
          + " UNION ALL SELECT 'label_jobs', COUNT(*) FROM label_jobs")
  @KeyColumn("t")
  @ValueColumn("n")
  Map<String, Long> rowCounts();
}
