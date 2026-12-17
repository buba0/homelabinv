package dev.homelabinv.core.filter;

import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.jdbi.v3.core.Handle;

/**
 * A list screen other than Items that has a filter bar (FILTERS.md 7.1): its fields and the query
 * they are written against. Every piece of SQL here is fixed text from the code, never user input.
 *
 * @param key screen key for views and preferences (also the navigator id when it is a screen)
 * @param nav the navigator screen that shows the list (a tab list names its parent screen; null: no
 *     desktop list yet)
 * @param label readable name ("Pending labels")
 * @param noun what the rows are, plural ("labels"), for "12 of 40 labels"
 * @param from the FROM clause (with joins) the field expressions use
 * @param base what every row must meet (not deleted), or {@code TRUE}
 * @param fallback added when the filter mentions none of {@code fallbackUnless} (null: none); e.g.
 *     Pending Labels shows labels waiting to be filled unless the filter talks about state
 * @param fallbackUnless field keys that switch the fallback off
 * @param id the row key expression (ties in the order, keys returned by {@link ListQuery#keys})
 * @param defaultSort sort text ({@code "name"}, {@code "-created"}) when none is given
 * @param quickChips the default quick chips (2.4)
 * @param fields the screen's fields; the handle may be null (no database: fixed choices only)
 */
public record ListScreen(
    String key,
    String nav,
    String label,
    String noun,
    String from,
    String base,
    String fallback,
    Set<String> fallbackUnless,
    String id,
    String defaultSort,
    List<String> quickChips,
    Function<Handle, List<Field>> fields) {

  /** The registry of this screen's fields. */
  public FieldRegistry registry(Handle h) {
    return new FieldRegistry(key, fields.apply(h));
  }
}
