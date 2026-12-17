package dev.homelabinv.core.repo;

import java.util.Map;
import java.util.Optional;
import org.jdbi.v3.sqlobject.config.KeyColumn;
import org.jdbi.v3.sqlobject.config.ValueColumn;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** settings: key → JSON value (SPEC 14.6). */
public interface SettingsDao {
  @SqlQuery("SELECT CAST(value AS CHAR) FROM settings WHERE setting_key = :k")
  Optional<String> getJson(@Bind("k") String key);

  @SqlQuery(
      "SELECT setting_key AS k, CAST(value AS CHAR) AS v FROM settings"
          + " WHERE setting_key LIKE CONCAT(:prefix, '%')")
  @KeyColumn("k")
  @ValueColumn("v")
  Map<String, String> byPrefix(@Bind("prefix") String prefix);

  @SqlUpdate(
      "INSERT INTO settings (setting_key, value) VALUES (:k, CAST(:v AS JSON))"
          + " ON DUPLICATE KEY UPDATE value = CAST(:v AS JSON)")
  void put(@Bind("k") String key, @Bind("v") String json);
}
