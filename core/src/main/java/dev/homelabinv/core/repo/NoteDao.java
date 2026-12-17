package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.Note;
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

/** notes (SPEC 2.11, 9.1). */
@RegisterRowMapper(NoteDao.Mapper.class)
public interface NoteDao {
  String COLS =
      "n.id, n.item_id, n.location_id, n.kind, n.body, n.pinned, n.created_at, n.updated_at,"
          + " n.created_by, COALESCE(u.display_name, u.username) AS author, n.version";

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM notes n LEFT JOIN app_users u ON u.id = n.created_by"
          + " WHERE n.item_id = :i AND n.deleted_at IS NULL ORDER BY n.pinned DESC, n.created_at DESC")
  List<Note> forItem(@Bind("i") UUID itemId);

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM notes n LEFT JOIN app_users u ON u.id = n.created_by"
          + " WHERE n.location_id = :l AND n.deleted_at IS NULL ORDER BY n.pinned DESC, n.created_at DESC")
  List<Note> forLocation(@Bind("l") UUID locationId);

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM notes n LEFT JOIN app_users u ON u.id = n.created_by"
          + " WHERE n.id = :id AND n.deleted_at IS NULL")
  Optional<Note> findById(@Bind("id") UUID id);

  /**
   * Notes whose text mentions an asset tag as #TAG. Superseded by {@link #mentioningItem} (stored
   * mentions survive a reassignment); kept for older callers.
   */
  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM notes n LEFT JOIN app_users u ON u.id = n.created_by"
          + " WHERE n.deleted_at IS NULL AND n.body LIKE CONCAT('%#', :tag, '%')"
          + " ORDER BY n.created_at DESC LIMIT 50")
  List<Note> mentioning(@Bind("tag") String assetTag);

  /** Notes whose stored mentions point at an item (LABEL-REASSIGN 6.1 backlinks). */
  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM notes n LEFT JOIN app_users u ON u.id = n.created_by"
          + " WHERE n.deleted_at IS NULL"
          + " AND n.id IN (SELECT nm.note_id FROM note_mentions nm WHERE nm.item_id = :i)"
          + " ORDER BY n.created_at DESC LIMIT 50")
  List<Note> mentioningItem(@Bind("i") UUID itemId);

  @SqlUpdate(
      "INSERT INTO notes (id, item_id, location_id, kind, body, pinned, created_by, updated_by)"
          + " VALUES (:id, :i, :l, :k, :b, :p, :by, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("i") UUID itemId,
      @Bind("l") UUID locationId,
      @Bind("k") String kind,
      @Bind("b") String body,
      @Bind("p") boolean pinned,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE notes SET kind = :k, body = :b, pinned = :p, updated_by = :by, version = version + 1"
          + " WHERE id = :id AND version = :v AND deleted_at IS NULL")
  int update(
      @Bind("id") UUID id,
      @Bind("v") int version,
      @Bind("k") String kind,
      @Bind("b") String body,
      @Bind("p") boolean pinned,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE notes SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by, version = version + 1"
          + " WHERE id = :id AND version = :v AND deleted_at IS NULL")
  int softDelete(@Bind("id") UUID id, @Bind("v") int version, @Bind("by") UUID by);

  /** Maps a row. */
  final class Mapper implements RowMapper<Note> {
    @Override
    public Note map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Note(
          Rs.uuid(rs, "id"),
          Rs.uuid(rs, "item_id"),
          Rs.uuid(rs, "location_id"),
          rs.getString("kind"),
          rs.getString("body"),
          rs.getBoolean("pinned"),
          Rs.instant(rs, "created_at"),
          Rs.instant(rs, "updated_at"),
          Rs.uuid(rs, "created_by"),
          rs.getString("author"),
          rs.getInt("version"));
    }
  }
}
