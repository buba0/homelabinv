package dev.homelabinv.core.filter;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.search.SearchService;
import java.util.List;
import java.util.Map;
import org.jdbi.v3.core.Handle;

/**
 * Filters for every list screen by key (FILTERS.md 7): parse text, count, page row keys or rows.
 * Items goes to {@link SearchService}; the other lists to {@link ListQuery}.
 */
public final class ListFilterService {
  private final Database db;

  public ListFilterService(Database db) {
    this.db = db;
  }

  /** A typed filter → spec; the first problem is thrown. */
  public FilterSpec parse(String screen, String text) {
    return db.jdbi().withHandle(h -> parse(h, screen, text));
  }

  static FilterSpec parse(Handle h, String screen, String text) {
    TextFilter.Parsed p = textFilter(h, screen).parse(text);
    if (!p.ok()) {
      throw new FilterException(p.problems().get(0).message());
    }
    return p.spec();
  }

  /** The text parser/printer of {@code screen}. */
  public static TextFilter textFilter(Handle h, String screen) {
    return new TextFilter(
        Screens.registry(h, screen),
        Resolver.of(h),
        dev.homelabinv.core.service.ItemService.tagDigits(h));
  }

  public int count(String screen, FilterSpec spec) {
    if (Screens.ITEMS.equals(screen)) {
      return new SearchService(db).count(spec);
    }
    return db.jdbi().withHandle(h -> query(h, screen).count(spec));
  }

  /** Row keys in sort order (UUIDs, or codes for pending labels). */
  public List<Object> keys(String screen, FilterSpec spec, String sort, int limit) {
    return db.jdbi().withHandle(h -> query(h, screen).keys(spec, sort, limit));
  }

  public List<Map<String, Object>> rows(
      String screen, FilterSpec spec, String sort, int offset, int limit) {
    return db.jdbi().withHandle(h -> query(h, screen).rows(spec, sort, offset, limit));
  }

  /** Choice fields with more values than this get no counts (each value is one count). */
  public static final int MAX_FACETS = 30;

  /**
   * Facet counts (FILTERS 8.6, 2.2): for each choice {@code key} of {@code field}, how many rows
   * match {@code spec} without the field's own condition and with "{@code field} is {@code key}".
   * Empty with more than {@link #MAX_FACETS} keys.
   */
  public Map<String, Integer> facets(
      String screen, FilterSpec spec, String field, List<String> keys) {
    return db.jdbi().withHandle(h -> facets(h, screen, spec, field, keys));
  }

  /** {@link #facets(String, FilterSpec, String, List)} on an open handle. */
  public static Map<String, Integer> facets(
      Handle h, String screen, FilterSpec spec, String field, List<String> keys) {
    Map<String, Integer> out = new java.util.LinkedHashMap<>();
    if (keys.isEmpty() || keys.size() > MAX_FACETS) {
      return out;
    }
    FilterSpec base = without(spec, field);
    List<FilterSpec> each =
        keys.stream()
            .map(k -> base.and(FilterNode.Cond.of(field, Cmp.ANY_OF, List.of(k))))
            .toList();
    List<Integer> n;
    if (Screens.ITEMS.equals(screen)) {
      n = SearchService.counts(h, each);
    } else {
      ListQuery q = query(h, screen);
      n = each.stream().map(q::count).toList();
    }
    for (int i = 0; i < keys.size(); i++) {
      out.put(keys.get(i), n.get(i));
    }
    return out;
  }

  /**
   * {@code spec} without its top-level conditions on {@code field} (the facet base). A condition on
   * the field inside an OR / NOT group stays: removing it would change what the group means.
   */
  public static FilterSpec without(FilterSpec spec, String field) {
    FilterNode.Group r = spec.root();
    if (r.op() != FilterNode.Op.AND || r.not()) {
      return spec;
    }
    List<FilterNode> keep =
        r.items().stream()
            .filter(n -> !(n instanceof FilterNode.Cond c && c.field().equals(field)))
            .toList();
    return new FilterSpec(spec.v(), spec.screen(), r.with(keep));
  }

  /** Conditions ignored because what they point at was deleted (8.5). */
  public List<String> broken(String screen, FilterSpec spec) {
    if (Screens.ITEMS.equals(screen)) {
      return new SearchService(db).broken(spec);
    }
    return db.jdbi().withHandle(h -> query(h, screen).broken(spec));
  }

  /** Activity rows (history events and label transitions) for a filter, newest first. */
  public List<dev.homelabinv.core.domain.HistoryEvent> activity(
      FilterSpec spec, String sort, int limit) {
    return db.jdbi()
        .withHandle(
            h ->
                new ListQuery(h, ActivityFields.SCREEN)
                    .list(
                        "h.*",
                        spec,
                        sort,
                        0,
                        limit,
                        new dev.homelabinv.core.repo.HistoryDao.Mapper()));
  }

  public FieldRegistry registry(String screen) {
    return db.jdbi().withHandle(h -> Screens.registry(h, screen));
  }

  static ListQuery query(Handle h, String screen) {
    return new ListQuery(
        h,
        Screens.list(screen)
            .orElseThrow(() -> new FilterException("No list called '" + screen + "'.")));
  }
}
