package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.StockService;
import java.math.BigDecimal;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv stock HL-200 -12 --reason used --note "cage nuts for R730"} (SPEC 8.5, 11.2). */
@Command(
    name = "stock",
    mixinStandardHelpOptions = true,
    description = "Consumable stock movement (+n or -n).")
public final class StockCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(index = "0", description = "Asset tag of the consumable.")
  String item;

  @Parameters(
      index = "1",
      arity = "0..1",
      description = "Change, e.g. -12 or +50. Without it: show the stock.")
  String delta;

  @Option(
      names = "--reason",
      description = "purchase, used, adjustment, audit, transfer, lost (default from the sign).")
  String reason;

  @Option(names = "--note")
  String note;

  @Option(names = "--to", description = "transfer: the other stock line (asset tag).")
  String to;

  @Override
  public Integer call() {
    try (CliContext ctx = CliContext.open(root)) {
      ItemService is = new ItemService(ctx.db);
      StockService ss = new StockService(ctx.db);
      Item i = is.resolve(item);
      if (delta == null) {
        spec.commandLine().getOut().println(i.assetTag() + "  " + i.name() + "  " + q(i));
        for (StockService.Movement m : ss.movements(i.id(), 10)) {
          spec.commandLine()
              .getOut()
              .println(
                  "  "
                      + Out.TIME.format(m.at())
                      + "  "
                      + m.delta().stripTrailingZeros().toPlainString()
                      + "  "
                      + m.reason()
                      + (m.note() == null ? "" : "  " + m.note())
                      + (m.actor() == null ? "" : "  " + m.actor()));
        }
        return Inv.OK;
      }
      BigDecimal d;
      try {
        d = new BigDecimal(delta.startsWith("+") ? delta.substring(1) : delta);
      } catch (NumberFormatException e) {
        throw new ValidationException(
            "delta_invalid", "delta", "Change: a number like -12 or +50.");
      }
      Item after;
      if (to != null) {
        Item target = is.resolve(to);
        ss.transfer(ctx.actor(), i.id(), target.id(), d.abs());
        after = is.get(i.id());
      } else {
        String r = reason != null ? reason : d.signum() < 0 ? "used" : "purchase";
        if ("adjustment".equals(r) && (note == null || note.isBlank())) {
          throw new ValidationException("note_required", "note", "An adjustment needs --note.");
        }
        after = ss.move(ctx.actor(), i.id(), d, r, note);
      }
      if (root.json()) {
        spec.commandLine().getOut().println(Out.json(Out.item(after)));
      } else if (!root.quiet()) {
        spec.commandLine().getOut().println(after.assetTag() + " now " + q(after));
      }
      return Inv.OK;
    }
  }

  static String q(Item i) {
    return (i.quantity() == null ? "0" : i.quantity().stripTrailingZeros().toPlainString())
        + (i.unit() == null ? "" : " " + i.unit())
        + (i.minQuantity() == null
            ? ""
            : " (min " + i.minQuantity().stripTrailingZeros().toPlainString() + ")");
  }
}
