package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LoanService;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv lend HL-123 --to "Piotr" --due 2026-12-20} (SPEC 11.2). */
@Command(name = "lend", mixinStandardHelpOptions = true, description = "Lend an item to someone.")
public final class LendCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(index = "0")
  String item;

  @Option(names = "--to", required = true, description = "Borrower name.")
  String borrower;

  @Option(
      names = "--due",
      description = "Due date YYYY-MM-DD (default: loans.default_days from today).")
  String due;

  @Option(names = "--contact")
  String contact;

  @Override
  public Integer call() {
    LocalDate d = null;
    if (due != null) {
      try {
        d = LocalDate.parse(due);
      } catch (DateTimeParseException e) {
        throw new ValidationException("date_invalid", "due", "--due: YYYY-MM-DD");
      }
    }
    try (CliContext ctx = CliContext.open(root)) {
      Item i = new ItemService(ctx.db).resolve(item);
      var r = new LoanService(ctx.db).lend(ctx.actor(), i, borrower, d, contact);
      if (root.json()) {
        spec.commandLine().getOut().println(Out.json(Out.item(r.item())));
      } else if (!root.quiet()) {
        spec.commandLine()
            .getOut()
            .println(i.assetTag() + " lent to " + borrower + (d == null ? "" : " until " + d));
      }
      return Inv.OK;
    }
  }
}
