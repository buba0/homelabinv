package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.MaintenanceService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv maint due} · {@code inv maint log HL-077 --plan "UPS self-test" --summary "passed"}
 * (SPEC 8.3).
 */
@Command(
    name = "maint",
    mixinStandardHelpOptions = true,
    description = "Maintenance.",
    subcommands = {MaintCommand.Due.class, MaintCommand.Log.class, MaintCommand.Plans.class})
public final class MaintCommand implements Runnable {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  /** The due list. */
  @Command(
      name = "due",
      mixinStandardHelpOptions = true,
      description = "Overdue and upcoming maintenance.")
  public static final class Due implements Callable<Integer> {
    @ParentCommand MaintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--days", defaultValue = "30", description = "Look ahead (default 30).")
    int days;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<MaintenanceService.Due> due = new MaintenanceService(ctx.db).due(days);
        if (parent.root.json()) {
          spec.commandLine()
              .getOut()
              .println(
                  Out.json(
                      due.stream()
                          .map(
                              d ->
                                  java.util.Map.of(
                                      "due",
                                      d.dueOn().toString(),
                                      "task",
                                      d.title(),
                                      "asset_tag",
                                      d.assetTag(),
                                      "name",
                                      d.itemName()))
                          .toList()));
          return Inv.OK;
        }
        List<List<String>> rows = new ArrayList<>();
        LocalDate today = LocalDate.now();
        for (MaintenanceService.Due d : due) {
          rows.add(
              List.of(
                  d.dueOn().toString() + (d.dueOn().isBefore(today) ? " OVERDUE" : ""),
                  d.title(),
                  d.assetTag(),
                  d.itemName()));
        }
        Out.table(spec.commandLine().getOut(), List.of("DUE", "TASK", "TAG", "NAME"), rows);
        return Inv.OK;
      }
    }
  }

  /** Log done. */
  @Command(
      name = "log",
      mixinStandardHelpOptions = true,
      description = "Log maintenance done on an item.")
  public static final class Log implements Callable<Integer> {
    @ParentCommand MaintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String item;

    @Option(names = "--plan", description = "Plan title (moves its next due date).")
    String plan;

    @Option(names = "--summary", required = true)
    String summary;

    @Option(
        names = "--action",
        description =
            "firmware_update, cleaning, part_replaced, battery_replaced, repair, inspection, test, other")
    String action;

    @Option(names = "--date", description = "YYYY-MM-DD (default today)")
    String date;

    @Option(names = "--cost")
    BigDecimal cost;

    @Option(names = "--part", description = "Part used, e.g. HL-000200x4 (repeatable).")
    List<String> parts = new ArrayList<>();

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        ItemService is = new ItemService(ctx.db);
        MaintenanceService ms = new MaintenanceService(ctx.db);
        Item i = is.resolve(item);
        UUID planId = null;
        String act = action;
        if (plan != null) {
          MaintenanceService.Plan p =
              ms.plansFor(i.id()).stream()
                  .filter(
                      x ->
                          x.title().equalsIgnoreCase(plan)
                              || x.title()
                                  .toLowerCase(java.util.Locale.ROOT)
                                  .contains(plan.toLowerCase(java.util.Locale.ROOT)))
                  .findFirst()
                  .orElseThrow(
                      () ->
                          new NotFoundException(
                              "No plan \"" + plan + "\" for " + i.assetTag() + "."));
          planId = p.id();
          if (act == null) {
            String t = p.title().toLowerCase(java.util.Locale.ROOT);
            act =
                t.contains("battery")
                    ? "battery_replaced"
                    : t.contains("firmware")
                        ? "firmware_update"
                        : t.contains("clean")
                            ? "cleaning"
                            : t.contains("test") ? "test" : "inspection";
          }
        }
        List<MaintenanceService.Part> ps = new ArrayList<>();
        for (String s : parts) {
          String[] tq = s.split("[xX×]");
          try {
            ps.add(
                new MaintenanceService.Part(
                    is.resolve(tq[0]).id(),
                    tq.length > 1 ? new BigDecimal(tq[1]) : BigDecimal.ONE));
          } catch (NumberFormatException e) {
            throw new ValidationException("part_invalid", "part", "--part: TAG or TAGxQTY");
          }
        }
        LocalDate on;
        try {
          on = date == null ? null : LocalDate.parse(date);
        } catch (java.time.format.DateTimeParseException e) {
          throw new ValidationException("date_invalid", "date", "--date: YYYY-MM-DD");
        }
        MaintenanceService.Log l =
            ms.log(ctx.actor(), i.id(), planId, on, act, summary, cost, null, ps, null);
        if (!parent.root.quiet()) {
          spec.commandLine()
              .getOut()
              .println(
                  "Logged "
                      + l.performedOn()
                      + " "
                      + l.action()
                      + " on "
                      + i.assetTag()
                      + ": "
                      + l.summary());
        }
        return Inv.OK;
      }
    }
  }

  /** List plans. */
  @Command(name = "plans", mixinStandardHelpOptions = true, description = "List maintenance plans.")
  public static final class Plans implements Callable<Integer> {
    @ParentCommand MaintCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<List<String>> rows = new ArrayList<>();
        for (MaintenanceService.Plan p : new MaintenanceService(ctx.db).plans()) {
          rows.add(
              List.of(
                  p.title(),
                  p.itemTag() != null ? p.itemTag() : "category " + p.categoryName(),
                  p.intervalDays() + " d",
                  p.nextDue().toString(),
                  p.active() ? "on" : "off"));
        }
        Out.table(
            spec.commandLine().getOut(), List.of("PLAN", "FOR", "EVERY", "NEXT", "ACTIVE"), rows);
        return Inv.OK;
      }
    }
  }
}
