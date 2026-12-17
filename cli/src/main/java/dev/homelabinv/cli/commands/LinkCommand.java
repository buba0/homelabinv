package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LinkService;
import dev.homelabinv.core.service.LinkService.LinkView;
import dev.homelabinv.core.service.Permissions;
import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** FIXES F-04: {@code inv link}, {@code inv unlink}, {@code inv links}. */
public final class LinkCommand {
  private LinkCommand() {}

  static Map<String, Object> json(LinkView l) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", l.linkId().toString());
    m.put("type", l.type().code());
    m.put("label", l.label());
    m.put("other", l.other().assetTag());
    m.put("other_name", l.other().name());
    m.put("other_location", l.otherLocation());
    m.put("note", l.note());
    m.put("separated", l.separated());
    return m;
  }

  /** "Paired with HL-000231 USB receiver (HOME-OFFICE) — note". */
  public static String line(LinkView l) {
    return l.label()
        + "  "
        + l.other().assetTag()
        + "  "
        + l.other().name()
        + (l.otherLocation().isEmpty() ? "" : "  (" + l.otherLocation() + ")")
        + (l.note() == null ? "" : "  — " + l.note())
        + (l.separated() ? "  [elsewhere]" : "");
  }

  /** {@code inv link HL-230 HL-231 --type paired_with --note "Unifying receiver"}. */
  @Command(name = "link", mixinStandardHelpOptions = true, description = "Link two items.")
  public static final class Link implements Callable<Integer> {
    @ParentCommand Inv root;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "First item (tag, serial, MAC).")
    String a;

    @Parameters(index = "1", description = "Second item.")
    String b;

    @Option(names = "--type", defaultValue = "paired_with", description = "Link type code.")
    String type;

    @Option(names = "--note", description = "Optional note.")
    String note;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(root)) {
        ItemService items = new ItemService(ctx.db);
        Item x = items.resolve(a);
        Item y = items.resolve(b);
        LinkView l = new LinkService(ctx.db).link(ctx.actor(), x.id(), y.id(), type, note);
        PrintWriter out = spec.commandLine().getOut();
        if (root.json()) {
          out.println(Out.json(json(l)));
        } else if (!root.quiet()) {
          out.println(x.assetTag() + "  " + line(l));
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv unlink HL-230 HL-231 [--type paired_with]}. */
  @Command(name = "unlink", mixinStandardHelpOptions = true, description = "Remove a link.")
  public static final class Unlink implements Callable<Integer> {
    @ParentCommand Inv root;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "First item.")
    String a;

    @Parameters(index = "1", description = "Second item.")
    String b;

    @Option(names = "--type", description = "Only this link type (default: all).")
    String type;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(root)) {
        ItemService items = new ItemService(ctx.db);
        Item x = items.resolve(a);
        Item y = items.resolve(b);
        int n = new LinkService(ctx.db).unlink(ctx.actor(), x.id(), y.id(), type);
        if (!root.quiet()) {
          spec.commandLine()
              .getOut()
              .println(
                  root.json()
                      ? Out.json(Map.of("removed", n))
                      : "Unlinked " + x.assetTag() + " and " + y.assetTag() + " (" + n + ")");
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv links HL-230}. */
  @Command(name = "links", mixinStandardHelpOptions = true, description = "List an item's links.")
  public static final class Links implements Callable<Integer> {
    @ParentCommand Inv root;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Item (tag, serial, MAC).")
    String item;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(root)) {
        Permissions.require(ctx.actor(), Action.VIEW);
        Item x = new ItemService(ctx.db).resolve(item);
        List<LinkView> ls = new LinkService(ctx.db).links(x.id());
        PrintWriter out = spec.commandLine().getOut();
        if (root.json()) {
          out.println(Out.json(ls.stream().map(LinkCommand::json).toList()));
        } else {
          if (ls.isEmpty() && !root.quiet()) {
            out.println(x.assetTag() + " has no links.");
          }
          ls.forEach(l -> out.println(line(l)));
        }
        return Inv.OK;
      }
    }
  }
}
