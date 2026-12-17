package dev.homelabinv.core.repo;

import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Null-aware ResultSet getters for row mappers. */
final class Rs {
  private Rs() {}

  static UUID uuid(ResultSet rs, String col) throws SQLException {
    return UuidArgumentFactory.fromBytes(rs.getBytes(col));
  }

  static Integer integer(ResultSet rs, String col) throws SQLException {
    int v = rs.getInt(col);
    return rs.wasNull() ? null : v;
  }

  static Instant instant(ResultSet rs, String col) throws SQLException {
    Timestamp t = rs.getTimestamp(col);
    return t == null ? null : t.toInstant();
  }

  static LocalDate date(ResultSet rs, String col) throws SQLException {
    Date d = rs.getDate(col);
    return d == null ? null : d.toLocalDate();
  }
}
