package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.service.CsvService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv export csv 'loc:HOME' > home.csv} (SPEC 13.5); {@code --view "Overdue"} / {@code
 * --filter …} / {@code --sort} export exactly a view's rows in its order (FILTERS 7.2).
 */
@Command(
    name = "export",
    mixinStandardHelpOptions = true,
    description = "Export.",
    subcommands = {ExportCommand.Csv.class})
public final class ExportCommand {
  @ParentCommand Inv root;

  @Command(
      name = "csv",
      mixinStandardHelpOptions = true,
      description = "Export items matching a filter as CSV (the columns import reads).")
  static final class Csv implements Callable<Integer> {
    @ParentCommand ExportCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", arity = "0..1", description = "Filter, as in the Items search")
    String filter;

    @Option(
        names = {"-o", "--output"},
        description = "File (default stdout)")
    Path output;

    @CommandLine.Mixin FilterOptions filters = new FilterOptions();

    @Option(
        names = "--sort",
        description =
            "Row order (asset_tag, name, status, category, location, …; prefix - for descending)."
                + " Default: the view's sort, else asset_tag.")
    String sort;

    @Override
    public Integer call() throws Exception {
      try (CliContext ctx = CliContext.open(parent.root)) {
        String csv;
        if (filters.none() && sort == null) {
          csv = new CsvService(ctx.db).export(ctx.actor(), filter);
        } else {
          // FILTERS 7.2: exactly the view's / filter's rows, in its sort
          var target = filters.target(ctx, filter);
          String order = sort != null ? sort : target.sort();
          Sort s;
          try {
            s = Sort.parse(order);
          } catch (IllegalArgumentException e) {
            if (sort != null) {
              throw new ValidationException("sort_invalid", "sort", e.getMessage());
            }
            s = Sort.parse("asset_tag"); // a view sorted by a column this build can't sort by
          }
          csv =
              new CsvService(ctx.db)
                  .export(ctx.actor(), target.spec(), s, CsvService.ExportOptions.NONE);
        }
        if (output != null) {
          Files.writeString(output, csv, StandardCharsets.UTF_8);
        } else {
          spec.commandLine().getOut().print(csv);
          spec.commandLine().getOut().flush();
        }
        return Inv.OK;
      }
    }
  }
}
