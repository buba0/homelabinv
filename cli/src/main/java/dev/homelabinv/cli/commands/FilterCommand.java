package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.filter.Field;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ListFilterService;
import dev.homelabinv.core.filter.Screens;
import dev.homelabinv.core.filter.TextFilter;
import dev.homelabinv.core.search.SearchService;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv filter explain '…'} and {@code inv filter fields} (FILTERS.md 6.3). */
@Command(
    name = "filter",
    mixinStandardHelpOptions = true,
    description = "Check a filter or list the fields you can filter on.",
    subcommands = {FilterCommand.Explain.class, FilterCommand.Fields.class})
public final class FilterCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public Integer call() {
    spec.commandLine().usage(spec.commandLine().getOut());
    return Inv.OK;
  }

  static final String SCREENS =
      " items, locations, pending-labels, batches, activity, audits, loans, label-jobs,"
          + " categories, users.";

  /** The screen key for a typed name ("pending-labels" → pendingLabels); unknown: exit 2. */
  static String screenKey(String typed) {
    return Screens.key(typed)
        .orElseThrow(
            () ->
                new dev.homelabinv.core.error.ValidationException(
                    "screen_invalid", "screen", "No list called " + typed + ". Lists:" + SCREENS));
  }

  @Command(
      name = "explain",
      mixinStandardHelpOptions = true,
      description = "Show what a filter means: the Reads: sentence, the tidy text and the tree.")
  public static final class Explain implements Callable<Integer> {
    @ParentCommand FilterCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(
        arity = "1..*",
        description =
            "The filter, e.g. 'loc:RACKA warranty:next90d'. Put -- first if it starts with -.")
    List<String> words;

    @CommandLine.Option(
        names = "--screen",
        defaultValue = "items",
        description = "The list:" + SCREENS)
    String screen;

    @Override
    public Integer call() {
      String key = screenKey(screen);
      try (CliContext ctx = CliContext.open(parent.root)) {
        String text = String.join(" ", words);
        FilterSpec s =
            "items".equals(key)
                ? new SearchService(ctx.db).parse(text) // throws with the position
                : new ListFilterService(ctx.db).parse(key, text);
        PrintWriter out = spec.commandLine().getOut();
        String[] tidyAndReads =
            ctx.db
                .jdbi()
                .withHandle(
                    h -> {
                      TextFilter tf = ListFilterService.textFilter(h, key);
                      return new String[] {tf.print(s), tf.reads(s)};
                    });
        int count = new ListFilterService(ctx.db).count(key, s);
        if (parent.root.json()) {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("text", tidyAndReads[0]);
          m.put("reads", tidyAndReads[1]);
          m.put("count", count);
          m.put("spec", dev.homelabinv.core.util.Json.readMap(s.json()));
          out.println(Out.json(m));
          return Inv.OK;
        }
        out.println("Reads: " + tidyAndReads[1]);
        out.println("Text:  " + tidyAndReads[0]);
        out.println(
            ("items".equals(key) ? "Items" : Screens.list(key).orElseThrow().label())
                + ": "
                + count);
        out.println("Tree:  " + s.json());
        return Inv.OK;
      }
    }
  }

  @Command(
      name = "fields",
      mixinStandardHelpOptions = true,
      description = "List every field: short name, type and the operators it takes.")
  public static final class Fields implements Callable<Integer> {
    @ParentCommand FilterCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @CommandLine.Option(
        names = "--screen",
        defaultValue = "items",
        description = "The list whose fields to show:" + SCREENS)
    String screen;

    @Override
    public Integer call() {
      String key = screenKey(screen);
      try (CliContext ctx = CliContext.open(parent.root)) {
        FieldRegistry reg = ctx.db.jdbi().withHandle(h -> Screens.registry(h, key));
        PrintWriter out = spec.commandLine().getOut();
        if (parent.root.json()) {
          List<Map<String, Object>> rows = new ArrayList<>();
          for (Field f : reg.fields()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", f.key());
            m.put("name", f.shortName());
            m.put("aliases", f.aliases());
            m.put("group", f.group());
            m.put("label", f.label());
            m.put("type", f.type().name().toLowerCase(Locale.ROOT));
            m.put("operators", f.type().ops.stream().map(c -> c.key()).toList());
            rows.add(m);
          }
          out.println(Out.json(rows));
          return Inv.OK;
        }
        List<List<String>> cells = new ArrayList<>();
        for (var g : reg.grouped().entrySet()) {
          for (Field f : g.getValue()) {
            cells.add(
                List.of(
                    f.shortName(),
                    f.label(),
                    g.getKey(),
                    f.type().name().toLowerCase(Locale.ROOT),
                    String.join(" ", f.aliases())));
          }
        }
        Out.table(out, List.of("NAME", "FIELD", "GROUP", "TYPE", "ALSO"), cells);
        return Inv.OK;
      }
    }
  }
}
