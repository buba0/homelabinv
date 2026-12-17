package dev.homelabinv.core.search;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.TextFilter;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.search.ItemSearchDao.Cursor;
import dev.homelabinv.core.search.ItemSearchDao.Page;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.SettingsService;
import java.time.ZoneId;

/** Items list queries in the filter language (SPEC 10.2, 10.3). */
public final class SearchService {
  private final Database db;

  public SearchService(Database db) {
    this.db = db;
  }

  /** One page of Items for a typed filter (FILTERS.md 6.1 syntax). */
  public Page page(String filter, Sort sort, Cursor after, int limit) {
    return db.jdbi().withHandle(h -> dao(h).page(spec(h, filter), sort, after, limit));
  }

  public int count(String filter) {
    return db.jdbi().withHandle(h -> dao(h).count(spec(h, filter)));
  }

  /** One page of Items for a stored filter (FILTERS.md 8.1). */
  public Page page(dev.homelabinv.core.filter.FilterSpec spec, Sort sort, Cursor after, int limit) {
    return db.jdbi().withHandle(h -> dao(h).page(spec, sort, after, limit));
  }

  public int count(dev.homelabinv.core.filter.FilterSpec spec) {
    return db.jdbi().withHandle(h -> dao(h).count(spec));
  }

  /** Every row of a filter, in {@code sort} order (FILTERS 7.2: print, export, bulk). */
  public java.util.List<ItemRow> all(FilterSpec spec, Sort sort) {
    return db.jdbi().withHandle(h -> dao(h).all(spec, sort));
  }

  /** Which of {@code ids} match the filter (rack "Highlight matching", FILTERS 7.2). */
  public java.util.Set<java.util.UUID> matching(
      FilterSpec spec, java.util.Collection<java.util.UUID> ids) {
    if (ids.isEmpty()) {
      return java.util.Set.of();
    }
    return db.jdbi().withHandle(h -> dao(h).matching(spec, ids));
  }

  /**
   * What {@code --view NAME} and {@code --filter TEXT} pick (FILTERS 6.3, 7.2): the view's filter
   * (own, shared or built-in, by name) narrowed by the text, the view's sort, and a label for
   * titles ("Overdue", "status:broken", "Overdue · status:broken"). Both null = every item.
   */
  public record Target(FilterSpec spec, String sort, String label, ViewService.View view) {
    public static Target all() {
      return new Target(FilterSpec.empty("items"), null, null, null);
    }
  }

  public Target target(Actor actor, String viewName, String filterText) {
    FilterSpec q =
        filterText == null || filterText.isBlank() ? FilterSpec.empty("items") : parse(filterText);
    String label = filterText == null || filterText.isBlank() ? null : filterText.strip();
    if (viewName == null || viewName.isBlank()) {
      return new Target(q, null, label, null);
    }
    ViewService views = new ViewService(db);
    ViewService.View v =
        views
            .byName(actor, "items", viewName)
            .orElseThrow(
                () ->
                    new dev.homelabinv.core.error.NotFoundException(
                        "No view called " + viewName + "."));
    FilterSpec base = views.spec(v);
    return new Target(
        q.isEmpty() ? base : base.and(q.root()),
        v.sort(),
        label == null ? v.name() : v.name() + " · " + label,
        v);
  }

  /** Conditions ignored because what they point at was deleted (FILTERS 8.5). */
  public java.util.List<String> broken(FilterSpec spec) {
    return db.jdbi().withHandle(h -> dao(h).broken(spec));
  }

  /** Parses a typed filter; the first problem is thrown with its position, as before. */
  public FilterSpec parse(String filter) {
    return db.jdbi().withHandle(h -> spec(h, filter));
  }

  static FilterSpec spec(org.jdbi.v3.core.Handle h, String filter) {
    TextFilter tf =
        new TextFilter(
            dev.homelabinv.core.filter.ItemFields.registry(h),
            dev.homelabinv.core.filter.Resolver.of(h),
            dev.homelabinv.core.service.ItemService.tagDigits(h));
    TextFilter.Parsed p = tf.parse(filter);
    if (!p.ok()) {
      TextFilter.Problem pr = p.problems().get(0);
      String token =
          filter == null || pr.position() < 0
              ? ""
              : filter.substring(
                  pr.position(), Math.min(filter.length(), pr.position() + pr.length()));
      throw new QueryParseException(pr.message(), token, Math.max(0, pr.position()));
    }
    return p.spec();
  }

  /**
   * The filter as {@code <idExpr> IN (SELECT …)} for another query on the same handle (reports,
   * alerts; FILTERS 7.2), or null for an empty filter (no limit, archived items included as
   * before).
   */
  public static ItemSearchDao.Restriction restriction(
      org.jdbi.v3.core.Handle h, FilterSpec spec, String idExpr) {
    if (spec == null || spec.isEmpty()) {
      return null;
    }
    return dao(h).restriction(spec, idExpr);
  }

  /** Every row of a filter on an open handle (audits from a filter, in their transaction). */
  public static java.util.List<ItemRow> all(org.jdbi.v3.core.Handle h, FilterSpec spec, Sort sort) {
    return dao(h).all(spec, sort);
  }

  /** The number of items matching a filter, on an open handle (alert checks). */
  public static int count(org.jdbi.v3.core.Handle h, FilterSpec spec) {
    return dao(h).count(spec);
  }

  /** The number of items matching each filter, on an open handle (facet counts, FILTERS 8.6). */
  public static java.util.List<Integer> counts(
      org.jdbi.v3.core.Handle h, java.util.List<FilterSpec> specs) {
    ItemSearchDao d = dao(h);
    return specs.stream().map(d::count).toList();
  }

  static ItemSearchDao dao(org.jdbi.v3.core.Handle h) {
    ZoneId zone =
        ZoneId.of(
            SettingsService.getString(
                h, "display_timezone", dev.homelabinv.core.service.LocalDefaults.zoneId()));
    String currency =
        SettingsService.getString(
            h, "currency", dev.homelabinv.core.service.LocalDefaults.currency());
    return new ItemSearchDao(h, zone, currency);
  }
}
