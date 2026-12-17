package dev.homelabinv.core.repo;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * {@code asset_tag_history} and {@code tag_reassignments} (LABEL-REASSIGN.md 7.1): every owner a
 * code ever had, and what each reassignment did.
 */
public final class TagHistoryDao {
  /** One period during which {@code itemId} owned {@code assetTag}. */
  public record Row(
      UUID id,
      String assetTag,
      UUID itemId,
      String itemName,
      Instant assignedAt,
      Instant unassignedAt,
      String howAssigned,
      String howUnassigned,
      UUID reassignmentId) {
    public boolean open() {
      return unassignedAt == null;
    }
  }

  /** One reassignment as stored. */
  public record Reassignment(
      UUID id,
      String mode,
      String code,
      UUID fromItemId,
      String fromItemNewCode,
      UUID toItemId,
      String toItemOldCode,
      String toItemOldCodeFate,
      boolean toItemWasNew,
      String reason,
      UUID actorId,
      String actorName,
      String source,
      Instant createdAt,
      Instant undoneAt,
      UUID undoneBy,
      String beforeState) {}

  private static final String ROW_COLS =
      "id, asset_tag, item_id, item_name, assigned_at, unassigned_at, how_assigned,"
          + " how_unassigned, reassignment_id";

  private TagHistoryDao() {}

  static Row row(ResultSet rs) throws SQLException {
    return new Row(
        Rs.uuid(rs, "id"),
        rs.getString("asset_tag"),
        Rs.uuid(rs, "item_id"),
        rs.getString("item_name"),
        Rs.instant(rs, "assigned_at"),
        Rs.instant(rs, "unassigned_at"),
        rs.getString("how_assigned"),
        rs.getString("how_unassigned"),
        Rs.uuid(rs, "reassignment_id"));
  }

  /** True when the code ever had an owner (open or closed rows). */
  public static boolean hasHistory(Handle h, String tag) {
    return h.createQuery("SELECT COUNT(*) FROM asset_tag_history WHERE asset_tag = :t")
            .bind("t", tag)
            .mapTo(Integer.class)
            .one()
        > 0;
  }

  /** Every owner of {@code tag}, newest first. */
  public static List<Row> forCode(Handle h, String tag) {
    return h.createQuery(
            "SELECT "
                + ROW_COLS
                + " FROM asset_tag_history WHERE asset_tag = :t"
                + " ORDER BY assigned_at DESC, unassigned_at IS NULL DESC")
        .bind("t", tag)
        .map((rs, ctx) -> row(rs))
        .list();
  }

  /** Every code {@code itemId} ever had, newest first. */
  public static List<Row> forItem(Handle h, UUID itemId) {
    return h.createQuery(
            "SELECT "
                + ROW_COLS
                + " FROM asset_tag_history WHERE item_id = :i"
                + " ORDER BY assigned_at DESC, unassigned_at IS NULL DESC")
        .bind("i", itemId)
        .map((rs, ctx) -> row(rs))
        .list();
  }

  /** The open (current-owner) row of {@code tag}. */
  public static Optional<Row> open(Handle h, String tag) {
    return h.createQuery("SELECT " + ROW_COLS + " FROM asset_tag_history WHERE open_tag = :t")
        .bind("t", tag)
        .map((rs, ctx) -> row(rs))
        .findOne();
  }

  /** The row that was open when {@code tag} last lost its owner (for retired codes). */
  public static Optional<Row> lastClosed(Handle h, String tag) {
    return h.createQuery(
            "SELECT "
                + ROW_COLS
                + " FROM asset_tag_history WHERE asset_tag = :t AND unassigned_at IS NOT NULL"
                + " ORDER BY unassigned_at DESC LIMIT 1")
        .bind("t", tag)
        .map((rs, ctx) -> row(rs))
        .findOne();
  }

  /** Who owned {@code tag} at {@code when} (waiting scans, CSV import, LABEL-REASSIGN 6.3/6.7). */
  public static Optional<Row> ownerAt(Handle h, String tag, Instant when) {
    return h.createQuery(
            "SELECT "
                + ROW_COLS
                + " FROM asset_tag_history WHERE asset_tag = :t AND assigned_at <= :w"
                + " AND (unassigned_at IS NULL OR unassigned_at > :w)"
                + " ORDER BY assigned_at DESC LIMIT 1")
        .bind("t", tag)
        .bind("w", when)
        .map((rs, ctx) -> row(rs))
        .findOne();
  }

  /** When {@code tag} last changed owner after {@code since}, if it did. */
  public static Optional<Instant> changedOwnerAfter(Handle h, String tag, Instant since) {
    return h.createQuery(
            "SELECT MIN(unassigned_at) AS t FROM asset_tag_history WHERE asset_tag = :t"
                + " AND unassigned_at > :s")
        .bind("t", tag)
        .bind("s", since)
        .map((rs, ctx) -> Rs.instant(rs, "t"))
        .findOne()
        .filter(java.util.Objects::nonNull);
  }

  /**
   * Adds an open row for {@code tag} on {@code itemId} unless the code already has one (old
   * programs create items without history, so callers repair it on first touch).
   */
  public static void openIfMissing(
      Handle h, String tag, UUID itemId, String itemName, String how, UUID reassignmentId) {
    if (open(h, tag).isPresent()) {
      return;
    }
    insertOpen(h, tag, itemId, itemName, how, reassignmentId);
  }

