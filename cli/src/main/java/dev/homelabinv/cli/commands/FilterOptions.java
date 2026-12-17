package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.core.search.SearchService;
import picocli.CommandLine.Option;

/**
 * {@code --filter TEXT} and {@code --view NAME} for commands that work on a set of items (FILTERS
 * 6.3, 7.2): export, report, print, audit. The view (own, shared or built-in) is narrowed by the
 * filter text.
 */
public final class FilterOptions {
  @Option(
      names = "--filter",
      description = "Only items matching this filter (Items filter syntax, e.g. 'status:broken').")
  String filter;

  @Option(
      names = "--view",
      description = "Only items in this saved view (own, shared or built-in), by name.")
  String view;

  /** True when neither option was given. */
  boolean none() {
    return (filter == null || filter.isBlank()) && (view == null || view.isBlank());
  }

  /** The chosen items; {@code extra} (a positional filter) is ANDed with {@code --filter}. */
  SearchService.Target target(CliContext ctx, String extra) {
    String text = filter;
    if (extra != null && !extra.isBlank()) {
      text = text == null || text.isBlank() ? extra : "(" + extra + ") (" + text + ")";
    }
    return new SearchService(ctx.db).target(ctx.actor(), view, text);
  }

  SearchService.Target target(CliContext ctx) {
    return target(ctx, null);
  }
}
