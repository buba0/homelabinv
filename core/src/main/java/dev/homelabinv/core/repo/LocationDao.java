package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackNumbering;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.KeyColumn;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.config.ValueColumn;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** locations (SPEC 2.4, 4). Paths are lower-case hex ids joined by '/'. */
@RegisterRowMapper(LocationDao.Mapper.class)
public interface LocationDao {
  String COLS =
      "id, name, short_code, code, type, kind, parent_id, path, depth, rack_units, rack_numbering,"
          + " address, is_offsite, photo_id, notes, version, deleted_at";

  @SqlQuery("SELECT " + COLS + " FROM locations WHERE id = :id AND deleted_at IS NULL")
  Optional<Location> findById(@Bind("id") UUID id);

  /** Locks the row (rack overlap rule 4, path rebuilds). */
  @SqlQuery("SELECT " + COLS + " FROM locations WHERE id = :id AND deleted_at IS NULL FOR UPDATE")
  Optional<Location> lock(@Bind("id") UUID id);

  @SqlQuery("SELECT " + COLS + " FROM locations WHERE code = :c AND deleted_at IS NULL")
  Optional<Location> findByCode(@Bind("c") String code);

  @SqlQuery("SELECT " + COLS + " FROM locations WHERE deleted_at IS NULL ORDER BY code")
  List<Location> list();

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM locations WHERE parent_id = :p AND deleted_at IS NULL"
          + " ORDER BY name")
  List<Location> children(@Bind("p") UUID parentId);

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM locations WHERE path LIKE CONCAT(:path, '%') AND id <> :id"
          + " AND deleted_at IS NULL ORDER BY depth, code")
  List<Location> descendants(@Bind("id") UUID id, @Bind("path") String path);

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM locations WHERE type = 'rack' AND deleted_at IS NULL"
          + " ORDER BY code")
  List<Location> racks();

  @SqlQuery(
      "SELECT " + COLS + " FROM locations WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC")
  List<Location> deleted();

  @SqlQuery("SELECT COUNT(*) FROM locations WHERE parent_id = :p AND deleted_at IS NULL")
  int childCount(@Bind("p") UUID parentId);

  @SqlQuery("SELECT COUNT(*) FROM items WHERE location_id = :l AND deleted_at IS NULL")
  int directItemCount(@Bind("l") UUID locationId);

  /** Item count per location id (direct only). */
  @SqlQuery(
      "SELECT location_id AS k, COUNT(*) AS v FROM items WHERE deleted_at IS NULL"
          + " AND location_id IS NOT NULL AND archived = FALSE GROUP BY location_id")
  @KeyColumn("k")
  @ValueColumn("v")
  Map<UUID, Integer> itemCounts();

  @SqlQuery(
      "SELECT COUNT(*) FROM locations WHERE parent_id <=> :p AND name = :n AND id <> :id"
          + " AND deleted_at IS NULL")
  int siblingsNamed(@Bind("p") UUID parentId, @Bind("n") String name, @Bind("id") UUID selfId);

  @SqlUpdate(
      "INSERT INTO locations (id, name, short_code, code, type, kind, parent_id, path, depth,"
          + " rack_units, rack_numbering, address, is_offsite, notes, created_by, updated_by)"
          + " VALUES (:id, :name, :sc, :code, :type, :kind, :parent, :path, :depth, :ru, :rn, :addr,"
          + " :off, :notes, :by, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("name") String name,
      @Bind("sc") String shortCode,
      @Bind("code") String code,
      @Bind("type") String type,
      @Bind("kind") String kind,
      @Bind("parent") UUID parentId,
      @Bind("path") String path,
      @Bind("depth") int depth,
      @Bind("ru") Integer rackUnits,
      @Bind("rn") String rackNumbering,
      @Bind("addr") String address,
      @Bind("off") boolean offsite,
      @Bind("notes") String notes,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE locations SET name = :name, short_code = :sc, code = :code, type = :type,"
          + " kind = :kind, parent_id = :parent, path = :path, depth = :depth, rack_units = :ru,"
          + " rack_numbering = :rn, address = :addr, is_offsite = :off, notes = :notes,"
          + " photo_id = :photo, updated_by = :by, version = version + 1"
          + " WHERE id = :id AND version = :v AND deleted_at IS NULL")
  int update(
      @Bind("id") UUID id,
      @Bind("v") int version,
      @Bind("name") String name,
      @Bind("sc") String shortCode,
      @Bind("code") String code,
      @Bind("type") String type,
      @Bind("kind") String kind,
      @Bind("parent") UUID parentId,
      @Bind("path") String path,
      @Bind("depth") int depth,
      @Bind("ru") Integer rackUnits,
      @Bind("rn") String rackNumbering,
      @Bind("addr") String address,
      @Bind("off") boolean offsite,
      @Bind("notes") String notes,
      @Bind("photo") UUID photoId,
      @Bind("by") UUID by);

  /**
   * SPEC 3 rule 1: rewrites the path prefix and code prefix of every descendant, and shifts depth.
   * Codes start with the old code + '-', so the prefix swap is exact.
   */
  @SqlUpdate(
      "UPDATE locations SET path = CONCAT(:newPath, SUBSTRING(path, :oldPathLen + 1)),"
          + " code = CONCAT(:newCode, SUBSTRING(code, :oldCodeLen + 1)),"
          + " depth = depth + :depthDelta, updated_by = :by, version = version + 1"
          + " WHERE path LIKE CONCAT(:oldPath, '%') AND path <> :oldPath")
  int rebuildDescendants(
      @Bind("oldPath") String oldPath,
      @Bind("oldPathLen") int oldPathLength,
      @Bind("newPath") String newPath,
      @Bind("oldCodeLen") int oldCodeLength,
      @Bind("newCode") String newCode,
      @Bind("depthDelta") int depthDelta,
      @Bind("by") UUID by);

  @SqlQuery(
      "SELECT COALESCE(MAX(depth), 0) FROM locations WHERE path LIKE CONCAT(:path, '%')"
          + " AND deleted_at IS NULL")
  int maxDepthUnder(@Bind("path") String path);

  @SqlUpdate(
      "UPDATE locations SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by,"
          + " version = version + 1 WHERE id = :id AND version = :v AND deleted_at IS NULL")
  int softDelete(@Bind("id") UUID id, @Bind("v") int version, @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE locations SET deleted_at = NULL, updated_by = :by, version = version + 1"
          + " WHERE id = :id AND deleted_at IS NOT NULL")
  int restore(@Bind("id") UUID id, @Bind("by") UUID by);

  @SqlQuery("SELECT " + COLS + " FROM locations WHERE id = :id")
  Optional<Location> findAnyById(@Bind("id") UUID id);

  /** Maps a row. */
  final class Mapper implements RowMapper<Location> {
    @Override
    public Location map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Location(
          Rs.uuid(rs, "id"),
          rs.getString("name"),
          rs.getString("short_code"),
          rs.getString("code"),
          LocationType.fromColumns(rs.getString("type"), rs.getString("kind")),
          Rs.uuid(rs, "parent_id"),
          rs.getString("path"),
          rs.getInt("depth"),
          Rs.integer(rs, "rack_units"),
          RackNumbering.fromDb(rs.getString("rack_numbering")),
          rs.getString("address"),
          rs.getBoolean("is_offsite"),
          Rs.uuid(rs, "photo_id"),
          rs.getString("notes"),
          rs.getInt("version"),
          Rs.instant(rs, "deleted_at"));
    }
  }
}
