package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** app_users: HomelabInv's own row per person (SPEC 2.13). */
@RegisterRowMapper(AppUserDao.Mapper.class)
public interface AppUserDao {
  String COLS = "id, auth_user_id, username, display_name, role, active, last_login_at, version";

  @SqlQuery(
      "SELECT "
          + COLS
          + " FROM app_users WHERE auth_user_id = :a AND auth_source = :s AND deleted_at IS NULL")
  Optional<AppUser> findByAuthId(@Bind("s") String authSource, @Bind("a") long authUserId);

  /** {@code builtin} or {@code external} (V18). */
  @SqlQuery("SELECT auth_source FROM app_users WHERE id = :id")
  Optional<String> authSource(@Bind("id") UUID id);

  @SqlQuery("SELECT " + COLS + " FROM app_users WHERE id = :id AND deleted_at IS NULL")
  Optional<AppUser> findById(@Bind("id") UUID id);

  @SqlQuery("SELECT " + COLS + " FROM app_users WHERE username = :u AND deleted_at IS NULL")
  Optional<AppUser> findByUsername(@Bind("u") String username);

  @SqlQuery("SELECT " + COLS + " FROM app_users WHERE deleted_at IS NULL ORDER BY username")
  List<AppUser> list();

  /** Includes soft-deleted rows: "app_users is empty" means nobody was ever set up. */
  @SqlQuery("SELECT COUNT(*) FROM app_users")
  int countAll();

  @SqlQuery(
      "SELECT COUNT(*) FROM app_users"
          + " WHERE role = 'admin' AND active = TRUE AND deleted_at IS NULL")
  int countActiveAdmins();

  /** Active admins with logins of one kind ({@code builtin} or {@code external}). */
  @SqlQuery(
      "SELECT COUNT(*) FROM app_users WHERE role = 'admin' AND active = TRUE"
          + " AND deleted_at IS NULL AND auth_source = :s")
  int countActiveAdminsOf(@Bind("s") String authSource);

  @SqlUpdate(
      "INSERT INTO app_users (id, auth_user_id, auth_source, username, role, active,"
          + " last_login_at, created_by, updated_by)"
          + " VALUES (:id, :a, :s, :u, :role, TRUE, :login, :by, :by)")
  void insert(
      @Bind("id") UUID id,
      @Bind("a") long authUserId,
      @Bind("s") String authSource,
      @Bind("u") String username,
      @Bind("role") String role,
      @Bind("login") Timestamp lastLoginAt,
      @Bind("by") UUID createdBy);

  /** Login bookkeeping. Not a user edit, so it doesn't bump {@code version}. */
  @SqlUpdate(
      "UPDATE app_users SET username = :u, last_login_at = UTC_TIMESTAMP(6)"
          + " WHERE id = :id AND deleted_at IS NULL")
  int recordLogin(@Bind("id") UUID id, @Bind("u") String username);

  @SqlUpdate(
      "UPDATE app_users SET role = :role, active = :active, display_name = :dn,"
          + " updated_by = :by, version = version + 1"
          + " WHERE id = :id AND version = :v AND deleted_at IS NULL")
  int update(
      @Bind("id") UUID id,
      @Bind("v") int version,
      @Bind("role") String role,
      @Bind("active") boolean active,
      @Bind("dn") String displayName,
      @Bind("by") UUID updatedBy);

  /** Maps a row to {@link AppUser}. */
  final class Mapper implements RowMapper<AppUser> {
    @Override
    public AppUser map(ResultSet rs, StatementContext ctx) throws SQLException {
      Timestamp login = rs.getTimestamp("last_login_at");
      return new AppUser(
          UuidArgumentFactory.fromBytes(rs.getBytes("id")),
          rs.getLong("auth_user_id"),
          rs.getString("username"),
          rs.getString("display_name"),
          Role.fromDb(rs.getString("role")),
          rs.getBoolean("active"),
          login == null ? null : login.toInstant(),
          rs.getInt("version"));
    }
  }
}
