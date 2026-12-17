package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LoanService;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv return HL-123 --condition good} (SPEC 11.2). */
@Command(
    name = "return",
    mixinStandardHelpOptions = true,
    description = "Record that a lent item came back.")
public final class ReturnCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(index = "0")
  String item;

  @Option(names = "--condition", description = "Condition on return.")
  String condition;

  @Option(names = "--status", description = "Status after the loan (default: the one before it).")
  String status;

  @Override
  public Integer call() {
    Status to = null;
    if (status != null) {
      try {
        to = Status.parse(status);
      } catch (IllegalArgumentException e) {
        throw new ValidationException("status_invalid", "status", e.getMessage());
      }
    }
    try (CliContext ctx = CliContext.open(root)) {
      Item i = new ItemService(ctx.db).resolve(item);
      var r = new LoanService(ctx.db).giveBack(ctx.actor(), i, condition, to);
      if (root.json()) {
        spec.commandLine().getOut().println(Out.json(Out.item(r.item())));
      } else if (!root.quiet()) {
        spec.commandLine()
            .getOut()
            .println(
                i.assetTag()
                    + " is back ("
                    + dev.homelabinv.core.i18n.Labels.of(r.item().status())
                    + ")");
      }
      return Inv.OK;
    }
  }
}
