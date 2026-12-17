package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.Category;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** categories (SPEC 2.2). */
@RegisterRowMapper(CategoryDao.Mapper.class)
public interface CategoryDao {
  String COLS =
      "id, name, parent_id, icon, color, tag_prefix, is_consumable, requires_serial,"
          + " default_template_dymo_id, default_template_zebra_id, version,"
          + " CAST(builtin_fields AS CHAR) AS builtin_fields, types_required, types_multiple";

  @SqlQuery("SELECT " + COLS + " FROM categories WHERE deleted_at IS NULL ORDER BY name")
  List<Category> list();

  @SqlQuery("SELECT " + COLS + " FROM categories WHERE id = :id AND deleted_at IS NULL")
  Optional<Category> findById(@Bind("id") UUID id);

  @SqlQuery("SELECT " + COLS + " FROM categories WHERE name = :n AND deleted_at IS NULL")
  Optional<Category> findByName(@Bind("n") String name);

  @SqlQuery("SELECT COUNT(*) FROM items WHERE category_id = :id AND deleted_at IS NULL")
  int itemCount(@Bind("id") UUID id);

  @SqlQuery("SELECT COUNT(*) FROM categories WHERE parent_id = :id AND deleted_at IS NULL")
  int childCount(@Bind("id") UUID id);

  @SqlUpdate(
      "INSERT INTO categories (id, name, parent_id, icon, color, tag_prefix, is_consumable,"
          + " requires_serial, default_template_dymo_id, default_template_zebra_id,"
          + " builtin_fields, types_required, types_multiple, created_by, updated_by)"
          + " VALUES (:id, :name, :parentId, :icon, :color, :tagPrefix, :consumable,"
          + " :requiresSerial, :defaultTemplateDymoId, :defaultTemplateZebraId,"
          + " CAST(:builtin AS JSON), :typesRequired, :typesMultiple, :by, :by)")
  void insert(@BindMethods Category c, @Bind("builtin") String builtinJson, @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE categories SET name = :name, parent_id = :parentId, icon = :icon, color = :color,"
          + " tag_prefix = :tagPrefix, is_consumable = :consumable,"
          + " requires_serial = :requiresSerial,"
          + " default_template_dymo_id = :defaultTemplateDymoId,"
          + " default_template_zebra_id = :defaultTemplateZebraId,"
          + " builtin_fields = CAST(:builtin AS JSON), types_required = :typesRequired,"
          + " types_multiple = :typesMultiple,"
          + " updated_by = :by, version = version + 1"
          + " WHERE id = :id AND version = :version AND deleted_at IS NULL")
  int update(@BindMethods Category c, @Bind("builtin") String builtinJson, @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE categories SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by,"
          + " version = version + 1 WHERE id = :id AND version = :v AND deleted_at IS NULL")
  int softDelete(@Bind("id") UUID id, @Bind("v") int version, @Bind("by") UUID by);

  /** Maps a row. */
  final class Mapper implements RowMapper<Category> {
    @Override
    public Category map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Category(
          Rs.uuid(rs, "id"),
          rs.getString("name"),
          Rs.uuid(rs, "parent_id"),
          rs.getString("icon"),
          rs.getString("color"),
          rs.getString("tag_prefix"),
          rs.getBoolean("is_consumable"),
          rs.getBoolean("requires_serial"),
          Rs.uuid(rs, "default_template_dymo_id"),
          Rs.uuid(rs, "default_template_zebra_id"),
          rs.getInt("version"),
          builtin(rs.getString("builtin_fields")),
          rs.getBoolean("types_required"),
          rs.getBoolean("types_multiple"));
    }
  }

  /** builtin_fields JSON → key → mode text (unknown values are dropped). */
  static java.util.Map<String, String> builtin(String json) {
    java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
    if (json == null || json.isBlank()) {
      return out;
    }
    dev.homelabinv.core.util.Json.readMap(json)
        .forEach(
            (k, v) -> {
              if (v instanceof String s && dev.homelabinv.core.domain.FieldMode.fromDb(s) != null) {
                out.put(k, s);
              }
            });
    return out;
  }
}
