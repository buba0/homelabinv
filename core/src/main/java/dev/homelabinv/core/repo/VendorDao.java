package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.Vendor;
import dev.homelabinv.core.domain.VendorKind;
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

/** vendors (SPEC 2.6). */
@RegisterRowMapper(VendorDao.Mapper.class)
public interface VendorDao {
  String COLS = "id, name, website, kind, contact, notes, version";

  @SqlQuery("SELECT " + COLS + " FROM vendors WHERE deleted_at IS NULL ORDER BY name")
  List<Vendor> list();

  @SqlQuery("SELECT " + COLS + " FROM vendors WHERE id = :id AND deleted_at IS NULL")
  Optional<Vendor> findById(@Bind("id") UUID id);

  @SqlQuery("SELECT " + COLS + " FROM vendors WHERE name = :n AND deleted_at IS NULL")
  Optional<Vendor> findByName(@Bind("n") String name);

  @SqlUpdate(
      "INSERT INTO vendors (id, name, website, kind, created_by, updated_by)"
          + " VALUES (:id, :n, :w, :k, :by, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("n") String name,
      @Bind("w") String website,
      @Bind("k") String kind,
      @Bind("by") UUID by);

  /** Maps a row. */
  final class Mapper implements RowMapper<Vendor> {
    @Override
    public Vendor map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Vendor(
          Rs.uuid(rs, "id"),
          rs.getString("name"),
          rs.getString("website"),
          VendorKind.fromDb(rs.getString("kind")),
          rs.getString("contact"),
          rs.getString("notes"),
          rs.getInt("version"));
    }
  }
}
