package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.Loan;
import dev.homelabinv.core.domain.Status;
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

/** loans (SPEC 2.9). One open loan per item is enforced by uq_one_open_loan. */
@RegisterRowMapper(LoanDao.Mapper.class)
public interface LoanDao {
  String COLS =
      "id, item_id, borrower_name, borrower_contact, loaned_on, due_on, returned_on,"
          + " COALESCE((SELECT cx.code FROM conditions cx WHERE cx.id = loans.condition_out_id"
          + " AND cx.legacy_code = loans.condition_out), loans.condition_out) AS condition_out,"
          + " COALESCE((SELECT cx.code FROM conditions cx WHERE cx.id = loans.condition_in_id"
          + " AND cx.legacy_code = loans.condition_in), loans.condition_in) AS condition_in,"
          + " previous_status, notes, version";

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM loans WHERE item_id = :i AND returned_on IS NULL AND deleted_at IS NULL")
  Optional<Loan> openFor(@Bind("i") UUID itemId);

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM loans WHERE item_id = :i AND deleted_at IS NULL ORDER BY loaned_on DESC, id DESC")
  List<Loan> forItem(@Bind("i") UUID itemId);

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM loans WHERE returned_on IS NULL AND deleted_at IS NULL"
          + " ORDER BY due_on IS NULL, due_on, loaned_on")
  List<Loan> open();

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM loans WHERE returned_on IS NOT NULL AND deleted_at IS NULL"
          + " ORDER BY returned_on DESC LIMIT :lim")
  List<Loan> returned(@Bind("lim") int limit);

  @SqlQuery(
      "SELECT COUNT(*) FROM loans WHERE returned_on IS NULL AND due_on < :today AND deleted_at IS NULL")
  int overdueCount(@Bind("today") LocalDate today);

  @SqlUpdate(
      "INSERT INTO loans (id, item_id, borrower_name, borrower_contact, loaned_on, due_on,"
          + " condition_out, condition_out_id, previous_status, notes, created_by, updated_by)"
          + " VALUES (:id, :i, :n, :c, :on, :due,"
          + " (SELECT legacy_code FROM conditions WHERE code = :cond),"
          + " (SELECT id FROM conditions WHERE code = :cond), :prev, :notes, :by, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("i") UUID itemId,
      @Bind("n") String borrower,
      @Bind("c") String contact,
      @Bind("on") LocalDate loanedOn,
      @Bind("due") LocalDate dueOn,
      @Bind("cond") String conditionOut,
      @Bind("prev") String previousStatus,
      @Bind("notes") String notes,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE loans SET returned_on = :on,"
          + " condition_in = (SELECT legacy_code FROM conditions WHERE code = :cond),"
          + " condition_in_id = (SELECT id FROM conditions WHERE code = :cond), updated_by = :by,"
          + " version = version + 1 WHERE id = :id AND returned_on IS NULL")
  int close(
      @Bind("id") UUID id,
      @Bind("on") LocalDate returnedOn,
      @Bind("cond") String conditionIn,
      @Bind("by") UUID by);

  /** Maps a row. */
  final class Mapper implements RowMapper<Loan> {
    @Override
    public Loan map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Loan(
          Rs.uuid(rs, "id"),
          Rs.uuid(rs, "item_id"),
          rs.getString("borrower_name"),
          rs.getString("borrower_contact"),
          Rs.date(rs, "loaned_on"),
          Rs.date(rs, "due_on"),
          Rs.date(rs, "returned_on"),
          Condition.fromDb(rs.getString("condition_out")),
          Condition.fromDb(rs.getString("condition_in")),
          Status.fromDb(rs.getString("previous_status")),
          rs.getString("notes"),
          rs.getInt("version"));
    }
  }
}
