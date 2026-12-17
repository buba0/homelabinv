package dev.homelabinv.core.repo;

import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** user_sessions: "Remember me" and CLI identity tokens, stored as SHA-256 hashes (SPEC 12.2). */
public interface UserSessionDao {
  @SqlUpdate(
      "INSERT INTO user_sessions (id, user_id, token_hash, host, last_used_at, expires_at)"
          + " VALUES (:id, :user, :hash, :host, UTC_TIMESTAMP(6), :exp)")
  void insert(
      @Bind("id") UUID id,
      @Bind("user") UUID userId,
      @Bind("hash") String tokenHash,
      @Bind("host") String host,
      @Bind("exp") Timestamp expiresAt);

  /** The user id of an unexpired session with this token hash. */
  @SqlQuery(
      "SELECT user_id FROM user_sessions"
          + " WHERE token_hash = :hash AND expires_at > UTC_TIMESTAMP(6)")
  Optional<UUID> findUser(@Bind("hash") String tokenHash);

  @SqlUpdate("UPDATE user_sessions SET last_used_at = UTC_TIMESTAMP(6) WHERE token_hash = :hash")
  int touch(@Bind("hash") String tokenHash);

  @SqlUpdate("DELETE FROM user_sessions WHERE token_hash = :hash")
  int delete(@Bind("hash") String tokenHash);

  @SqlUpdate("DELETE FROM user_sessions WHERE user_id = :user")
  int deleteForUser(@Bind("user") UUID userId);

  @SqlUpdate("DELETE FROM user_sessions WHERE expires_at <= UTC_TIMESTAMP(6)")
  int deleteExpired();
}
