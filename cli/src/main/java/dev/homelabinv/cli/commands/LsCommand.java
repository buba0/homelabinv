package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Cursor;
import dev.homelabinv.core.search.ItemSearchDao.Page;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.Permissions;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv ls 'status:spare cat:"Hard drive"' --sort name --limit 50} (SPEC 11.2, 10.2). */
@Command(
    name = "ls",
    mixinStandardHelpOptions = true,
    description = "List items with the filter language.")
public final class LsCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(arity = "0..*", description = "Filter, e.g. 'status:spare cat:\"Hard drive\"'.")
  List<String> filter = new ArrayList<>();

  @Option(
      names = "--sort",
      description =
          "Sort column (asset_tag, name, status, category, location, serial_number, updated_at); prefix - for descending.")
  String sort;

  @Option(names = "--limit", description = "Max rows (default 200, 0 = all).")
  int limit = 200;

  @Option(names = "--csv", description = "CSV instead of a table (UTF-8, header row).")
  boolean csv;

  @Option(
      names = "--filter",
      description = "Filter text (same as the positional words; both are combined with AND).")
  String filterOpt;

  @Option(
      names = "--view",
      description =
          "Start from a saved view (own, shared or built-in) by name; --filter narrows it.")
  String view;

  @Override
  public Integer call() {
    Sort s;
    try {
      s = Sort.parse(sort);
    } catch (IllegalArgumentException e) {
      throw new ValidationException("sort_invalid", "sort", e.getMessage());
    }
    try (CliContext ctx = CliContext.open(root)) {
      Permissions.require(ctx.actor(), Action.VIEW);
      SearchService search = new SearchService(ctx.db);
      String text = String.join(" ", filter);
      if (filterOpt != null && !filterOpt.isBlank()) {
        text = text.isBlank() ? filterOpt : "(" + text + ") (" + filterOpt + ")";
      }
      FilterSpec q = search.parse(text);
      if (view != null) {
        ViewService views = new ViewService(ctx.db);
        ViewService.View v =
            views
                .byName(ctx.actor(), "items", view)
                .orElseThrow(() -> new NotFoundException("No view called " + view + "."));
        FilterSpec base = views.spec(v);
        q = q.isEmpty() ? base : base.and(q.root());
        if (sort == null && v.sort() != null) {
          s = Sort.parse(v.sort());
        }
      }
      List<ItemRow> rows = new ArrayList<>();
      Cursor cur = null;
      int max = limit <= 0 ? Integer.MAX_VALUE : limit;
      do {
        Page p = search.page(q, s, cur, Math.min(500, max - rows.size()));
        rows.addAll(p.rows());
        cur = p.next();
      } while (cur != null && rows.size() < max);
      PrintWriter out = spec.commandLine().getOut();
      if (root.json()) {
        out.println(Out.json(rows.stream().map(Out::row).toList()));
        return Inv.OK;
      }
      if (csv) {
        out.println(
            dev.homelabinv.core.util.Csv.line(
                List.of("asset_tag", "name", "category", "status", "location", "serial_number")));
        for (ItemRow r : rows) {
          out.println(
              dev.homelabinv.core.util.Csv.line(
                  Out.itemCells(picocli.CommandLine.Help.Ansi.OFF, r)));
        }
        return Inv.OK;
      }
      List<List<String>> cells = new ArrayList<>();
      for (ItemRow r : rows) {
        cells.add(Out.itemCells(root.ansi(), r));
      }
      Out.table(out, List.of("TAG", "NAME", "CATEGORY", "STATUS", "LOCATION", "SERIAL"), cells);
      if (!root.quiet()) {
        int total = search.count(q);
        if (total > rows.size()) {
          out.printf("(%d of %d shown; use --limit 0 for all)%n", rows.size(), total);
        }
      }
      return Inv.OK;
    }
  }
}
