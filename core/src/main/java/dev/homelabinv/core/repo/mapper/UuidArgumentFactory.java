package dev.homelabinv.core.repo.mapper;

import java.nio.ByteBuffer;
import java.sql.Types;
import java.util.UUID;
import org.jdbi.v3.core.argument.AbstractArgumentFactory;
import org.jdbi.v3.core.argument.Argument;
import org.jdbi.v3.core.config.ConfigRegistry;

/** Binds {@link UUID} as BINARY(16) (SPEC 2: ids are UUIDv7 stored as BINARY(16)). */
public final class UuidArgumentFactory extends AbstractArgumentFactory<UUID> {
  public UuidArgumentFactory() {
    super(Types.BINARY);
  }

  @Override
  protected Argument build(UUID value, ConfigRegistry config) {
    byte[] b = toBytes(value);
    return (position, statement, ctx) -> statement.setBytes(position, b);
  }

  public static byte[] toBytes(UUID u) {
    return ByteBuffer.allocate(16)
        .putLong(u.getMostSignificantBits())
        .putLong(u.getLeastSignificantBits())
        .array();
  }

  public static UUID fromBytes(byte[] b) {
    if (b == null) {
      return null;
    }
    if (b.length != 16) {
      throw new IllegalArgumentException("UUID column must be 16 bytes, got " + b.length);
    }
    ByteBuffer bb = ByteBuffer.wrap(b);
    return new UUID(bb.getLong(), bb.getLong());
  }
}
