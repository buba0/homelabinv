package dev.homelabinv.core.repo;

import java.util.UUID;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** login_attempts, for the lockout rule (SPEC 14.2). Times use the server clock (UTC). */
public interface LoginAttemptDao {
  @SqlUpdate(
      "INSERT INTO login_attempts (id, username, host, success, at)"
          + " VALUES (:id, :u, :host, :ok, UTC_TIMESTAMP(6))")
  void insert(
      @Bind("id") UUID id,
      @Bind("u") String username,
      @Bind("host") String host,
      @Bind("ok") boolean success);

  /**
   * Seconds left on a lockout, or 0: at least {@code max} failures in the last {@code windowMin}
   * minutes (since the last success), and the latest one less than {@code lockMin} minutes ago.
   */
  @SqlQuery(
      "SELECT CASE WHEN COUNT(*) >= :max"
          + " THEN GREATEST(0, TIMESTAMPDIFF(SECOND, UTC_TIMESTAMP(6),"
          + " MAX(at) + INTERVAL :lockMin MINUTE)) ELSE 0 END"
          + " FROM login_attempts"
          + " WHERE username = :u AND success = FALSE"
          + " AND at > UTC_TIMESTAMP(6) - INTERVAL :windowMin MINUTE"
          + " AND at > COALESCE((SELECT MAX(s.at) FROM login_attempts s"
          + " WHERE s.username = :u AND s.success = TRUE), '1970-01-01')")
  long lockoutSecondsLeft(
      @Bind("u") String username,
      @Bind("max") int max,
      @Bind("windowMin") int windowMinutes,
      @Bind("lockMin") int lockMinutes);
}
