package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.SavedView;
import dev.homelabinv.core.util.Json;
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

/** saved_views (SPEC 10.4). */
@RegisterRowMapper(SavedViewDao.Mapper.class)
public interface SavedViewDao {
  String COLS =
      "id, user_id, name, query, CAST(columns AS CHAR) AS columns, sort, is_pinned, version";

  /** Shared views plus the user's own. */
  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM saved_views WHERE deleted_at IS NULL"
          + " AND (user_id IS NULL OR user_id = :u) ORDER BY user_id IS NOT NULL, name")
  List<SavedView> visibleTo(@Bind("u") UUID userId);

  @SqlQuery("SELECT " + COLS + " FROM saved_views WHERE id = :id AND deleted_at IS NULL")
  Optional<SavedView> findById(@Bind("id") UUID id);

  @SqlUpdate(
      "INSERT INTO saved_views (id, user_id, name, query, columns, sort, is_pinned, created_by,"
          + " updated_by) VALUES (:id, :u, :n, :q, CAST(:c AS JSON), :s, :p, :by, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("u") UUID userId,
      @Bind("n") String name,
      @Bind("q") String query,
      @Bind("c") String columnsJson,
      @Bind("s") String sort,
      @Bind("p") boolean pinned,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE saved_views SET name = :n, query = :q, columns = CAST(:c AS JSON), sort = :s,"
          + " is_pinned = :p, updated_by = :by, version = version + 1"
          + " WHERE id = :id AND version = :v AND deleted_at IS NULL")
  int update(
      @Bind("id") UUID id,
      @Bind("v") int version,
      @Bind("n") String name,
      @Bind("q") String query,
      @Bind("c") String columnsJson,
      @Bind("s") String sort,
      @Bind("p") boolean pinned,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE saved_views SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by WHERE id = :id")
  int softDelete(@Bind("id") UUID id, @Bind("by") UUID by);

  /** Maps a row. */
  final class Mapper implements RowMapper<SavedView> {
    @Override
    public SavedView map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new SavedView(
          Rs.uuid(rs, "id"),
          Rs.uuid(rs, "user_id"),
          rs.getString("name"),
          rs.getString("query"),
          Json.readStringList(rs.getString("columns")),
          rs.getString("sort"),
          rs.getBoolean("is_pinned"),
          rs.getInt("version"));
    }
  }
}
