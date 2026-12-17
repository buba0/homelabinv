package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.LabelJob;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** label_jobs: the print queue (SPEC 6.7). */
@RegisterRowMapper(LabelJobDao.Mapper.class)
public interface LabelJobDao extends org.jdbi.v3.sqlobject.SqlObject {
  String COLS =
      "j.id, j.printer_id, p.name AS printer_name, j.template_id, t.name AS template_name, CAST(j.target_ids AS CHAR) AS target_ids,"
          + " j.copies, j.payload_kind, j.status, j.claimed_by, j.error, j.created_by, j.created_at, j.finished_at";
  String FROM =
      " FROM label_jobs j JOIN printers p ON p.id = j.printer_id JOIN label_templates t ON t.id = j.template_id";

  @SqlUpdate(
      "INSERT INTO label_jobs (id, printer_id, template_id, target_ids, copies, payload, payload_kind, created_by)"
          + " VALUES (:id, :p, :t, CAST(:targets AS JSON), :c, :payload, :kind, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("p") UUID printerId,
      @Bind("t") UUID templateId,
      @Bind("targets") String targetIdsJson,
      @Bind("c") int copies,
      @Bind("payload") byte[] payload,
      @Bind("kind") String payloadKind,
      @Bind("by") UUID by);

  @SqlQuery("SELECT " + COLS + FROM + " WHERE j.id = :id")
  Optional<LabelJob> findById(@Bind("id") UUID id);

  /** The job's payload bytes (a plain byte[] return would be mapped as an array by Jdbi). */
  default byte[] payload(UUID id) {
    return getHandle()
        .createQuery("SELECT payload FROM label_jobs WHERE id = :id")
        .bind("id", id)
        .map((rs, ctx) -> rs.getBytes(1))
        .one();
  }

  @SqlQuery(
      "SELECT "
          + COLS
          + FROM
          + " WHERE (:status IS NULL OR j.status = :status) ORDER BY j.created_at DESC LIMIT :lim")
  List<LabelJob> list(@Bind("status") String status, @Bind("lim") int limit);

  /** SPEC 6.7 job loop, step 1: lock up to 5 queued jobs for this agent's printers. */
  @SqlQuery(
      "SELECT j.id FROM label_jobs j JOIN printers p ON p.id = j.printer_id"
          + " WHERE p.agent_name = :agent AND j.status = 'queued'"
          + " ORDER BY j.created_at LIMIT 5 FOR UPDATE SKIP LOCKED")
  List<UUID> lockQueued(@Bind("agent") String agent);

  @SqlUpdate(
      "UPDATE label_jobs SET status = 'claimed', claimed_by = :agent, finished_at = NULL WHERE id IN (<ids>)")
  int claim(@BindList("ids") List<UUID> ids, @Bind("agent") String agent);

  /** Claimed jobs keep their claim time in finished_at until done (no extra column needed). */
  @SqlUpdate("UPDATE label_jobs SET finished_at = UTC_TIMESTAMP(6) WHERE id IN (<ids>)")
  int markClaimTime(@BindList("ids") List<UUID> ids);

  @SqlUpdate(
      "UPDATE label_jobs SET status = :s, error = :e, finished_at = UTC_TIMESTAMP(6) WHERE id = :id")
  int finish(@Bind("id") UUID id, @Bind("s") String status, @Bind("e") String error);

  /** Jobs claimed more than 5 minutes ago and never finished go back to the queue. */
  @SqlUpdate(
      "UPDATE label_jobs SET status = 'queued', claimed_by = NULL, finished_at = NULL"
          + " WHERE status = 'claimed' AND finished_at < :before")
  int requeueStale(@Bind("before") Instant before);

  @SqlUpdate(
      "UPDATE label_jobs SET status = 'queued', error = NULL, claimed_by = NULL, finished_at = NULL WHERE id = :id AND status IN ('failed', 'cancelled')")
  int retry(@Bind("id") UUID id);

  @SqlUpdate(
      "UPDATE label_jobs SET status = 'cancelled', finished_at = UTC_TIMESTAMP(6) WHERE id = :id AND status IN ('queued', 'failed')")
  int cancel(@Bind("id") UUID id);

  @SqlUpdate(
      "DELETE FROM label_jobs WHERE status IN ('printed', 'cancelled', 'failed') AND finished_at < :before")
  int purgeFinished(@Bind("before") Instant before);

  @SqlQuery("SELECT COUNT(*) FROM label_jobs WHERE status = 'failed'")
  int failedCount();

  /** Maps a row. */
  final class Mapper implements RowMapper<LabelJob> {
    @Override
    public LabelJob map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new LabelJob(
          Rs.uuid(rs, "id"),
          Rs.uuid(rs, "printer_id"),
          rs.getString("printer_name"),
          Rs.uuid(rs, "template_id"),
          rs.getString("template_name"),
          rs.getString("target_ids"),
          rs.getInt("copies"),
          rs.getString("payload_kind"),
          rs.getString("status"),
          rs.getString("claimed_by"),
          rs.getString("error"),
          Rs.uuid(rs, "created_by"),
          Rs.instant(rs, "created_at"),
          Rs.instant(rs, "finished_at"));
    }
  }
}
