package dev.homelabinv.core.repo.mapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.jdbi.v3.core.mapper.ColumnMapper;
import org.jdbi.v3.core.statement.StatementContext;

/** Reads BINARY(16) columns as {@link UUID}. */
public final class UuidColumnMapper implements ColumnMapper<UUID> {
  @Override
  public UUID map(ResultSet r, int columnNumber, StatementContext ctx) throws SQLException {
    return UuidArgumentFactory.fromBytes(r.getBytes(columnNumber));
  }
}
