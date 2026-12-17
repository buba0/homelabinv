package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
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

/** {@code inv import csv items.csv --dry-run} (SPEC 13.5). */
@Command(
    name = "import",
    mixinStandardHelpOptions = true,
    description = "Bulk import.",
    subcommands = {ImportCommand.Csv.class})
public final class ImportCommand {
  @ParentCommand Inv root;

  @Command(
      name = "csv",
      mixinStandardHelpOptions = true,
      description =
          "Import items from CSV (same columns as export). Runs in one transaction: any error"
              + " changes nothing.")
  static final class Csv implements Callable<Integer> {
    @ParentCommand ImportCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "CSV file ('-' = stdin)")
    String file;

    @Option(names = "--dry-run", description = "Check every row and report; change nothing.")
    boolean dryRun;

    @Option(
        names = "--create-missing",
        description = "Create unknown categories, vendors, manufacturers and tags.")
    boolean createMissing;

    @Override
    public Integer call() throws Exception {
      Inv root = parent.root;
      String text =
          file.equals("-")
              ? new String(root.stdin().readAllBytes(), StandardCharsets.UTF_8)
              : Files.readString(Path.of(file), StandardCharsets.UTF_8);
      try (CliContext ctx = CliContext.open(root)) {
        CsvService.Report r =
            new CsvService(ctx.db).importCsv(ctx.actor(), text, null, createMissing, dryRun);
        var out = spec.commandLine().getOut();
        if (root.json()) {
          out.println(Out.json(r));
        } else {
          out.println(
              (dryRun ? "Dry run: " : "")
                  + r.created()
                  + " to create, "
                  + r.updated()
                  + " to update, "
                  + r.unchanged()
                  + " unchanged.");
          for (CsvService.RowError e : r.errors()) {
            spec.commandLine()
                .getErr()
                .println(
                    "line "
                        + e.line()
                        + (e.column().isEmpty() ? "" : " [" + e.column() + "]")
                        + ": "
                        + e.message());
          }
          if (!r.ok()) {
            spec.commandLine().getErr().println("Nothing was changed.");
          }
        }
        return r.ok() ? Inv.OK : Inv.VALIDATION;
      }
    }
  }
}
