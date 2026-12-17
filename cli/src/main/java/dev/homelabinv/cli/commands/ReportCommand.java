package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.service.ReportService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * {@code inv report power --csv power.csv} (SPEC 10.6, 11.2); {@code --view NAME} / {@code --filter
 * TEXT} limit a report to those items (FILTERS 7.2).
 */
@Command(
    name = "report",
    mixinStandardHelpOptions = true,
    description = "Reports: value, power, disks, insurance. Prints a table, or writes CSV/PDF.")
public final class ReportCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(index = "0", description = "value, power, disks or insurance")
  String name;

  @Option(names = "--csv", description = "Write CSV to this file ('-' = stdout).")
  String csv;

  @Option(names = "--pdf", description = "Write a PDF to this file.")
  Path pdf;

  /** FILTERS 7.2: "Limit to" a view or a filter. */
  @CommandLine.Mixin FilterOptions limit = new FilterOptions();

  @Override
  public Integer call() throws Exception {
    try (CliContext ctx = CliContext.open(root)) {
      ReportService rs = new ReportService(ctx.db);
      ReportService.Table t;
      if (limit.none()) {
        t = rs.report(name);
      } else {
        var target = limit.target(ctx);
        t = rs.report(name, target.spec(), target.label());
      }
      var out = spec.commandLine().getOut();
      if (csv != null) {
        if (csv.equals("-")) {
          out.print(t.csv());
        } else {
          Files.writeString(Path.of(csv), t.csv(), StandardCharsets.UTF_8);
        }
      }
      if (pdf != null) {
        Files.write(pdf, rs.pdf(t));
      }
      if (csv == null && pdf == null) {
        if (root.json()) {
          List<Map<String, String>> rows =
              t.rows().stream()
                  .map(
                      r -> {
                        Map<String, String> m = new LinkedHashMap<>();
                        for (int i = 0; i < t.headers().size(); i++) {
                          m.put(t.headers().get(i), i < r.size() ? r.get(i) : "");
                        }
                        return m;
                      })
                  .toList();
          out.println(Out.json(rows));
        } else {
          out.println(t.title());
          Out.table(out, t.headers(), t.rows());
        }
      }
      return Inv.OK;
    }
  }
}
