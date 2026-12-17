package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.RmaCase;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** rma_cases (SPEC 5.6). */
@RegisterRowMapper(RmaDao.Mapper.class)
public interface RmaDao {
  String COLS =
      "r.id, r.item_id, r.vendor_id, v.name AS vendor_name, r.case_number, r.sent_on, r.tracking_out,"
          + " r.received_back_on, r.tracking_back, r.outcome, r.replacement_serial, r.notes, r.version";

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM rma_cases r LEFT JOIN vendors v ON v.id = r.vendor_id"
          + " WHERE r.item_id = :i AND r.deleted_at IS NULL ORDER BY r.sent_on DESC")
  List<RmaCase> forItem(@Bind("i") UUID itemId);

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM rma_cases r LEFT JOIN vendors v ON v.id = r.vendor_id"
          + " WHERE r.item_id = :i AND r.outcome IS NULL AND r.deleted_at IS NULL"
          + " ORDER BY r.sent_on DESC LIMIT 1")
  Optional<RmaCase> openFor(@Bind("i") UUID itemId);

  /** Items in RMA for longer than {@code days} (dashboard "Needs attention"). */
  @SqlQuery(
      "SELECT COUNT(*) FROM rma_cases r JOIN items i ON i.id = r.item_id WHERE r.outcome IS NULL"
          + " AND r.deleted_at IS NULL AND i.status = 'rma' AND r.sent_on < :before")
  int openOlderThan(@Bind("before") LocalDate before);

  @SqlUpdate(
      "INSERT INTO rma_cases (id, item_id, vendor_id, case_number, sent_on, tracking_out, notes,"
          + " created_by, updated_by) VALUES (:id, :i, :v, :c, :sent, :tr, :notes, :by, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("i") UUID itemId,
      @Bind("v") UUID vendorId,
      @Bind("c") String caseNumber,
      @Bind("sent") LocalDate sentOn,
      @Bind("tr") String trackingOut,
      @Bind("notes") String notes,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE rma_cases SET received_back_on = :back, outcome = :o, replacement_serial = :rs,"
          + " tracking_back = COALESCE(:tb, tracking_back), updated_by = :by, version = version + 1"
          + " WHERE id = :id AND outcome IS NULL")
  int close(
      @Bind("id") UUID id,
      @Bind("back") LocalDate receivedBack,
      @Bind("o") String outcome,
      @Bind("rs") String replacementSerial,
      @Bind("tb") String trackingBack,
      @Bind("by") UUID by);

  /** Maps a row. */
  final class Mapper implements RowMapper<RmaCase> {
    @Override
    public RmaCase map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new RmaCase(
          Rs.uuid(rs, "id"),
          Rs.uuid(rs, "item_id"),
          Rs.uuid(rs, "vendor_id"),
          rs.getString("vendor_name"),
          rs.getString("case_number"),
          Rs.date(rs, "sent_on"),
          rs.getString("tracking_out"),
          Rs.date(rs, "received_back_on"),
          rs.getString("tracking_back"),
          rs.getString("outcome"),
          rs.getString("replacement_serial"),
          rs.getString("notes"),
          rs.getInt("version"));
    }
  }
}
