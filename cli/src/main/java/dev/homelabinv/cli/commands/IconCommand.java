package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.service.IconService;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * Your own category icons, shared by every device: {@code inv icon ls|add|rm}. Use one with {@code
 * inv cat edit "Mini UPS" --icon custom:mini-ups}.
 */
@Command(
    name = "icon",
    mixinStandardHelpOptions = true,
    description = "Your own icons for categories (stored in the database).",
    subcommands = {IconCommand.Ls.class, IconCommand.Add.class, IconCommand.Rm.class})
public final class IconCommand implements Runnable {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  /** {@code inv icon ls}. */
  @Command(name = "ls", mixinStandardHelpOptions = true, description = "List your own icons.")
  static final class Ls implements Callable<Integer> {
    @ParentCommand IconCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      PrintWriter out = spec.commandLine().getOut();
      try (CliContext ctx = CliContext.open(parent.root)) {
        IconService s = new IconService(ctx.db);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (IconService.CustomIcon i : s.list()) {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("name", i.name());
          m.put("ref", i.ref());
          m.put("size", i.width() + "x" + i.height());
          m.put("used_by", s.usedBy(i.name()));
          rows.add(m);
        }
        if (parent.root.json()) {
          out.println(Out.json(rows));
        } else if (rows.isEmpty()) {
          out.println("No icons of your own yet. Add one: inv icon add <file> --name <name>");
        } else {
          for (Map<String, Object> m : rows) {
            @SuppressWarnings("unchecked")
            List<String> users = (List<String>) m.get("used_by");
            out.println(
                m.get("ref")
                    + "  "
                    + m.get("size")
                    + (users.isEmpty() ? "" : "  used by " + String.join(", ", users)));
          }
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv icon add ups.png --name mini-ups}. */
  @Command(
      name = "add",
      mixinStandardHelpOptions = true,
      description = "Add a picture (PNG, JPEG, GIF, BMP) as an icon.")
  static final class Add implements Callable<Integer> {
    @ParentCommand IconCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Picture file.")
    Path file;

    @Option(names = "--name", description = "Icon name (default: the file name).")
    String name;

    @Override
    public Integer call() throws java.io.IOException {
      try (CliContext ctx = CliContext.open(parent.root)) {
        String n =
            name != null ? name : file.getFileName().toString().replaceFirst("\\.[^.]+$", "");
        IconService.CustomIcon i =
            new IconService(ctx.db).add(ctx.actor(), n, Files.readAllBytes(file));
        if (!parent.root.quiet()) {
          spec.commandLine().getOut().println("Added " + i.ref());
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv icon rm mini-ups} (admin; refused while a category uses it). */
  @Command(name = "rm", mixinStandardHelpOptions = true, description = "Delete an icon (admin).")
  static final class Rm implements Callable<Integer> {
    @ParentCommand IconCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Icon name (with or without custom:).")
    String name;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        IconService s = new IconService(ctx.db);
        String n = IconService.customName(name) != null ? IconService.customName(name) : name;
        IconService.CustomIcon i =
            s.list().stream()
                .filter(x -> x.name().equals(n))
                .findFirst()
                .orElseThrow(
                    () -> new dev.homelabinv.core.error.NotFoundException("No icon " + n + "."));
        s.delete(ctx.actor(), i.id());
        if (!parent.root.quiet()) {
          spec.commandLine().getOut().println("Deleted " + i.ref());
        }
        return Inv.OK;
      }
    }
  }
}
