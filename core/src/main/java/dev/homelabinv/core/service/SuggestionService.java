package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Values typed before, most used first (FIXES F-07 autocomplete). Every query is read-only and uses
 * an index or a small table; callers cache the lists for the session.
 */
public final class SuggestionService {
  /** Item columns with free text that autocomplete offers. */
  public static final Set<String> COLUMNS =
      Set.of("model", "part_number", "os", "firmware", "slot");

  private static final Pattern KEY = Pattern.compile("^[a-z][a-z0-9_]{0,39}$");
  private static final int LIMIT = 500;

  private final Database db;

  public SuggestionService(Database db) {
    this.db = db;
  }

  public List<String> manufacturers() {
    return list(
        "SELECT m.name FROM manufacturers m LEFT JOIN items i ON i.manufacturer_id = m.id"
            + " AND i.deleted_at IS NULL GROUP BY m.id, m.name ORDER BY COUNT(i.id) DESC, m.name",
        null,
        null);
  }

  public List<String> vendors() {
    return list(
        "SELECT v.name FROM vendors v LEFT JOIN purchases p ON p.vendor_id = v.id"
            + " GROUP BY v.id, v.name ORDER BY COUNT(p.id) DESC, v.name",
        null,
        null);
  }

  /**
   * Distinct values of an item column; model narrowed to a manufacturer, part number to a model.
   */
  public List<String> column(String column, String narrowBy) {
    if (!COLUMNS.contains(column)) {
      throw new IllegalArgumentException("not a suggestion column: " + column);
    }
    String where = " WHERE i.deleted_at IS NULL AND i." + column + " IS NOT NULL";
    String bind = null;
    if (narrowBy != null && !narrowBy.isBlank()) {
      if (column.equals("model")) {
        where += " AND i.manufacturer_id = (SELECT id FROM manufacturers WHERE name = :n)";
        bind = narrowBy.trim();
      } else if (column.equals("part_number")) {
        where += " AND i.model = :n";
        bind = narrowBy.trim();
      }
    }
    return list(
        "SELECT i."
            + column
            + " FROM items i"
            + where
            + " GROUP BY i."
            + column
            + " ORDER BY COUNT(*) DESC, i."
            + column,
        bind == null ? null : "n",
        bind);
  }

  /** Distinct values of a custom text field within a category (and its sub-categories). */
  public List<String> custom(String key, List<UUID> categoryIds) {
    if (!KEY.matcher(key).matches() || categoryIds.isEmpty()) {
      return List.of();
    }
    String path = "'$." + key.toLowerCase(Locale.ROOT) + "'";
    return db.jdbi()
        .withHandle(
            h ->
                h
                    .createQuery(
                        "SELECT JSON_UNQUOTE(JSON_EXTRACT(i.custom, "
                            + path
                            + ")) v FROM items i WHERE i.deleted_at IS NULL"
                            + " AND i.category_id IN (<cats>) AND JSON_EXTRACT(i.custom, "
                            + path
                            + ") IS NOT NULL GROUP BY v ORDER BY COUNT(*) DESC, v LIMIT "
                            + LIMIT)
                    .bindList("cats", categoryIds)
                    .mapTo(String.class)
                    .list()
                    .stream()
                    .filter(v -> v != null && !v.isBlank() && !v.equals("null"))
                    .toList());
  }

  public List<String> tags() {
    return list(
        "SELECT t.name FROM tags t LEFT JOIN item_tags it ON it.tag_id = t.id"
            + " GROUP BY t.id, t.name ORDER BY COUNT(it.item_id) DESC, t.name",
        null,
        null);
  }

  public List<String> borrowers() {
    return list(
        "SELECT borrower_name FROM loans WHERE deleted_at IS NULL GROUP BY borrower_name"
            + " ORDER BY COUNT(*) DESC, borrower_name",
        null,
        null);
  }

  private List<String> list(String sql, String name, String value) {
    return db.jdbi()
        .withHandle(
            h -> {
              var q = h.createQuery(sql + " LIMIT " + LIMIT);
              if (name != null) {
                q.bind(name, value);
              }
              return q.mapTo(String.class).list();
            });
  }
}
