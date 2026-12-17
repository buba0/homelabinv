package dev.homelabinv.desktop.filter;

/**
 * A screen with a filter bar (FILTERS.md 7.1): View → Filter (Find in List, Add Filter, Clear, Save
 * as View) works on the bar of the list in front.
 */
public interface HasFilterBar {
  /** The bar in front (a screen with tabs returns the shown tab's), or null. */
  FilterBar filterBar();
}
