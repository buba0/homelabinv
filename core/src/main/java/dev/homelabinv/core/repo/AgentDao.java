package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.Agent;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** agents (SPEC 2.12, 6.7). */
@RegisterRowMapper(AgentDao.Mapper.class)
public interface AgentDao {
  String COLS =
      "id, name, os, version, last_seen_at, holds_scheduler, update_requested, update_state";

  @SqlQuery("SELECT " + COLS + " FROM agents ORDER BY name")
  List<Agent> list();

  @SqlQuery("SELECT " + COLS + " FROM agents WHERE name = :n")
  Optional<Agent> findByName(@Bind("n") String name);

  @SqlUpdate(
      "INSERT INTO agents (id, name, os, version, last_seen_at) VALUES (:id, :n, :os, :v, UTC_TIMESTAMP(6))"
          + " ON DUPLICATE KEY UPDATE os = :os, version = :v, last_seen_at = UTC_TIMESTAMP(6)")
  void register(
      @Bind("id") UUID id,
      @Bind("n") String name,
      @Bind("os") String os,
      @Bind("v") String version);

  @SqlUpdate(
      "UPDATE agents SET last_seen_at = UTC_TIMESTAMP(6), holds_scheduler = :s WHERE name = :n")
  int heartbeat(@Bind("n") String name, @Bind("s") boolean holdsScheduler);

  /**
   * SPEC-UPDATE 5.4: the agent's update state ("restarting", "failed:1.4.2", null = up to date).
   */
  @SqlUpdate("UPDATE agents SET update_state = :s WHERE name = :n")
  int setUpdateState(@Bind("n") String name, @Bind("s") String state);

  /** Admin's "Update now" (sets) and the agent picking it up (clears). */
  @SqlUpdate("UPDATE agents SET update_requested = :r WHERE name = :n")
  int setUpdateRequested(@Bind("n") String name, @Bind("r") boolean requested);

  /** Busy = a job claimed by it, or any job queued/created for its printers in the last 2 min. */
  @SqlQuery(
      "SELECT COUNT(*) FROM label_jobs j JOIN printers p ON p.id = j.printer_id"
          + " WHERE (j.status = 'claimed' AND j.claimed_by = :n)"
          + " OR (p.agent_name = :n AND (j.status = 'queued'"
          + " OR j.created_at > UTC_TIMESTAMP(6) - INTERVAL 2 MINUTE))")
  int busyCount(@Bind("n") String name);

  @SqlQuery(
      "SELECT COUNT(*) FROM agents WHERE last_seen_at < UTC_TIMESTAMP(6) - INTERVAL 90 SECOND OR last_seen_at IS NULL")
  int offlineCount();

  /** Maps a row. */
  final class Mapper implements RowMapper<Agent> {
    @Override
    public Agent map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Agent(
          Rs.uuid(rs, "id"),
          rs.getString("name"),
          rs.getString("os"),
          rs.getString("version"),
          Rs.instant(rs, "last_seen_at"),
          rs.getBoolean("holds_scheduler"),
          rs.getBoolean("update_requested"),
          rs.getString("update_state"));
    }
  }
}
