package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.Manufacturer;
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

/** manufacturers (SPEC 2.6). */
@RegisterRowMapper(ManufacturerDao.Mapper.class)
public interface ManufacturerDao {
  String COLS = "id, name, website, support_url, support_phone, notes, version";

  @SqlQuery("SELECT " + COLS + " FROM manufacturers WHERE deleted_at IS NULL ORDER BY name")
  List<Manufacturer> list();

  @SqlQuery("SELECT " + COLS + " FROM manufacturers WHERE id = :id AND deleted_at IS NULL")
  Optional<Manufacturer> findById(@Bind("id") UUID id);

  @SqlQuery("SELECT " + COLS + " FROM manufacturers WHERE name = :n AND deleted_at IS NULL")
  Optional<Manufacturer> findByName(@Bind("n") String name);

  @SqlUpdate(
      "INSERT INTO manufacturers (id, name, website, created_by, updated_by)"
          + " VALUES (:id, :n, :w, :by, :by)")
  void insert(
      @Bind("id") UUID id, @Bind("n") String name, @Bind("w") String website, @Bind("by") UUID by);

  /** Maps a row. */
  final class Mapper implements RowMapper<Manufacturer> {
    @Override
    public Manufacturer map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Manufacturer(
          Rs.uuid(rs, "id"),
          rs.getString("name"),
          rs.getString("website"),
          rs.getString("support_url"),
          rs.getString("support_phone"),
          rs.getString("notes"),
          rs.getInt("version"));
    }
  }
}