  public static void insertOpen(
      Handle h, String tag, UUID itemId, String itemName, String how, UUID reassignmentId) {
    h.createUpdate(
            "INSERT INTO asset_tag_history (id, asset_tag, item_id, item_name, assigned_at,"
                + " how_assigned, reassignment_id)"
                + " VALUES (:id, :t, :i, :n, UTC_TIMESTAMP(6), :how, :r)")
        .bind("id", Ids.newId())
        .bind("t", tag)
        .bind("i", itemId)
        .bind(
            "n",
            itemName == null ? "" : itemName.length() > 120 ? itemName.substring(0, 120) : itemName)
        .bind("how", how)
        .bind("r", reassignmentId)
        .execute();
  }

  /** Closes the open row of {@code tag}; returns the number of rows closed (0 or 1). */
  public static int close(Handle h, String tag, String how, UUID reassignmentId) {
    return h.createUpdate(
            "UPDATE asset_tag_history SET unassigned_at = UTC_TIMESTAMP(6), how_unassigned = :how,"
                + " reassignment_id = COALESCE(reassignment_id, :r) WHERE open_tag = :t")
        .bind("t", tag)
        .bind("how", how)
        .bind("r", reassignmentId)
        .execute();
  }

  // ------------------------------------------------------------------ reassignments

  private static final String R_COLS =
      "r.id, r.mode, r.code, r.from_item_id, r.from_item_new_code, r.to_item_id,"
          + " r.to_item_old_code, r.to_item_old_code_fate, r.to_item_was_new, r.reason,"
          + " r.actor_id, u.username AS actor_name, r.source, r.created_at, r.undone_at,"
          + " r.undone_by, CAST(r.before_state AS CHAR) AS before_state";

  static Reassignment reassignment(ResultSet rs) throws SQLException {
    return new Reassignment(
        Rs.uuid(rs, "id"),
        rs.getString("mode"),
        rs.getString("code"),
        Rs.uuid(rs, "from_item_id"),
        rs.getString("from_item_new_code"),
        Rs.uuid(rs, "to_item_id"),
        rs.getString("to_item_old_code"),
        rs.getString("to_item_old_code_fate"),
        rs.getBoolean("to_item_was_new"),
        rs.getString("reason"),
        Rs.uuid(rs, "actor_id"),
        rs.getString("actor_name"),
        rs.getString("source"),
        Rs.instant(rs, "created_at"),
        Rs.instant(rs, "undone_at"),
        Rs.uuid(rs, "undone_by"),
        rs.getString("before_state"));
  }

  public static void insertReassignment(Handle h, Reassignment r, String host) {
    h.createUpdate(
            "INSERT INTO tag_reassignments (id, mode, code, from_item_id, from_item_new_code,"
                + " to_item_id, to_item_old_code, to_item_old_code_fate, to_item_was_new, reason,"
                + " actor_id, source, host, before_state)"
                + " VALUES (:id, :mode, :code, :from, :fromNew, :to, :toOld, :fate, :wasNew,"
                + " :reason, :actor, :source, :host, CAST(:before AS JSON))")
        .bind("id", r.id())
        .bind("mode", r.mode())
        .bind("code", r.code())
        .bind("from", r.fromItemId())
        .bind("fromNew", r.fromItemNewCode())
        .bind("to", r.toItemId())
        .bind("toOld", r.toItemOldCode())
        .bind("fate", r.toItemOldCodeFate())
        .bind("wasNew", r.toItemWasNew())
        .bind("reason", r.reason())
        .bind("actor", r.actorId())
        .bind("source", r.source())
        .bind("host", host)
        .bind("before", r.beforeState())
        .execute();
  }

  public static Optional<Reassignment> findReassignment(Handle h, UUID id, boolean lock) {
    return h.createQuery(
            "SELECT "
                + R_COLS
                + " FROM tag_reassignments r LEFT JOIN app_users u ON u.id = r.actor_id"
                + " WHERE r.id = :id"
                + (lock ? " FOR UPDATE" : ""))
        .bind("id", id)
        .map((rs, ctx) -> reassignment(rs))
        .findOne();
  }

  /** Reassignments that involved {@code code} (as the moved code, a new code or an old code). */
  public static List<Reassignment> forCodeReassignments(Handle h, String code) {
    return h.createQuery(
            "SELECT "
                + R_COLS
                + " FROM tag_reassignments r LEFT JOIN app_users u ON u.id = r.actor_id"
                + " WHERE r.code = :c OR r.from_item_new_code = :c OR r.to_item_old_code = :c"
                + " ORDER BY r.created_at DESC")
        .bind("c", code)
        .map((rs, ctx) -> reassignment(rs))
        .list();
  }

  /** Reassignments that involved {@code itemId}, newest first. */
  public static List<Reassignment> forItemReassignments(Handle h, UUID itemId) {
    return h.createQuery(
            "SELECT "
                + R_COLS
                + " FROM tag_reassignments r LEFT JOIN app_users u ON u.id = r.actor_id"
                + " WHERE r.from_item_id = :i OR r.to_item_id = :i ORDER BY r.created_at DESC")
        .bind("i", itemId)
        .map((rs, ctx) -> reassignment(rs))
        .list();
  }

  public static int markUndone(Handle h, UUID id, UUID by) {
    return h.createUpdate(
            "UPDATE tag_reassignments SET undone_at = UTC_TIMESTAMP(6), undone_by = :by"
                + " WHERE id = :id AND undone_at IS NULL")
        .bind("id", id)
        .bind("by", by)
        .execute();
  }
}
