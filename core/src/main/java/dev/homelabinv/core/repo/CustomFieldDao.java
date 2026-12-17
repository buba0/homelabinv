package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldType;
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

/** custom_field_defs (SPEC 2.3). */
@RegisterRowMapper(CustomFieldDao.Mapper.class)
public interface CustomFieldDao {
  String COLS =
      "id, category_id, field_key, label, type, unit, CAST(options AS CHAR) AS options, required,"
          + " show_on_label, show_in_list, sort_order, version,"
          + " CAST(default_value AS CHAR) AS default_value, group_name, help_text, show_on_create,"
          + " type_id";

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM custom_field_defs"
          + " WHERE category_id = :c AND deleted_at IS NULL ORDER BY sort_order, field_key")
  List<CustomFieldDef> forCategory(@Bind("c") UUID categoryId);

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM custom_field_defs WHERE deleted_at IS NULL"
          + " ORDER BY category_id, sort_order, field_key")
  List<CustomFieldDef> all();

  @SqlQuery("SELECT " + COLS + " FROM custom_field_defs WHERE id = :id AND deleted_at IS NULL")
  Optional<CustomFieldDef> findById(@Bind("id") UUID id);

  @SqlUpdate(
      "INSERT INTO custom_field_defs (id, category_id, field_key, label, type, unit, options,"
          + " required, show_on_label, show_in_list, sort_order, default_value, group_name,"
          + " help_text, show_on_create, type_id, created_by, updated_by)"
          + " VALUES (:id, :c, :k, :label, :type, :unit, CAST(:options AS JSON), :req, :lbl,"
          + " :lst, :sort, CAST(:dflt AS JSON), :grp, :help, :create, :typeId, :by, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("c") UUID categoryId,
      @Bind("k") String key,
      @Bind("label") String label,
      @Bind("type") String type,
      @Bind("unit") String unit,
      @Bind("options") String optionsJson,
      @Bind("req") boolean required,
      @Bind("lbl") boolean showOnLabel,
      @Bind("lst") boolean showInList,
      @Bind("sort") int sortOrder,
      @Bind("dflt") String defaultJson,
      @Bind("grp") String group,
      @Bind("help") String help,
      @Bind("create") boolean showOnCreate,
      @Bind("typeId") UUID typeId,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE custom_field_defs SET label = :label, type = :type, unit = :unit,"
          + " options = CAST(:options AS JSON), required = :req, show_on_label = :lbl,"
          + " show_in_list = :lst, sort_order = :sort, default_value = CAST(:dflt AS JSON),"
          + " group_name = :grp, help_text = :help, show_on_create = :create, type_id = :typeId,"
          + " updated_by = :by, version = version + 1"
          + " WHERE id = :id AND version = :v AND deleted_at IS NULL")
  int update(
      @Bind("id") UUID id,
      @Bind("v") int version,
      @Bind("label") String label,
      @Bind("type") String type,
      @Bind("unit") String unit,
      @Bind("options") String optionsJson,
      @Bind("req") boolean required,
      @Bind("lbl") boolean showOnLabel,
      @Bind("lst") boolean showInList,
      @Bind("sort") int sortOrder,
      @Bind("dflt") String defaultJson,
      @Bind("grp") String group,
      @Bind("help") String help,
      @Bind("create") boolean showOnCreate,
      @Bind("typeId") UUID typeId,
      @Bind("by") UUID by);

  /** Sort order only (dragging fields in the category editor, FIXES F-01). */
  @SqlUpdate(
      "UPDATE custom_field_defs SET sort_order = :sort, group_name = :grp, updated_by = :by,"
          + " version = version + 1 WHERE id = :id AND deleted_at IS NULL")
  int place(
      @Bind("id") UUID id,
      @Bind("sort") int sortOrder,
      @Bind("grp") String group,
      @Bind("by") UUID by);

  /** Hard delete: the definition goes, values stay in items.custom (ignored when unknown). */
  @SqlUpdate("DELETE FROM custom_field_defs WHERE id = :id")
  int delete(@Bind("id") UUID id);

  /** Maps a row. */
  final class Mapper implements RowMapper<CustomFieldDef> {
    @Override
    public CustomFieldDef map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new CustomFieldDef(
          Rs.uuid(rs, "id"),
          Rs.uuid(rs, "category_id"),
          rs.getString("field_key"),
          rs.getString("label"),
          FieldType.fromDb(rs.getString("type")),
          rs.getString("unit"),
          Json.readStringList(rs.getString("options")),
          rs.getBoolean("required"),
          rs.getBoolean("show_on_label"),
          rs.getBoolean("show_in_list"),
          rs.getInt("sort_order"),
          rs.getInt("version"),
          defaultValue(rs.getString("default_value")),
          rs.getString("group_name"),
          rs.getString("help_text"),
          rs.getBoolean("show_on_create"),
          Rs.uuid(rs, "type_id"));
    }
  }

  /** default_value JSON → a string, number, boolean or list (null when unset). */
  static Object defaultValue(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      Object v = dev.homelabinv.core.util.Json.MAPPER.readValue(json, Object.class);
      return v instanceof Double d ? java.math.BigDecimal.valueOf(d) : v;
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      return null;
    }
  }
}
