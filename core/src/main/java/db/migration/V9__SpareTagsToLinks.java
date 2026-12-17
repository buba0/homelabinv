package db.migration;

import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * FIXES F-04: turns {@code spare-for:<tag>} tags (SPEC 5.3) into {@code spare_for} links, then
 * removes those tags. A tag whose target item no longer exists stays as it is.
 */
public class V9__SpareTagsToLinks extends BaseJavaMigration {
  private static final byte[] SPARE_FOR = hex("01a2438030017000800000000000d004");

  @Override
  public void migrate(Context context) throws Exception {
    Connection c = context.getConnection();
    record Row(byte[] item, byte[] tag, String target) {}
    List<Row> rows = new ArrayList<>();
    try (PreparedStatement ps =
            c.prepareStatement(
                "SELECT it.item_id, t.id, SUBSTRING(t.name, 11) FROM item_tags it"
                    + " JOIN tags t ON t.id = it.tag_id WHERE t.name LIKE 'spare-for:%'");
        ResultSet rs = ps.executeQuery()) {
      while (rs.next()) {
        rows.add(new Row(rs.getBytes(1), rs.getBytes(2), rs.getString(3)));
      }
    }
    for (Row r : rows) {
      byte[] target = null;
      try (PreparedStatement ps =
          c.prepareStatement(
              "SELECT id FROM items WHERE UPPER(asset_tag) = UPPER(?) AND deleted_at IS NULL")) {
        ps.setString(1, r.target());
        try (ResultSet rs = ps.executeQuery()) {
          if (rs.next()) {
            target = rs.getBytes(1);
          }
        }
      }
      if (target == null || Arrays.equals(target, r.item())) {
        continue;
      }
      try (PreparedStatement ps =
          c.prepareStatement(
              "INSERT IGNORE INTO item_links (id, type_id, a_item_id, b_item_id) VALUES (?, ?, ?, ?)")) {
        ps.setBytes(1, newId());
        ps.setBytes(2, SPARE_FOR);
        ps.setBytes(3, r.item());
        ps.setBytes(4, target);
        ps.executeUpdate();
      }
      try (PreparedStatement ps =
          c.prepareStatement("DELETE FROM item_tags WHERE item_id = ? AND tag_id = ?")) {
        ps.setBytes(1, r.item());
        ps.setBytes(2, r.tag());
        ps.executeUpdate();
      }
    }
  }

  /** A UUIDv7-style id (time-ordered), like the app's own ids. */
  static byte[] newId() {
    long ms = System.currentTimeMillis();
    java.util.UUID rnd = java.util.UUID.randomUUID();
    long msb = (ms << 16) | 0x7000L | (rnd.getMostSignificantBits() & 0x0fffL);
    long lsb = (rnd.getLeastSignificantBits() & 0x3fffffffffffffffL) | 0x8000000000000000L;
    return ByteBuffer.allocate(16).putLong(msb).putLong(lsb).array();
  }

  static byte[] hex(String s) {
    byte[] out = new byte[16];
    for (int i = 0; i < 16; i++) {
      out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
    }
    return out;
  }
}
