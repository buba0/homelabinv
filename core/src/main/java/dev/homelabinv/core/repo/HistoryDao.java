package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.HistoryEvent;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** history_events: append-only (SPEC 2.11). There is no update or delete here, on purpose. */
@RegisterRowMapper(HistoryDao.Mapper.class)
public interface HistoryDao {
  String COLS =
      "h.id, h.entity_type, h.entity_id, h.action, CAST(h.changes AS CHAR) AS changes,"
          + " h.actor_id, COALESCE(u.display_name, u.username) AS actor_name, h.source,"
          + " h.request_id, h.host, h.occurred_at";

  @SqlUpdate(
      "INSERT INTO history_events (id, entity_type, entity_id, action, changes, actor_id,"
          + " source, request_id, host)"
          + " VALUES (:id, :type, :eid, :action, CAST(:changes AS JSON), :actor, :source,"
          + " :req, :host)")
  void insert(
      @Bind("id") UUID id,
      @Bind("type") String entityType,
      @Bind("eid") UUID entityId,
      @Bind("action") String action,
      @Bind("changes") String changesJson,
      @Bind("actor") UUID actorId,
      @Bind("source") String source,
      @Bind("req") UUID requestId,
      @Bind("host") String host);

  @SqlQuery("SELECT COUNT(*) FROM history_events WHERE entity_type = :type AND entity_id = :eid")
  int countFor(@Bind("type") String entityType, @Bind("eid") UUID entityId);

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM history_events h LEFT JOIN app_users u ON u.id = h.actor_id"
          + " WHERE h.entity_type = :type AND h.entity_id = :eid"
          + " ORDER BY h.occurred_at DESC, h.id DESC LIMIT :lim")
  List<HistoryEvent> forEntity(
      @Bind("type") String entityType, @Bind("eid") UUID entityId, @Bind("lim") int limit);

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM history_events h LEFT JOIN app_users u ON u.id = h.actor_id"
          + " ORDER BY h.occurred_at DESC, h.id DESC LIMIT :lim")
  List<HistoryEvent> recent(@Bind("lim") int limit);

  /**
   * Activity (SPEC 9.3): history events, and label transitions (PENDING-LABELS 4.3) from {@code
   * tag_pool_events} as entity type {@code label} with the reason as the action. The undo of a fill
   * has its own history event ("fill_undone"), so its label row is left out here.
   */
  String ACTIVITY =
      "SELECT * FROM (SELECT "
          + COLS
          + " FROM history_events h LEFT JOIN app_users u ON u.id = h.actor_id"
          + " UNION ALL SELECT e.id, 'label', e.id, COALESCE(e.reason, e.to_state),"
          + " CAST(JSON_OBJECT('asset_tag', e.asset_tag, 'from', e.from_state, 'to', e.to_state,"
          + " 'reason', e.reason) AS CHAR), e.actor_id, COALESCE(u.display_name, u.username),"
          + " NULL, NULL, NULL, e.occurred_at FROM tag_pool_events e"
          + " LEFT JOIN app_users u ON u.id = e.actor_id"
          + " WHERE e.reason IS NULL OR e.reason <> 'undo_fill') h";

  @SqlQuery(
      "SELECT * FROM ("
          + ACTIVITY
          + ") h"
          + " WHERE (:user IS NULL OR h.actor_id = :user)"
          + " AND (:action IS NULL OR h.action = :action)"
          + " AND (:type IS NULL OR h.entity_type = :type)"
          + " AND (:from IS NULL OR h.occurred_at >= :from)"
          + " AND (:to IS NULL OR h.occurred_at < :to)"
          + " ORDER BY h.occurred_at DESC, h.id DESC LIMIT :lim")
  List<HistoryEvent> search(
      @Bind("user") UUID userId,
      @Bind("action") String action,
      @Bind("type") String entityType,
      @Bind("from") java.time.Instant from,
      @Bind("to") java.time.Instant to,
      @Bind("lim") int limit);

  @SqlQuery("SELECT COUNT(*) FROM history_events")
  long countAll();

  /** Maps a row with {@link #COLS}. */
  final class Mapper implements RowMapper<HistoryEvent> {
    @Override
    public HistoryEvent map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new HistoryEvent(
          Rs.uuid(rs, "id"),
          rs.getString("entity_type"),
          Rs.uuid(rs, "entity_id"),
          rs.getString("action"),
          rs.getString("changes"),
          Rs.uuid(rs, "actor_id"),
          rs.getString("actor_name"),
          rs.getString("source"),
          Rs.uuid(rs, "request_id"),
          rs.getString("host"),
          Rs.instant(rs, "occurred_at"));
    }
  }
}
