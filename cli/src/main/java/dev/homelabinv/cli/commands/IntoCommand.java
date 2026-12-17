package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.service.ItemService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv into HL-045 HL-130 HL-131 --slot "Bay 1"}: put items inside a parent item. */
@Command(
    name = "into",
    mixinStandardHelpOptions = true,
    description = "Put items inside a parent item (first argument).")
public final class IntoCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(arity = "2..*", description = "Parent item, then the items to put inside.")
  List<String> args = new ArrayList<>();

  @Option(names = "--slot", description = "Position inside the parent, e.g. \"Bay 1\".")
  String slot;

  @Override
  public Integer call() {
    try (CliContext ctx = CliContext.open(root)) {
      ItemService items = new ItemService(ctx.db);
      Item parent = items.resolve(args.get(0));
      List<UUID> ids = new ArrayList<>();
      for (String r : args.subList(1, args.size())) {
        ids.add(items.resolve(r).id());
      }
      List<Item> moved = items.putInto(ctx.actor(), parent.id(), ids, slot);
      if (root.json()) {
        spec.commandLine().getOut().println(Out.json(moved.stream().map(Out::item).toList()));
      } else if (!root.quiet()) {
        for (Item i : moved) {
          spec.commandLine()
              .getOut()
              .println(
                  i.assetTag()
                      + " → inside "
                      + parent.assetTag()
                      + (i.slot() == null ? "" : " [" + i.slot() + "]"));
        }
      }
      return Inv.OK;
    }
  }
}
