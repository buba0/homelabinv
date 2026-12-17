package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.scan.AuditService;
import dev.homelabinv.core.service.LocationService;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv audit start HOME-LAB-SH2} · {@code inv audit scan} · {@code inv audit finish} (SPEC
 * 7.5).
 */
@Command(
    name = "audit",
    mixinStandardHelpOptions = true,
    description = "Stock check from a terminal.",
    subcommands = {
      AuditCommand.Start.class,
      AuditCommand.Scan.class,
      AuditCommand.Show.class,
      AuditCommand.Finish.class
    })
public final class AuditCommand implements Runnable {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  /** The session: an explicit location code, else the user's newest open audit. */
  static AuditService.Session pick(CliContext ctx, String loc) {
    AuditService a = new AuditService(ctx.db);
    if (loc != null) {
      Location l = new LocationService(ctx.db).byCode(loc);
      return a.forLocation(l.id()).stream()
          .filter(AuditService.Session::open)
          .findFirst()
          .orElseThrow(() -> new NotFoundException("No open audit for " + l.code() + "."));
    }
    List<AuditService.Session> open = a.openFor(ctx.actor());
    if (open.isEmpty()) {
      throw new NotFoundException("No open audit. Start one: inv audit start <location>");
    }
    return open.get(0);
  }

  static void progress(PrintWriter out, AuditService.State st) {
    out.println(
        "Audit "
            + st.session().title()
            + ": "
            + st.foundCount()
            + " / "
            + st.expectedTotal()
            + " found, "
            + st.problems().size()
            + " problem(s)");
  }

  /** Start (or reopen). */
  @Command(
      name = "start",
      mixinStandardHelpOptions = true,
      description =
          "Start an audit of a location, or of the items of a filter or view (--filter/--view).")
  public static final class Start implements Callable<Integer> {
    @ParentCommand AuditCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(
        index = "0",
        arity = "0..1",
        description = "The location (optional with --filter/--view: where you audit).")
    String location;

    @Option(names = "--no-children", description = "Only this location, not sub-locations.")
    boolean noChildren;

    /** FILTERS 7.2 "New audit from filter": expected items = the filter's result. */
    @CommandLine.Mixin FilterOptions filters = new FilterOptions();

    @Option(names = "--name", description = "Name of a filter audit (default: the view or filter).")
    String name;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        AuditService a = new AuditService(ctx.db);
        if (!filters.none()) {
          Location where = location == null ? null : new LocationService(ctx.db).byCode(location);
          var target = filters.target(ctx);
          AuditService.Session s =
              a.startFromFilter(
                  ctx.actor(),
                  name != null ? name : target.label(),
                  target.spec(),
                  where == null ? null : where.id());
          spec.commandLine().getOut().println("Audit id " + s.id());
          progress(spec.commandLine().getOut(), a.state(s.id()));
          return Inv.OK;
        }
        if (location == null) {
          spec.commandLine().getErr().println("Give a location, or --filter / --view.");
          return Inv.VALIDATION;
        }
        Location l = new LocationService(ctx.db).byCode(location);
        AuditService.Session s = a.start(ctx.actor(), l.id(), !noChildren);
        progress(spec.commandLine().getOut(), a.state(s.id()));
        return Inv.OK;
      }
    }
  }

  /** Scan codes from stdin. */
  @Command(
      name = "scan",
      mixinStandardHelpOptions = true,
      description = "Read codes from stdin into the open audit.")
  public static final class Scan implements Callable<Integer> {
    @ParentCommand AuditCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(
        names = "--loc",
        description = "The audited location (default: your newest open audit).")
    String loc;

    @Option(names = "--move-here", description = "Move misplaced items here without asking.")
    boolean moveHere;

    @Override
    public Integer call() throws Exception {
      PrintWriter out = spec.commandLine().getOut();
      try (CliContext ctx = CliContext.open(parent.root)) {
        AuditService a = new AuditService(ctx.db);
        AuditService.Session s = pick(ctx, loc);
        BufferedReader in =
            new BufferedReader(new InputStreamReader(parent.root.stdin(), StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
          if (line.isBlank()) {
            continue;
          }
          AuditService.ScanOutcome o = a.scan(ctx.actor(), s.id(), line);
          switch (o.result()) {
            case "found" -> out.println("✓ found " + o.item().assetTag() + " " + o.item().name());
            case "duplicate" -> out.println("  already scanned " + o.code());
            case "unknown" -> out.println("✗ unknown " + o.code());
            default -> {
              if (moveHere) {
                a.moveHere(ctx.actor(), s.id(), o.item().id());
                out.println(
                    "→ moved here " + o.item().assetTag() + " (was in " + o.livesIn() + ")");
              } else {
                out.println("✗ misplaced " + o.item().assetTag() + " belongs in " + o.livesIn());
              }
            }
          }
          out.flush();
        }
        progress(out, a.state(s.id()));
        return Inv.OK;
      }
    }
  }

  /** Progress and the three lists. */
  @Command(
      name = "show",
      mixinStandardHelpOptions = true,
      description = "Show expected, found and problems.")
  public static final class Show implements Callable<Integer> {
    @ParentCommand AuditCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--loc")
    String loc;

    @Override
    public Integer call() {
      PrintWriter out = spec.commandLine().getOut();
      try (CliContext ctx = CliContext.open(parent.root)) {
        AuditService.State st = new AuditService(ctx.db).state(pick(ctx, loc).id());
        progress(out, st);
        out.println("Expected, not scanned yet:");
        for (Item i : st.expected()) {
          out.println("  " + i.assetTag() + "  " + i.name());
        }
        out.println("Problems:");
        for (AuditService.ScanOutcome p : st.problems()) {
          out.println(
              "  "
                  + p.result()
                  + "  "
                  + (p.item() == null
                      ? p.code()
                      : p.item().assetTag() + " (in " + p.livesIn() + ")"));
        }
        return Inv.OK;
      }
    }
  }

  /** Finish with a summary. */
  @Command(
      name = "finish",
      mixinStandardHelpOptions = true,
      description = "Finish the audit and show the summary.")
  public static final class Finish implements Callable<Integer> {
    @ParentCommand AuditCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--loc")
    String loc;

    @Option(names = "--mark-lost", description = "Mark every missing item as lost.")
    boolean markLost;

    @Override
    public Integer call() {
      PrintWriter out = spec.commandLine().getOut();
      try (CliContext ctx = CliContext.open(parent.root)) {
        AuditService a = new AuditService(ctx.db);
        UUID id = pick(ctx, loc).id();
        AuditService.Summary s = a.finish(ctx.actor(), id);
        if (parent.root.json()) {
          out.println(
              Out.json(
                  java.util.Map.of(
                      "found", s.found(),
                      "missing", s.missing().stream().map(Item::assetTag).toList(),
                      "moved_here", s.movedHere(),
                      "unknown", s.unknown(),
                      "notes", s.notes())));
        } else {
          out.println(
              s.found()
                  + " found, "
                  + s.missing().size()
                  + " missing, "
                  + s.movedHere()
                  + " moved here, "
                  + s.unknown()
                  + " unknown");
          for (String n : s.notes()) {
            out.println("  note: " + n);
          }
          for (Item i : s.missing()) {
            out.println("  missing " + i.assetTag() + "  " + i.name());
          }
        }
        if (markLost) {
          for (Item i : s.missing()) {
            a.markLost(ctx.actor(), i, null);
            out.println("  " + i.assetTag() + " marked lost");
          }
        }
        return Inv.OK;
      }
    }
  }
}
