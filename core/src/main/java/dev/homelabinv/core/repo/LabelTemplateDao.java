package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.LabelTemplate;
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

/** label_templates (SPEC 6.4). */
@RegisterRowMapper(LabelTemplateDao.Mapper.class)
public interface LabelTemplateDao {
  String COLS =
      "id, name, target, printer_family, media, width_mm, height_mm, CAST(layout AS CHAR) AS layout, is_builtin, version";

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM label_templates WHERE deleted_at IS NULL ORDER BY printer_family, name")
  List<LabelTemplate> list();

  @SqlQuery("SELECT " + COLS + " FROM label_templates WHERE id = :id AND deleted_at IS NULL")
  Optional<LabelTemplate> findById(@Bind("id") UUID id);

  @SqlQuery("SELECT " + COLS + " FROM label_templates WHERE name = :n AND deleted_at IS NULL")
  Optional<LabelTemplate> findByName(@Bind("n") String name);

  @SqlUpdate(
      "INSERT INTO label_templates (id, name, target, printer_family, media, width_mm, height_mm, layout, is_builtin, created_by, updated_by)"
          + " VALUES (:id, :n, :t, :f, :m, :w, :h, CAST(:l AS JSON), FALSE, :by, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("n") String name,
      @Bind("t") String target,
      @Bind("f") String family,
      @Bind("m") String media,
      @Bind("w") java.math.BigDecimal widthMm,
      @Bind("h") java.math.BigDecimal heightMm,
      @Bind("l") String layout,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE label_templates SET name = :n, media = :m, width_mm = :w, height_mm = :h, layout = CAST(:l AS JSON),"
          + " updated_by = :by, version = version + 1 WHERE id = :id AND version = :v AND is_builtin = FALSE AND deleted_at IS NULL")
  int update(
      @Bind("id") UUID id,
      @Bind("v") int version,
      @Bind("n") String name,
      @Bind("m") String media,
      @Bind("w") java.math.BigDecimal widthMm,
      @Bind("h") java.math.BigDecimal heightMm,
      @Bind("l") String layout,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE label_templates SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by WHERE id = :id AND is_builtin = FALSE")
  int softDelete(@Bind("id") UUID id, @Bind("by") UUID by);

  /** Maps a row. */
  final class Mapper implements RowMapper<LabelTemplate> {
    @Override
    public LabelTemplate map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new LabelTemplate(
          Rs.uuid(rs, "id"),
          rs.getString("name"),
          rs.getString("target"),
          rs.getString("printer_family"),
          rs.getString("media"),
          rs.getBigDecimal("width_mm"),
          rs.getBigDecimal("height_mm"),
          rs.getString("layout"),
          rs.getBoolean("is_builtin"),
          rs.getInt("version"));
    }
  }
}
