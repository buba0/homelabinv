package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.service.ItemService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv tag add HL-123 10gbe spare} · {@code inv tag rm HL-123 spare} (SPEC 11.2), and the
 * label-code commands of LABEL-REASSIGN.md 8: state, history, reassign, swap, claim, adopt, reuse,
 * undo.
 */
@Command(
    name = "tag",
    mixinStandardHelpOptions = true,
    description = "Add or remove tags; label codes: state, history, reassign, swap, claim, undo.",
    subcommands = {
      TagCommand.Add.class,
      TagCommand.Rm.class,
      TagLabelCommands.State.class,
      TagLabelCommands.History.class,
      TagLabelCommands.Reassign.class,
      TagLabelCommands.Swap.class,
      TagLabelCommands.Claim.class,
      TagLabelCommands.Adopt.class,
      TagLabelCommands.Reuse.class,
      TagLabelCommands.Undo.class
    })
public final class TagCommand implements Runnable {
  @ParentCommand public Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  Integer change(CommandLine.Model.CommandSpec sub, String item, List<String> tags, boolean add) {
    try (CliContext ctx = CliContext.open(root)) {
      ItemService items = new ItemService(ctx.db);
      Item i = items.resolve(item);
      List<String> now =
          add
              ? items.addTags(ctx.actor(), i.id(), tags)
              : items.removeTags(ctx.actor(), i.id(), tags);
      if (root.json()) {
        sub.commandLine().getOut().println(Out.json(now));
      } else if (!root.quiet()) {
        sub.commandLine()
            .getOut()
            .println(i.assetTag() + ": " + (now.isEmpty() ? "(no tags)" : String.join(", ", now)));
      }
      return Inv.OK;
    }
  }

  /** {@code inv tag add}. */
  @Command(name = "add", mixinStandardHelpOptions = true, description = "Add tags to an item.")
  static final class Add implements Callable<Integer> {
    @ParentCommand TagCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String item;

    @Parameters(index = "1..*", arity = "1..*")
    List<String> tags = new ArrayList<>();

    @Override
    public Integer call() {
      return parent.change(spec, item, tags, true);
    }
  }

  /** {@code inv tag rm}. */
  @Command(name = "rm", mixinStandardHelpOptions = true, description = "Remove tags from an item.")
  static final class Rm implements Callable<Integer> {
    @ParentCommand TagCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String item;

    @Parameters(index = "1..*", arity = "1..*")
    List<String> tags = new ArrayList<>();

    @Override
    public Integer call() {
      return parent.change(spec, item, tags, false);
    }
  }
}
