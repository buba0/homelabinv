package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.filter.ViewService;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv views}, {@code inv views export NAME}, {@code inv views import FILE} (FILTERS.md 5.7,
 * 6.3). Saving and sharing views is done in the app.
 */
@Command(
    name = "views",
    mixinStandardHelpOptions = true,
    description = "List saved views; export or import a view file.",
    subcommands = {ViewsCommand.Export.class, ViewsCommand.Import.class})
public final class ViewsCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Option(names = "--screen", defaultValue = "items", description = "Screen (default items).")
  String screen;

  @Override
  public Integer call() {
    try (CliContext ctx = CliContext.open(root)) {
      List<ViewService.View> views = new ViewService(ctx.db).list(ctx.actor(), screen);
      PrintWriter out = spec.commandLine().getOut();
      if (root.json()) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ViewService.View v : views) {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("id", v.id().toString());
          m.put("name", v.name());
          m.put("kind", v.kind().name().toLowerCase(Locale.ROOT));
          m.put("owner", v.ownerName());
          m.put("filter", v.query());
          m.put("sort", v.sort());
          m.put("pinned", v.pinned());
          m.put("shortcut", v.shortcut());
          rows.add(m);
        }
        out.println(Out.json(rows));
        return Inv.OK;
      }
      List<List<String>> cells = new ArrayList<>();
      for (ViewService.View v : views) {
        cells.add(
            List.of(
                v.name(),
                v.kind().name().toLowerCase(Locale.ROOT),
                Out.nz(v.ownerName()),
                v.pinned() ? (v.shortcut() == null ? "yes" : "yes (" + v.shortcut() + ")") : "",
                Out.nz(v.query())));
      }
      Out.table(out, List.of("NAME", "KIND", "OWNER", "PINNED", "FILTER"), cells);
      return Inv.OK;
    }
  }

  @Command(name = "export", mixinStandardHelpOptions = true, description = "Write a view as JSON.")
  public static final class Export implements Callable<Integer> {
    @ParentCommand ViewsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "View name.")
    String name;

    @Option(
        names = {"-o", "--out"},
        description = "File (default: stdout).")
    Path file;

    @Override
    public Integer call() throws Exception {
      try (CliContext ctx = CliContext.open(parent.root)) {
        ViewService vs = new ViewService(ctx.db);
        ViewService.View v =
            vs.byName(ctx.actor(), parent.screen, name)
                .orElseThrow(() -> new NotFoundException("No view called " + name + "."));
        String json = vs.export(v);
        if (file == null) {
          spec.commandLine().getOut().println(json);
        } else {
          Files.writeString(file, json + "\n", StandardCharsets.UTF_8);
        }
        return Inv.OK;
      }
    }
  }

  @Command(
      name = "import",
      mixinStandardHelpOptions = true,
      description = "Save a view file as one of your views.")
  public static final class Import implements Callable<Integer> {
    @ParentCommand ViewsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "A *.homelabinv-view.json file.")
    Path file;

    @Option(names = "--name", description = "Save under this name instead.")
    String name;

    @Override
    public Integer call() throws Exception {
      try (CliContext ctx = CliContext.open(parent.root)) {
        ViewService vs = new ViewService(ctx.db);
        ViewService.Imported imp = vs.read(Files.readString(file, StandardCharsets.UTF_8));
        ViewService.Input in = imp.input();
        if (name != null) {
          in =
              new ViewService.Input(
                  null,
                  0,
                  in.screen(),
                  name,
                  in.spec(),
                  in.sort(),
                  in.columns(),
                  in.grouping(),
                  false,
                  false,
                  false,
                  null,
                  false);
        }
        ViewService.View v = vs.save(ctx.actor(), in);
        PrintWriter out = spec.commandLine().getOut();
        out.println("Saved view " + v.name() + ".");
        if (!imp.dropped().isEmpty()) {
          out.println(
              "Dropped conditions on fields this inventory doesn't have: "
                  + String.join(", ", imp.dropped()));
        }
        return Inv.OK;
      }
    }
  }
}
