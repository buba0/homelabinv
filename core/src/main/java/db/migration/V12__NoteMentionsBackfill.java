package db.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/**
 * LABEL-REASSIGN.md 7.2 step 3: every {@code #CODE} in a note is stored by the item that owns the
 * code now, so a later reassignment can't make an old note point at another item. No reassignment
 * exists yet, so this mapping is exact. Frozen: the pattern is copied, not shared.
 */
public class V12__NoteMentionsBackfill extends BaseJavaMigration {
  private static final Pattern MENTION =
      Pattern.compile("(?<![\\w/#])#([A-Za-z]{1,6}-\\d{1,12})\\b");

  @Override
  public void migrate(Context context) throws Exception {
    Connection c = context.getConnection();
    int digits = 6;
    try (PreparedStatement ps =
            c.prepareStatement(
                "SELECT JSON_UNQUOTE(value) FROM settings WHERE setting_key = 'tag.digits'");
        ResultSet rs = ps.executeQuery()) {
      if (rs.next() && rs.getString(1) != null) {
        try {
          digits = Integer.parseInt(rs.getString(1).trim());
        } catch (NumberFormatException e) {
          // keep 6
        }
      }
    } catch (java.sql.SQLException e) {
      // no settings table value: keep 6
    }
    record Note(byte[] id, String body) {}
    List<Note> notes = new ArrayList<>();
    try (PreparedStatement ps =
            c.prepareStatement("SELECT id, body FROM notes WHERE body LIKE '%#%'");
        ResultSet rs = ps.executeQuery()) {
      while (rs.next()) {
        notes.add(new Note(rs.getBytes(1), rs.getString(2)));
      }
    }
    try (PreparedStatement find = c.prepareStatement("SELECT id FROM items WHERE asset_tag = ?");
        PreparedStatement ins =
            c.prepareStatement(
                "INSERT IGNORE INTO note_mentions (note_id, item_id, code_at_save) VALUES (?, ?, ?)")) {
      for (Note n : notes) {
        Set<String> codes = new LinkedHashSet<>();
        Matcher m = MENTION.matcher(n.body() == null ? "" : n.body());
        while (m.find()) {
          codes.add(normalise(m.group(1), digits));
        }
        for (String code : codes) {
          find.setString(1, code);
          try (ResultSet rs = find.executeQuery()) {
            if (rs.next()) {
              ins.setBytes(1, n.id());
              ins.setBytes(2, rs.getBytes(1));
              ins.setString(3, code);
              ins.executeUpdate();
            }
          }
        }
      }
    }
  }

  /** HL-123 → HL-000123 (the same rule as AssetTags.normalise). */
  static String normalise(String raw, int digits) {
    int dash = raw.indexOf('-');
    String prefix = raw.substring(0, dash).toUpperCase(Locale.ROOT);
    String num = raw.substring(dash + 1).replaceFirst("^0+(?=\\d)", "");
    StringBuilder b = new StringBuilder(prefix).append('-');
    for (int i = num.length(); i < digits; i++) {
      b.append('0');
    }
    return b.append(num).toString();
  }
}
