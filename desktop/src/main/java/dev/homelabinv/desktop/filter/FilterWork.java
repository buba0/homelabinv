package dev.homelabinv.desktop.filter;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.Resolver;
import dev.homelabinv.core.filter.TextFilter;
import dev.homelabinv.core.service.ItemService;
import java.util.function.Function;
import org.jdbi.v3.core.Handle;

/**
 * Database-backed filter tools (parser, resolver) for work off the EDT: parsing needs names → ids,
 * chips need ids → names (FILTERS.md 8.1).
 */
public final class FilterWork {
  private FilterWork() {}

  /** What the work gets: the handle, the screen's fields, a resolver and the text parser. */
  public record Tools(Handle h, FieldRegistry registry, Resolver resolver, TextFilter text) {}

  /** Runs {@code work} with one handle. Call off the EDT. */
  public static <T> T with(Database db, FieldRegistry registry, Function<Tools, T> work) {
    return db.jdbi()
        .withHandle(
            h -> {
              Resolver r = Resolver.of(h);
              TextFilter tf = new TextFilter(registry, r, ItemService.tagDigits(h));
              return work.apply(new Tools(h, registry, r, tf));
            });
  }
}
