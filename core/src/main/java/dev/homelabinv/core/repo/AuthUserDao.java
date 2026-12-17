package dev.homelabinv.core.repo;

import dev.homelabinv.core.auth.AuthConfig;
import dev.homelabinv.core.auth.AuthUser;
import java.util.Optional;
import org.jdbi.v3.core.Handle;

/**
 * Reads the external auth table (SPEC 14.1, 14.2). HomelabInv MUST NOT write to it. Identifiers
 * come from {@link AuthConfig}, which validated them; values are always bound.
 */
public final class AuthUserDao {
  private final Handle h;
  private final AuthConfig c;

  public AuthUserDao(Handle h, AuthConfig c) {
    this.h = h;
    this.c = c;
  }

  private String select() {
    return "SELECT "
        + AuthConfig.quote(c.colId())
        + " AS id, "
        + AuthConfig.quote(c.colUsername())
        + " AS username, "
        + AuthConfig.quote(c.colPasswordHash())
        + " AS password_hash"
        + c.colActive().map(a -> ", " + AuthConfig.quote(a) + " AS active").orElse(", 1 AS active")
        + " FROM "
        + c.qualifiedTable();
  }

  private static AuthUser map(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new AuthUser(
        rs.getLong("id"),
        rs.getString("username"),
        rs.getString("password_hash"),
        rs.getBoolean("active"));
  }

  /** Username comparison follows the column's collation. */
  public Optional<AuthUser> findByUsername(String username) {
    return h.createQuery(select() + " WHERE " + AuthConfig.quote(c.colUsername()) + " = :u")
        .bind("u", username)
        .map((rs, ctx) -> map(rs))
        .findOne();
  }

  public Optional<AuthUser> findById(long id) {
    return h.createQuery(select() + " WHERE " + AuthConfig.quote(c.colId()) + " = :id")
        .bind("id", id)
        .map((rs, ctx) -> map(rs))
        .findOne();
  }
}
