package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.LabelJob;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import javax.imageio.ImageIO;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv print HL-123 --printer "Zebra 40x25" --copies 2} and subcommands (SPEC 11.2). */
@Command(
    name = "print",
    mixinStandardHelpOptions = true,
    description = "Print item labels. Defaults: default printer, the category's template.",
    subcommands = {
      PrintCommand.Loc.class,
      PrintCommand.Test.class,
      PrintCommand.Calibrate.class,
      PrintCommand.Jobs.class,
      PrintCommand.Retry.class,
      PrintCommand.Cancel.class,
      PrintCommand.Preview.class,
      PrintCommand.Devices.class
    })
public final class PrintCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(arity = "0..*", description = "Asset tags.")
  List<String> items = new ArrayList<>();

  @Option(names = "--printer")
  String printer;

  @Option(names = "--template")
  String template;

  @Option(names = "--copies", defaultValue = "1")
  int copies;

  /** FILTERS 6.3, 7.2: labels for every item of a filter or a view. */
  @CommandLine.Mixin FilterOptions filters = new FilterOptions();

  @Option(
      names = {"--yes", "-y"},
      description = "With --filter/--view: don't ask \"Print N labels?\" first.")
  boolean yes;

  @Override
  public Integer call() {
    if (items.isEmpty() && filters.none()) {
      spec.commandLine().usage(spec.commandLine().getOut());
      return Inv.VALIDATION;
    }
    try (CliContext ctx = CliContext.open(root)) {
      ItemService is = new ItemService(ctx.db);
      List<Item> list = new ArrayList<>(items.stream().map(is::resolve).toList());
      if (!filters.none()) {
        var target = filters.target(ctx);
        List<Item> found =
            new dev.homelabinv.core.search.SearchService(ctx.db)
                    .all(
                        target.spec(),
                        dev.homelabinv.core.search.ItemSearchDao.Sort.parse("asset_tag"))
                    .stream()
                    .map(dev.homelabinv.core.search.ItemRow::item)
                    .toList();
        if (found.isEmpty()) {
          spec.commandLine().getErr().println("No items match.");
          return Inv.VALIDATION;
        }
        if (!yes && !confirm(found.size())) {
          return Inv.VALIDATION;
        }
        list.addAll(found);
      }
      PrintService ps = new PrintService(ctx.db);
      Printer p = ps.printer(printer);
      LabelTemplate t = template == null ? null : ps.template(template);
      PrintService.Outcome o = ps.print(ctx.actor(), p, t, ps.itemTargets(list), copies);
      report(root, spec.commandLine().getOut(), p, o, list.size());
      return Inv.OK;
    }
  }

  /** "Print 23 labels? [y/N]" at a terminal; piped, --yes is required (FILTERS 6.3). */
  private boolean confirm(int n) {
    PrintWriter err = spec.commandLine().getErr();
    if (!root.terminal()) {
      err.println(n + " items match. Add --yes to print their labels.");
      return false;
    }
    PrintWriter out = spec.commandLine().getOut();
    out.print("Print " + n + (n == 1 ? " label" : " labels") + "? [y/N] ");
    out.flush();
    try {
      String a =
          new java.io.BufferedReader(
                  new java.io.InputStreamReader(
                      root.stdin(), java.nio.charset.StandardCharsets.UTF_8))
              .readLine();
      return a != null && (a.trim().equalsIgnoreCase("y") || a.trim().equalsIgnoreCase("yes"));
    } catch (java.io.IOException e) {
      return false;
    }
  }

  static void report(Inv root, PrintWriter out, Printer p, PrintService.Outcome o, int labels) {
    if (root.json()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("mode", o.mode());
      m.put("printer", p.name());
      m.put("labels", labels);
      if (o.jobId() != null) {
        m.put("job", o.jobId().toString());
      }
      if (o.pdf() != null) {
        m.put("pdf", o.pdf().toString());
      }
      if (o.warning() != null) {
        m.put("warning", o.warning());
      }
      out.println(Out.json(m));
      return;
    }
    if (root.quiet()) {
      return;
    }
    switch (o.mode()) {
      case "sent" -> out.println(labels + " label(s) sent to " + p.name());
      case "pdf" -> out.println("PDF saved: " + o.pdf());
      default -> {
        out.println("Queued job " + o.jobId() + " for agent " + p.agentName());
        if (o.warning() != null) {
          out.println("warning: " + o.warning());
        }
      }
    }
  }

  /** {@code inv print loc HOME-LAB-RACKA}. */
  @Command(name = "loc", mixinStandardHelpOptions = true, description = "Print a location label.")
  public static final class Loc implements Callable<Integer> {
    @ParentCommand PrintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(arity = "1..*")
    List<String> codes;

    @Option(names = "--printer")
    String printer;

    @Option(names = "--template")
    String template;

    @Option(names = "--copies", defaultValue = "1")
    int copies;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        LocationService ls = new LocationService(ctx.db);
        PrintService ps = new PrintService(ctx.db);
        List<PrintService.Target> targets = new ArrayList<>();
        for (String c : codes) {
          Location l = ls.byCode(c);
          targets.add(ps.locationTarget(l));
        }
        Printer p = ps.printer(printer);
        LabelTemplate t = template == null ? null : ps.template(template);
        PrintService.Outcome o = ps.print(ctx.actor(), p, t, targets, copies);
        report(parent.root, spec.commandLine().getOut(), p, o, targets.size());
        return Inv.OK;
      }
    }
  }

  /** {@code inv print test --printer "DYMO LM280"}. */
  @Command(name = "test", mixinStandardHelpOptions = true, description = "Print a test label.")
  public static final class Test implements Callable<Integer> {
    @ParentCommand PrintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--printer")
    String printer;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        PrintService ps = new PrintService(ctx.db);
        Printer p = ps.printer(printer);
        report(parent.root, spec.commandLine().getOut(), p, ps.test(ctx.actor(), p), 1);
        return Inv.OK;
      }
    }
  }

  /** {@code inv print devices}: the USB HID devices this machine sees (FIXES B-01). */
  @Command(
      name = "devices",
      mixinStandardHelpOptions = true,
      description = "List the USB HID devices on this computer, DYMO label makers first.")
  public static final class Devices implements Callable<Integer> {
    @ParentCommand PrintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      var out = spec.commandLine().getOut();
      var list =
          dev.homelabinv.core.print.DymoUsb.list().stream()
              .sorted((a, b) -> Boolean.compare(b.dymo(), a.dymo()))
              .toList();
      if (parent.root.json()) {
        out.println(dev.homelabinv.core.util.Json.write(list));
        return Inv.OK;
      }
      out.println(
          list.size() + " HID device(s) on " + dev.homelabinv.core.service.Actor.localHost());
      for (var d : list) {
        out.println((d.dymo() ? "DYMO " : "     ") + d);
        if (d.dymo()) {
          out.println("     connection: " + d.modelConnection() + "  or  " + d.pathConnection());
        }
      }
      return Inv.OK;
    }
  }

  /** {@code inv print calibrate --printer "Zebra 40x25"}: sends ~JC. */
  @Command(
      name = "calibrate",
      mixinStandardHelpOptions = true,
      description = "Zebra media calibration (~JC).")
  public static final class Calibrate implements Callable<Integer> {
    @ParentCommand PrintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--printer")
    String printer;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        PrintService ps = new PrintService(ctx.db);
        Printer p = ps.printer(printer);
        report(parent.root, spec.commandLine().getOut(), p, ps.calibrate(ctx.actor(), p), 0);
        return Inv.OK;
      }
    }
  }

  /** {@code inv print jobs --failed}. */
  @Command(name = "jobs", mixinStandardHelpOptions = true, description = "Show the print queue.")
  public static final class Jobs implements Callable<Integer> {
    @ParentCommand PrintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--failed")
    boolean failed;

    @Option(names = "--status", description = "queued, claimed, printed, failed, cancelled")
    String status;

    @Option(names = "--limit", defaultValue = "50")
    int limit;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<LabelJob> jobs =
            new PrintService(ctx.db)
                .jobs(failed ? "failed" : status, Math.max(1, Math.min(limit, 500)));
        PrintWriter out = spec.commandLine().getOut();
        if (parent.root.json()) {
          out.println(
              Out.json(
                  jobs.stream()
                      .map(
                          j -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("id", j.id().toString());
                            m.put("printer", j.printerName());
                            m.put("template", j.templateName());
                            m.put("status", j.status());
                            m.put("claimed_by", j.claimedBy());
                            m.put("error", j.error());
                            m.put("created_at", j.createdAt().toString());
                            return m;
                          })
                      .toList()));
          return Inv.OK;
        }
        List<List<String>> rows = new ArrayList<>();
        for (LabelJob j : jobs) {
          rows.add(
              List.of(
                  j.id().toString().substring(0, 13),
                  Out.TIME.format(j.createdAt()),
                  j.printerName(),
                  j.status(),
                  Out.nz(j.claimedBy()),
                  Out.nz(j.error())));
        }
        Out.table(out, List.of("JOB", "CREATED", "PRINTER", "STATUS", "AGENT", "ERROR"), rows);
        return Inv.OK;
      }
    }
  }

  /** {@code inv print retry <job-id>}. */
  @Command(name = "retry", mixinStandardHelpOptions = true, description = "Retry a failed job.")
  public static final class Retry implements Callable<Integer> {
    @ParentCommand PrintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Job id (or its first characters).")
    String job;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        PrintService ps = new PrintService(ctx.db);
        LabelJob j = ps.job(job);
        ps.retry(ctx.actor(), j.id());
        if (!parent.root.quiet()) {
          spec.commandLine().getOut().println("Job " + j.id() + ": " + ps.job(j.id()).status());
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv print cancel <job-id>}. */
  @Command(name = "cancel", mixinStandardHelpOptions = true, description = "Cancel a queued job.")
  public static final class Cancel implements Callable<Integer> {
    @ParentCommand PrintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String job;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        PrintService ps = new PrintService(ctx.db);
        LabelJob j = ps.job(job);
        ps.cancel(ctx.actor(), j.id());
        if (!parent.root.quiet()) {
          spec.commandLine().getOut().println("Job " + j.id() + " cancelled");
        }
        return Inv.OK;
      }
    }
  }

  /**
   * {@code inv print preview HL-123 --template "Zebra – item" --out label.png} or {@code --zpl}.
   */
  @Command(
      name = "preview",
      mixinStandardHelpOptions = true,
      description = "Save the rendered PNG, or print the ZPL.")
  public static final class Preview implements Callable<Integer> {
    @ParentCommand PrintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Asset tag or location code.")
    String target;

    @Option(names = "--printer")
    String printer;

    @Option(names = "--template")
    String template;

    @Option(names = "--out", description = "PNG file to write.")
    Path out;

    @Option(names = "--zpl", description = "Print the ZPL to stdout.")
    boolean zpl;

    @Override
    public Integer call() throws Exception {
      try (CliContext ctx = CliContext.open(parent.root)) {
        PrintService ps = new PrintService(ctx.db);
        LabelTemplate t = template == null ? null : ps.template(template);
        Printer p;
        if (printer != null) {
          p = ps.printer(printer);
        } else if (t != null) {
          String fam = t.printerFamily();
          p =
              ps.printers().stream()
                  .filter(x -> x.family().equals(fam))
                  .findFirst()
                  .orElseGet(() -> ps.printer((String) null));
        } else {
          p = ps.printer((String) null);
        }
        if (zpl && !p.family().equals("zebra")) {
          p = ps.printers().stream().filter(x -> x.family().equals("zebra")).findFirst().orElse(p);
        }
        PrintService.Target tg;
        if (target.matches("(?i)^[A-Z]{1,6}-?\\d+$")) {
          Item i = new ItemService(ctx.db).resolve(target);
          tg = ps.itemTargets(List.of(i)).get(0);
        } else {
          tg = ps.locationTarget(new LocationService(ctx.db).byCode(target));
        }
        PrintService.Rendered r = ps.render(p, t, List.of(tg), 1);
        PrintWriter w = spec.commandLine().getOut();
        if (zpl) {
          if (r.zpl() == null) {
            throw new dev.homelabinv.core.error.ValidationException(
                "not_zebra", "template", "--zpl needs a Zebra template.");
          }
          w.print(r.zpl());
          w.flush();
        }
        if (out != null) {
          Path parentDir = out.toAbsolutePath().getParent();
          if (parentDir != null) {
            Files.createDirectories(parentDir);
          }
          ImageIO.write(r.previews().get(0), "png", out.toFile());
          if (!parent.root.quiet() && !zpl) {
            w.println("Saved " + out + " (" + r.first().name() + ")");
          }
        }
        return Inv.OK;
      }
    }
  }
}
