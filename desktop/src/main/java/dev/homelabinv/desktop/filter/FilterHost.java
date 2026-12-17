package dev.homelabinv.desktop.filter;

import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ViewService;
import java.util.List;

/**
 * A list screen with a filter bar (FILTERS.md 2, 7): what the views UI reads and sets. Items
 * implements it first; other screens later. All methods on the EDT.
 */
public interface FilterHost {
  /** Screen key for views and preferences: "items", "locations", "pendingLabels", … */
  String screen();

  /** The fields this screen can filter on (custom fields included). */
  FieldRegistry registry();

  FilterSpec spec();

  /** Replaces the filter and reloads the list (the bar's chips follow). */
  void setSpec(FilterSpec spec);

  /** Sort as {@code ItemSearchDao.Sort} text ("name", "-updated_at"), or null for the default. */
  String sort();

  void setSort(String sort);

  /** Visible column keys in order, or null for the default. */
  List<String> columns();

  void setColumns(List<String> columns);

  /** The view the list was opened with, or null; the bar shows "● Modified" when it differs. */
  ViewService.View openView();

  /** Opens a view: filter, sort and columns from it (null = "All items"). */
  void openView(ViewService.View view);

  /** Current row count (for the Save dialog's name and the menu). */
  int count();
}
