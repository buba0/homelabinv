package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterNode.Group;
import dev.homelabinv.core.service.SettingsService;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.Query;

/**
 * Pages and counts the rows of a {@link ListScreen} for a filter (FILTERS.md 7.1, 8.3): the
 * screen's base condition AND the compiled filter, bind parameters only, sorted by an allow-listed
 * field. Domain services pass their own SELECT and mapper ({@link #list}); {@link #keys} and {@link
 * #rows} serve screens that keep their own rows and the CLI.
 */
public final class ListQuery {
  /** Most rows one call returns. */
  public static final int MAX_ROWS = 10_000;

  private final Handle h;
  private final ListScreen screen;
  private final FieldRegistry registry;
  private final ZoneId zone;

  public ListQuery(Handle h, ListScreen screen) {
    this(h, screen, zone(h));
  }

  public ListQuery(Handle h, ListScreen screen, ZoneId zone) {
    this.h = h;
    this.screen = screen;
    this.registry = screen.registry(h);
    this.zone = zone;
  }

  /** The display time zone (relative dates resolve in it, 8.3). */
  public static ZoneId zone(Handle h) {
    return ZoneId.of(SettingsService.getString(h, "display_timezone", "Europe/Warsaw"));
  }

  public FieldRegistry registry() {
    return registry;
  }

  /** The WHERE text (base, fallback, filter) and its parameters. */
  public FilterCompiler.Where where(FilterSpec spec) {
    FilterCompiler.Where w =
        new FilterCompiler(registry, zone, Resolver.of(h))
            .compile(spec == null ? null : spec.root());
    String sql = "(" + screen.base() + ") AND " + w.sql();
    if (screen.fallback() != null
        && (spec == null || !mentions(spec.root(), screen.fallbackUnless()))) {
      sql += " AND (" + screen.fallback() + ")";
    }
    return new FilterCompiler.Where(
        sql, w.params(), w.lists(), w.mentionsArchived(), w.unfinished(), w.broken());
  }

  /** Whether the tree has a condition on one of {@code keys}. */
  public static boolean mentions(FilterNode n, Set<String> keys) {
    return switch (n) {
      case Cond c -> keys.contains(c.field());
      case Group g -> g.items().stream().anyMatch(i -> mentions(i, keys));
    };
  }

  public int count(FilterSpec spec) {
    FilterCompiler.Where w = where(spec);
    return w.bind(h.createQuery("SELECT COUNT(*) FROM " + screen.from() + " WHERE " + w.sql()))
        .mapTo(Integer.class)
        .one();
  }

  /** Field labels of conditions on deleted things (8.5): kept, ignored in the result. */
  public List<String> broken(FilterSpec spec) {
    return where(spec).broken();
  }

  /** {@code ORDER BY} text for a sort ("name", "-created"); unknown fields are refused. */
  public String orderBy(String sort) {
    String s = sort == null || sort.isBlank() ? screen.defaultSort() : sort.trim();
    boolean desc = s.startsWith("-");
    String key = desc ? s.substring(1) : s;
    String expr =
        registry
            .sortExpr(key)
            .orElseThrow(() -> new FilterException("Can't sort " + screen.noun() + " by " + key));
    String dir = desc ? " DESC" : " ASC";
    return expr + dir + ", " + screen.id() + dir;
  }

  /** Whether {@code sort} names a sortable field of this screen. */
  public static boolean sortable(FieldRegistry reg, String sort) {
    if (sort == null || sort.isBlank()) {
      return true;
    }
    String k = sort.trim().startsWith("-") ? sort.trim().substring(1) : sort.trim();
    return reg.sortExpr(k).isPresent();
  }

  /** One page of rows with the caller's columns and mapper. */
  public <T> List<T> list(
      String select, FilterSpec spec, String sort, int offset, int limit, RowMapper<T> mapper) {
    FilterCompiler.Where w = where(spec);
    Query q =
        h.createQuery(
            "SELECT "
                + select
                + " FROM "
                + screen.from()
                + " WHERE "
                + w.sql()
                + " ORDER BY "
                + orderBy(sort)
                + " LIMIT :lim_ OFFSET :off_");
    w.bind(q);
    q.bind("lim_", Math.max(0, Math.min(limit, MAX_ROWS)));
    q.bind("off_", Math.max(0, offset));
    return q.map(mapper).list();
  }

  /** Row keys (ids as {@link java.util.UUID}, or text keys) in sort order. */
  public List<Object> keys(FilterSpec spec, String sort, int limit) {
    return list(
        screen.id() + " AS k_",
        spec,
        sort,
        0,
        limit,
        (rs, ctx) -> {
          Object o = rs.getObject("k_");
          return o instanceof byte[] b && b.length == 16
              ? dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(b)
              : o == null ? null : o.toString();
        });
  }

  /** Rows as field key → shown value, for every column field (CLI, exports, tests). */
  public List<Map<String, Object>> rows(FilterSpec spec, String sort, int offset, int limit) {
    List<Field> cols = registry.columns().stream().filter(f -> f.sort() != null).toList();
    List<String> sel = new ArrayList<>();
    sel.add(screen.id() + " AS k_");
    for (int i = 0; i < cols.size(); i++) {
      sel.add(cols.get(i).sort() + " AS c" + i);
    }
    return list(
        String.join(", ", sel),
        spec,
        sort,
        offset,
        limit,
        (rs, ctx) -> {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("id", value(rs.getObject("k_")));
          for (int i = 0; i < cols.size(); i++) {
            m.put(cols.get(i).key(), value(rs.getObject("c" + i)));
          }
          return m;
        });
  }

  private static Object value(Object o) {
    if (o instanceof byte[] b) {
      return b.length == 16
          ? dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(b)
          : new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }
    if (o instanceof java.time.LocalDateTime t) {
      return t.toString().replace('T', ' ');
    }
    return o;
  }
}
