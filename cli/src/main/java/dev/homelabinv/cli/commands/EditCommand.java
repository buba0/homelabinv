package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv edit HL-123 --set hostname=pve02 --custom smart_status=OK} (SPEC 11.2). */
@Command(name = "edit", mixinStandardHelpOptions = true, description = "Change item fields.")
public final class EditCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(index = "0", description = "Asset tag, serial number or MAC.")
  String item;

  @Option(names = "--set", description = "field=value; empty value clears it.")
  Map<String, String> set = new LinkedHashMap<>();

  @Option(names = "--custom", description = "custom field=value; empty value clears it.")
  Map<String, String> custom = new LinkedHashMap<>();

  @Override
  public Integer call() {
    if (set.isEmpty() && custom.isEmpty()) {
      throw new ValidationException(
          "nothing_to_change", "Give --set field=value or --custom key=value.");
    }
    try (CliContext ctx = CliContext.open(root)) {
      ItemService items = new ItemService(ctx.db);
      Item i = items.resolve(item);
      Item u =
          items.update(
              ctx.actor(),
              i.id(),
              i.version(),
              new LinkedHashMap<>(set),
              new LinkedHashMap<>(custom));
      if (root.json()) {
        spec.commandLine().getOut().println(Out.json(Out.item(u)));
      } else if (!root.quiet()) {
        spec.commandLine()
            .getOut()
            .println(u.version() == i.version() ? "No changes." : "Updated " + u.assetTag() + ".");
      }
      return Inv.OK;
    }
  }
}
