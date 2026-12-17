package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.Tag;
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
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** tags and item_tags (SPEC 2.6). */
@RegisterRowMapper(TagDao.Mapper.class)
public interface TagDao {
  @SqlQuery("SELECT id, name, color FROM tags WHERE name = :n AND deleted_at IS NULL")
  Optional<Tag> findByName(@Bind("n") String name);

  @SqlQuery("SELECT id, name, color FROM tags WHERE deleted_at IS NULL ORDER BY name")
  List<Tag> list();

  @SqlQuery(
      "SELECT t.name FROM item_tags it JOIN tags t ON t.id = it.tag_id"
          + " WHERE it.item_id = :i ORDER BY t.name")
  List<String> namesFor(@Bind("i") UUID itemId);

  /** item id → comma-joined tag names, for lists. */
  @SqlQuery(
      "SELECT it.item_id AS k, GROUP_CONCAT(t.name ORDER BY t.name SEPARATOR ',') AS v"
          + " FROM item_tags it JOIN tags t ON t.id = it.tag_id WHERE it.item_id IN (<ids>)"
          + " GROUP BY it.item_id")
  @KeyColumn("k")
  @ValueColumn("v")
  Map<UUID, String> namesForItems(@BindList("ids") List<UUID> itemIds);

  @SqlUpdate(
      "INSERT INTO tags (id, name, color, created_by, updated_by) VALUES (:id, :n, :c, :by, :by)")
  void insert(
      @Bind("id") UUID id, @Bind("n") String name, @Bind("c") String color, @Bind("by") UUID by);

  @SqlUpdate("INSERT IGNORE INTO item_tags (item_id, tag_id) VALUES (:i, :t)")
  int link(@Bind("i") UUID itemId, @Bind("t") UUID tagId);

  @SqlUpdate("DELETE FROM item_tags WHERE item_id = :i AND tag_id = :t")
  int unlink(@Bind("i") UUID itemId, @Bind("t") UUID tagId);

  /** Maps a row. */
  final class Mapper implements RowMapper<Tag> {
    @Override
    public Tag map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Tag(Rs.uuid(rs, "id"), rs.getString("name"), rs.getString("color"));
    }
  }
}
