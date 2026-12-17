package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.Printer;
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

/** printers (SPEC 2.12, 6.3). */
@RegisterRowMapper(PrinterDao.Mapper.class)
public interface PrinterDao {
  String COLS =
      "id, name, driver, connection, model, media, dpi, agent_name, is_default, CAST(settings AS CHAR) AS settings, version";

  @SqlQuery(
      "SELECT " + COLS + " FROM printers WHERE deleted_at IS NULL ORDER BY is_default DESC, name")
  List<Printer> list();

  @SqlQuery("SELECT " + COLS + " FROM printers WHERE id = :id AND deleted_at IS NULL")
  Optional<Printer> findById(@Bind("id") UUID id);

  @SqlQuery("SELECT " + COLS + " FROM printers WHERE name = :n AND deleted_at IS NULL")
  Optional<Printer> findByName(@Bind("n") String name);

  @SqlQuery("SELECT " + COLS + " FROM printers WHERE agent_name = :a AND deleted_at IS NULL")
  List<Printer> forAgent(@Bind("a") String agentName);

  @SqlUpdate(
      "INSERT INTO printers (id, name, driver, connection, model, media, dpi, agent_name, is_default, settings, created_by, updated_by)"
          + " VALUES (:id, :n, :d, :c, :mo, :me, :dpi, :a, :def, CAST(:s AS JSON), :by, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("n") String name,
      @Bind("d") String driver,
      @Bind("c") String connection,
      @Bind("mo") String model,
      @Bind("me") String media,
      @Bind("dpi") int dpi,
      @Bind("a") String agent,
      @Bind("def") boolean isDefault,
      @Bind("s") String settings,
      @Bind("by") UUID by);

  @SqlUpdate(
      "UPDATE printers SET name = :n, driver = :d, connection = :c, model = :mo, media = :me, dpi = :dpi, agent_name = :a,"
          + " is_default = :def, settings = CAST(:s AS JSON), updated_by = :by, version = version + 1"
          + " WHERE id = :id AND version = :v AND deleted_at IS NULL")
  int update(
      @Bind("id") UUID id,
      @Bind("v") int version,
      @Bind("n") String name,
      @Bind("d") String driver,
      @Bind("c") String connection,
      @Bind("mo") String model,
      @Bind("me") String media,
      @Bind("dpi") int dpi,
      @Bind("a") String agent,
      @Bind("def") boolean isDefault,
      @Bind("s") String settings,
      @Bind("by") UUID by);

  @SqlUpdate("UPDATE printers SET is_default = FALSE WHERE id <> :id AND is_default = TRUE")
  int clearDefaultExcept(@Bind("id") UUID id);

  /** Maps a row. */
  final class Mapper implements RowMapper<Printer> {
    @Override
    public Printer map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Printer(
          Rs.uuid(rs, "id"),
          rs.getString("name"),
          rs.getString("driver"),
          rs.getString("connection"),
          rs.getString("model"),
          rs.getString("media"),
          rs.getInt("dpi"),
          rs.getString("agent_name"),
          rs.getBoolean("is_default"),
          Json.readMap(rs.getString("settings")),
          rs.getInt("version"));
    }
  }
}
