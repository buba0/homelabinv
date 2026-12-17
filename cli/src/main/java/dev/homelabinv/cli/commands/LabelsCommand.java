package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.LabelJob;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.Label;
import dev.homelabinv.core.service.LabelPoolService.State;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.core.util.AssetTags;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv labels …} (PENDING-LABELS.md 9.1): pre-printed labels that aren't items yet. Exit
 * codes: 0 done, 1 error, 2 usage, 3 wrong state, 4 conflict ({@link Inv#handle}).
 */
@Command(
    name = "labels",
    mixinStandardHelpOptions = true,
    description = "Pre-printed labels that aren't items yet (Pending Labels).",
    subcommands = {
      LabelsCommand.Batch.class,
      LabelsCommand.Ls.class,
      LabelsCommand.Show.class,
      LabelsCommand.Fill.class,
      LabelsCommand.Draft.class,
      LabelsCommand.VoidCmd.class,
      LabelsCommand.Unvoid.class,
      LabelsCommand.Printed.class,
      LabelsCommand.Reprint.class,
      LabelsCommand.UndoFill.class,
      LabelsCommand.Batches.class,
      LabelsCommand.BatchCancel.class
    })
public final class LabelsCommand implements Runnable {
  /** How long the DYMO loop waits for a queued label to come out (tests shorten it). */
  public static long dymoWaitMillis = 120_000;

  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  // ================================================================== shared helpers

  /**
   * Code arguments (9.1): the forms of 5.1 ({@code HL-000612}, {@code hl612}, {@code 612}) and
   * ranges {@code HL-000600..HL-000629}. Only labels count; an ambiguous number is an error that
   * lists the matches.
   */
  static List<String> codes(CliContext ctx, List<String> args) {
    LabelPoolService pool = new LabelPoolService(ctx.db);
    int digits = ctx.db.jdbi().withHandle(ItemService::tagDigits);
    Set<String> out = new LinkedHashSet<>();
    for (String a : args) {
      String arg = a.strip();
      int dots = arg.indexOf("..");
      if (dots > 0) {
        String from = one(ctx, pool, arg.substring(0, dots), digits, false);
        String to = one(ctx, pool, arg.substring(dots + 2), digits, false);
        String pf = from.substring(0, from.indexOf('-'));
        if (!pf.equals(to.substring(0, to.indexOf('-')))) {
          throw new ValidationException(
              "range_invalid", "codes", "A range needs one prefix: " + arg);
        }
        long lo = AssetTags.number(from);
        long hi = AssetTags.number(to);
        if (hi < lo || hi - lo > 5000) {
          throw new ValidationException("range_invalid", "codes", "Not a usable range: " + arg);
        }
        int before = out.size();
        for (long n = lo; n <= hi; n++) {
          String c = AssetTags.format(pf, n, digits);
          if (pool.find(c).isPresent()) {
            out.add(c);
          }
        }
        if (out.size() == before) {
          throw new NotFoundException("No labels in " + arg + ".");
        }
      } else {
        out.add(one(ctx, pool, arg, digits, true));
      }
    }
    return List.copyOf(out);
  }

  private static String one(
      CliContext ctx, LabelPoolService pool, String typed, int digits, boolean mustExist) {
    String t = typed.strip();
    String exact =
        AssetTags.normalise(t.toUpperCase(Locale.ROOT), digits)
            .orElse(LabelPoolService.normaliseTyped(t, digits));
    if (exact != null) {
      if (mustExist && pool.find(exact).isEmpty()) {
        throw new NotFoundException("No label " + exact + " has been printed.");
      }
      return exact;
    }
    if (!t.matches("^\\d+$")) {
      throw new ValidationException("code_invalid", "code", "Not a label code: " + typed);
    }
    List<String> labels =
        pool.resolveTyped(t).stream().filter(c -> pool.find(c).isPresent()).toList();
    if (labels.isEmpty()) {
      throw new NotFoundException("No label with the number " + t + ".");
    }
    if (labels.size() > 1) {
      List<String> lines =
          pool.describe(labels).stream().map(LabelPoolService.Match::what).toList();
      throw new ValidationException(
          "code_ambiguous",
          "code",
          t + " matches several labels, give the full code:\n  " + String.join("\n  ", lines));
    }
    return labels.get(0);
  }

  static String one(CliContext ctx, String typed) {
    return codes(ctx, List.of(typed)).get(0);
  }

  static String date(Instant i) {
    return i == null ? "–" : LocalDate.ofInstant(i, ZoneOffset.UTC).toString();
  }

  static Map<String, Object> json(Label l) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("code", l.code());
    m.put("state", l.state().db());
    m.put("printed_at", l.printedAt() == null ? null : l.printedAt().toString());
    m.put("print_count", l.printCount());
    m.put("batch", l.batchId() == null ? null : l.batchId().toString());
    m.put("draft", l.draft() == null ? null : readMap(l.draft().json()));
    m.put("draft_location", l.draftLocationCode());
    m.put("item_id", l.filledItemId() == null ? null : l.filledItemId().toString());
    m.put("item_name", l.filledItemName());
    m.put("voided_reason", l.voidedReason());
    return m;
  }

  private static Map<?, ?> readMap(String json) {
    try {
      return Out.JSON.readValue(json, Map.class);
    } catch (IOException e) {
      return Map.of();
    }
  }

  static UUID categoryId(CliContext ctx, String name) {
    return name == null ? null : new CategoryService(ctx.db).byName(name).id();
  }

  static UUID locationId(CliContext ctx, String code) {
    return code == null ? null : new LocationService(ctx.db).byCode(code).id();
  }

  static BufferedReader in(Inv root) {
    return new BufferedReader(new InputStreamReader(root.stdin(), StandardCharsets.UTF_8));
  }

  // ================================================================== batch

  /** Reserve and print (3.3); {@code --dry-run} shows the code range only. */
  @Command(
      name = "batch",
      mixinStandardHelpOptions = true,
      description = "Reserve and print labels.")
  public static final class Batch implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(
        names = {"-n", "--count"},
        required = true,
        description = "How many labels (1–500).")
    int count;

    @Option(names = "--prefix")
    String prefix;

    @Option(
        names = "--printer",
        description = "Printer name, \"none\" (mark as printed) or \"pdf\" (with --out).")
    String printer;

    @Option(names = "--template")
    String template;

    @Option(names = "--copies", defaultValue = "1")
    int copies;

    @Option(names = "--category", description = "Draft category for every label.")
    String category;

    @Option(names = "--location", description = "Draft location code for every label.")
    String location;

    @Option(names = "--note", description = "Batch note, e.g. \"Order 1234\".")
    String note;

    @Option(names = "--out", description = "--printer pdf: where to save the PDF.")
    Path out;

    @Option(names = "--dry-run", description = "Show the codes it would take; change nothing.")
    boolean dryRun;

    @Override
    public Integer call() throws IOException {
      Inv root = parent.root;
      PrintWriter o = spec.commandLine().getOut();
      try (CliContext ctx = CliContext.open(root)) {
        Actor actor = ctx.actor();
        PrintService ps = new PrintService(ctx.db);
        boolean none = "none".equalsIgnoreCase(printer);
        Printer p = none ? null : pickPrinter(ctx, ps, printer);
        boolean dymo = p != null && "dymo_lm".equals(p.driver());
        if (!dryRun && dymo && count * Math.max(1, copies) > 1 && !root.terminal()) {
          throw new ValidationException(
              "dymo_needs_terminal",
              "printer",
              "DYMO batches need someone to cut each label: run it in a terminal.");
        }
        LabelTemplate t = template == null ? null : ps.template(template);
        LabelDraft draft = LabelDraft.empty();
        draft = draft.with(LabelDraft.CATEGORY, categoryId(ctx, category));
        draft = draft.with(LabelDraft.LOCATION, locationId(ctx, location));
        LabelPoolService pool = new LabelPoolService(ctx.db);
        LabelPoolService.BatchRequest req =
            new LabelPoolService.BatchRequest(
                count,
                prefix,
                copies,
                p == null ? null : p.id(),
                t == null ? null : t.id(),
                draft.isEmpty() ? null : draft,
                note,
                none);
        if (dryRun) {
          LabelPoolService.Reserved r = pool.preview(actor, req);
          if (root.json()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dry_run", true);
            m.put("codes", r.codes());
            m.put("skipped", r.skipped());
            o.println(Out.json(m));
          } else {
            o.println(
                "Would reserve "
                    + r.codes().size()
                    + " labels: "
                    + r.codes().get(0)
                    + " … "
                    + r.codes().get(r.codes().size() - 1)
                    + (r.skipped() == 0 ? "" : " (" + r.skipped() + " numbers skipped)")
                    + (p == null ? " · marked as printed" : " · on " + p.name()));
            o.println("Dry run: nothing changed.");
          }
          return Inv.OK;
        }
        if ("pdf".equalsIgnoreCase(printer) && out == null) {
          throw new ValidationException("out_required", "out", "--printer pdf needs --out FILE.");
        }
        LabelPoolService.Reserved r = pool.reserve(actor, req);
        List<String> codes = r.codes();
        if (!root.quiet() && !root.json()) {
          o.println(
              "Reserved "
                  + codes.size()
                  + " labels: "
                  + codes.get(0)
                  + " … "
                  + codes.get(codes.size() - 1)
                  + " (batch "
                  + r.batch().id()
                  + ")");
          o.flush();
        }
        int printedCount = none ? codes.size() : 0;
        if (p != null) {
          if (dymo && codes.size() * copies > 1) {
            printedCount = dymoLoop(root, ctx, ps, p, t, codes, copies, o);
          } else {
            PrintService.Outcome po =
                ps.print(
                    actor, p, t, codes.stream().map(PrintService::blankTarget).toList(), copies);
            if ("pdf".equals(po.mode())) {
              Path dest = out == null ? po.pdf() : out;
              if (out != null) {
                Files.copy(po.pdf(), out, StandardCopyOption.REPLACE_EXISTING);
              }
              pool.markPrinted(actor, codes); // the PDF is the print (3.3)
              if (!root.json() && !root.quiet()) {
                o.println("PDF saved: " + dest);
              }
              printedCount = codes.size();
            } else {
              if (!root.json()) {
                PrintCommand.report(root, o, p, po, codes.size());
              }
              printedCount = "sent".equals(po.mode()) ? codes.size() : 0;
            }
          }
        }
        if (root.json()) {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("batch", r.batch().id().toString());
          m.put("codes", codes);
          m.put("printed", printedCount);
          o.println(Out.json(m));
        }
        return Inv.OK;
      }
    }

    private static Printer pickPrinter(CliContext ctx, PrintService ps, String name) {
      if ("pdf".equalsIgnoreCase(name)) {
        return ps.printers().stream()
            .filter(x -> "pdf".equals(x.driver()))
            .findFirst()
            .orElseThrow(() -> new NotFoundException("No PDF printer set up."));
      }
      if (name == null || name.isBlank()) {
        String blank =
            ctx.db.jdbi().withHandle(h -> SettingsService.getString(h, "labels.blank_printer", ""));
        if (!blank.isBlank()) {
          return ps.printer(blank);
        }
      }
      return ps.printer(name);
    }

    /**
     * 3.6 in a terminal: one label, then "HL-000602 printed (3/10). Cut it, then press Enter
     * [r=reprint, s=skip, q=stop]:". Returns how many came out.
     */
    private static int dymoLoop(
        Inv root,
        CliContext ctx,
        PrintService ps,
        Printer p,
        LabelTemplate t,
        List<String> codes,
        int copies,
        PrintWriter o)
        throws IOException {
      BufferedReader in = in(root);
      Actor actor = ctx.actor();
      int done = 0;
      int skipped = 0;
      List<String> each = new ArrayList<>();
      for (String c : codes) {
        for (int k = 0; k < copies; k++) {
          each.add(c);
        }
      }
      for (int i = 0; i < each.size(); i++) {
        String c = each.get(i);
        boolean again = true;
        while (again) {
          again = false;
          String state = printOne(ps, actor, p, t, c);
          String head =
              c
                  + ("printed".equals(state) ? " printed" : " " + state)
                  + " ("
                  + (i + 1)
                  + "/"
                  + each.size()
                  + ").";
          if (i == each.size() - 1) {
            o.println(head);
            o.flush();
            if ("printed".equals(state)) {
              done++;
            }
            break;
          }
          o.print(head + " Cut it, then press Enter [r=reprint, s=skip, q=stop]: ");
          o.flush();
          String a = in.readLine();
          String ans = a == null ? "q" : a.strip().toLowerCase(Locale.ROOT);
          switch (ans) {
            case "r" -> again = true;
            case "s" -> skipped++;
            case "q" -> {
              if ("printed".equals(state)) {
                done++;
              }
              o.println(done + " labels printed; the rest stay not printed.");
              return done;
            }
            default -> {
              if ("printed".equals(state)) {
                done++;
              }
            }
          }
        }
      }
      o.println(done + " labels printed, " + skipped + " skipped.");
      return done;
    }

    /** Prints one label; waits for a queued job. Returns printed, queued or failed (msg). */
    private static String printOne(
        PrintService ps, Actor actor, Printer p, LabelTemplate t, String code) {
      PrintService.Outcome po = ps.print(actor, p, t, List.of(PrintService.blankTarget(code)), 1);
      if (po.jobId() == null) {
        return "printed";
      }
      long end = System.currentTimeMillis() + dymoWaitMillis;
      while (System.currentTimeMillis() < end) {
        LabelJob j = ps.job(po.jobId());
        if ("printed".equals(j.status())) {
          return "printed";
        }
        if ("failed".equals(j.status())) {
          return "failed";
        }
        try {
          Thread.sleep(500);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }
      return "still queued";
    }
  }

  // ================================================================== ls / show

  @Command(
      name = "ls",
      mixinStandardHelpOptions = true,
      description = "List labels (default: pending).")
  public static final class Ls implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(
        names = "--state",
        defaultValue = "pending",
        description = "pending, reserved, filled, voided, retired or all")
    String state;

    @Option(names = "--batch")
    UUID batch;

    @Option(names = "--at", description = "Draft location code.")
    String at;

    @Option(names = "--older", description = "Waiting longer than, e.g. 30d.")
    String older;

    @Option(names = "--no-draft", description = "Only labels without a draft.")
    boolean noDraft;

    @Option(
        names = "--filter",
        description =
            "Filter in the Pending Labels syntax (FILTERS.md 7.1), e.g. 'loc:RACKA has:draft"
                + " waiting>30'. --state applies unless the filter names a state.")
    String filter;

    @Option(names = "--sort", description = "Sort field, - for descending, e.g. -waiting_days.")
    String sort;

    @Option(names = "--json")
    boolean json;

    @Override
    public Integer call() {
      Set<State> states;
      if ("all".equalsIgnoreCase(state)) {
        states = null;
      } else {
        states = EnumSet.noneOf(State.class);
        for (String s : state.split(",")) {
          try {
            states.add(State.of(s.strip()));
          } catch (IllegalArgumentException e) {
            throw new ValidationException("state_invalid", "state", "Unknown state: " + s);
          }
        }
      }
      Integer days = null;
      if (older != null) {
        String d = older.strip().toLowerCase(Locale.ROOT);
        if (!d.matches("^\\d+d?$")) {
          throw new ValidationException("older_invalid", "older", "--older: days, e.g. 30d");
        }
        days = Integer.valueOf(d.replace("d", ""));
      }
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<Label> list =
            filter != null || sort != null
                ? filtered(ctx, states, days)
                : new LabelPoolService(ctx.db)
                    .list(
                        new LabelPoolService.Filter(
                            states,
                            batch,
                            locationId(ctx, at),
                            noDraft ? Boolean.FALSE : null,
                            days,
                            null,
                            5000));
        PrintWriter o = spec.commandLine().getOut();
        if (json || parent.root.json()) {
          o.println(Out.json(list.stream().map(LabelsCommand::json).toList()));
          return Inv.OK;
        }
        Instant now = Instant.now();
        List<List<String>> rows = new ArrayList<>();
        for (Label l : list) {
          Long w = l.waitingDays(now);
          rows.add(
              List.of(
                  l.code(),
                  l.state().label(),
                  w == null ? "–" : w + "d",
                  l.draftLocationCode() == null ? "" : l.draftLocationCode(),
                  l.state() == State.FILLED
                      ? "→ " + Out.nz(l.filledItemName())
                      : l.hasDraft() ? l.draft().summary(null) : ""));
        }
        Out.table(o, List.of("CODE", "STATE", "WAITING", "AT", "DRAFT"), rows);
        return Inv.OK;
      }
    }

    /** {@code --filter}/{@code --sort}: the Pending Labels filter, the other options ANDed. */
    private List<Label> filtered(CliContext ctx, Set<State> states, Integer days) {
      dev.homelabinv.core.filter.FilterSpec s =
          new dev.homelabinv.core.filter.ListFilterService(ctx.db)
              .parse("pendingLabels", filter == null ? "" : filter);
      if (!dev.homelabinv.core.filter.ListQuery.mentions(
          s.root(), dev.homelabinv.core.filter.PendingLabelFields.STATE_KEYS)) {
        List<String> st =
            (states == null ? EnumSet.allOf(State.class) : states).stream().map(State::db).toList();
        s = s.and(cond("state", dev.homelabinv.core.filter.Cmp.ANY_OF, st, null));
      }
      if (batch != null) {
        s =
            s.and(
                cond(
                    "batch",
                    dev.homelabinv.core.filter.Cmp.ANY_OF,
                    List.of(batch.toString()),
                    null));
      }
      UUID loc = locationId(ctx, at);
      if (loc != null) {
        s = s.and(cond("draft_location", dev.homelabinv.core.filter.Cmp.IS, loc.toString(), false));
      }
      if (days != null) {
        s =
            s.and(
                cond(
                    "waiting_days", dev.homelabinv.core.filter.Cmp.GT, String.valueOf(days), null));
      }
      if (noDraft) {
        s = s.and(cond("no_draft", dev.homelabinv.core.filter.Cmp.YES, null, null));
      }
      return new LabelPoolService(ctx.db).list(s, sort, 5000);
    }

    private static dev.homelabinv.core.filter.FilterNode.Cond cond(
        String field, dev.homelabinv.core.filter.Cmp cmp, Object value, Boolean inside) {
      return new dev.homelabinv.core.filter.FilterNode.Cond(
          field, cmp, value, inside == null ? Map.of() : Map.of("inside", inside), false);
    }
  }

  @Command(
      name = "show",
      mixinStandardHelpOptions = true,
      description = "State, draft, printing and history of a label.")
  public static final class Show implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String code;

    @Option(names = "--json")
    boolean json;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        String c = one(ctx, code);
        LabelPoolService pool = new LabelPoolService(ctx.db);
        Label l = pool.find(c).orElseThrow();
        List<LabelPoolService.Event> ev = pool.events(c);
        PrintWriter o = spec.commandLine().getOut();
        if (json || parent.root.json()) {
          Map<String, Object> m = json(l);
          m.put(
              "events",
              ev.stream()
                  .map(
                      e -> {
                        Map<String, Object> x = new LinkedHashMap<>();
                        x.put("at", e.at().toString());
                        x.put("from", e.fromState());
                        x.put("to", e.toState());
                        x.put("reason", e.reason());
                        x.put("by", e.actorName());
                        return x;
                      })
                  .toList());
          o.println(Out.json(m));
          return Inv.OK;
        }
        o.println(
            c
                + "  "
                + l.state().label()
                + (l.state() == State.FILLED ? " → " + Out.nz(l.filledItemName()) : ""));
        if (l.voidedReason() != null) {
          o.println(
              "Thrown away: "
                  + l.voidedReason()
                  + (l.voidedNote() == null ? "" : " (" + l.voidedNote() + ")")
                  + " on "
                  + date(l.voidedAt()));
        }
        o.println("Printed:  " + date(l.printedAt()) + " (" + l.printCount() + "×)");
        if (l.batchId() != null) {
          o.println(
              "Batch:    " + l.batchId() + (l.batchNote() == null ? "" : " · " + l.batchNote()));
        }
        if (l.hasDraft()) {
          o.println(
              "Draft:    "
                  + l.draft().summary(null)
                  + (l.draftLocationCode() == null ? "" : " · at " + l.draftLocationCode()));
        }
        o.println("History:");
        for (LabelPoolService.Event e : ev) {
          o.println(
              "  "
                  + Out.TIME.format(e.at())
                  + "  "
                  + Out.nz(e.fromState())
                  + " → "
                  + e.toState()
                  + "  "
                  + Out.nz(e.reason())
                  + (e.actorName() == null ? "" : "  " + e.actorName()));
        }
        return Inv.OK;
      }
    }
  }

  // ================================================================== fill

  @Command(
      name = "fill",
      mixinStandardHelpOptions = true,
      description = "Fill a label: it becomes an item.")
  public static final class Fill implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String code;

    @Option(names = "--name")
    String name;

    @Option(names = {"--cat", "--category"})
    String category;

    @Option(names = {"--loc", "--location"})
    String location;

    @Option(names = "--serial")
    String serial;

    @Option(names = "--model")
    String model;

    @Option(names = "--mfr")
    String manufacturer;

    @Option(names = "--status")
    String status;

    @Option(names = "--condition")
    String condition;

    @Option(names = "--rack-u")
    Integer rackU;

    @Option(names = "--height")
    Integer height;

    @Option(names = "--face")
    String face;

    @Option(names = "--tag", split = ",")
    List<String> tags = new ArrayList<>();

    @Option(names = "--item-type", split = ",")
    List<String> itemTypes = new ArrayList<>();

    @Option(names = "--set")
    Map<String, String> set = new LinkedHashMap<>();

    @Option(names = "--custom")
    Map<String, String> custom = new LinkedHashMap<>();

    @Option(
        names = "--into",
        description = "Fill into this existing item (5.6): it takes the label's code.")
    String into;

    @Option(names = "--anyway", description = "Fill a label that isn't recorded as printed.")
    boolean anyway;

    @Override
    public Integer call() throws IOException {
      Inv root = parent.root;
      PrintWriter o = spec.commandLine().getOut();
      try (CliContext ctx = CliContext.open(root)) {
        String c = one(ctx, code);
        LabelPoolService pool = new LabelPoolService(ctx.db);
        Label l = pool.find(c).orElseThrow();
        if (into != null) {
          Item target = new ItemService(ctx.db).resolve(into);
          ReassignRequest req =
              new ReassignRequest(
                  c,
                  target.id(),
                  null,
                  ReassignRequest.OldOwner.NEW_CODE,
                  ReassignRequest.OldCodeFate.RETIRE,
                  "filled into an existing item",
                  true,
                  null,
                  null,
                  null,
                  true);
          TagService.ReassignResult r = new TagService(ctx.db).reassign(ctx.actor(), req);
          if (root.json()) {
            o.println(Out.json(Out.item(r.to())));
          } else {
            o.println(c + " is now on " + r.to().name() + " (was " + target.assetTag() + ")");
          }
          return Inv.OK;
        }
        Map<String, Object> f = new LinkedHashMap<>();
        Map<String, Object> cu = new LinkedHashMap<>();
        if (l.draft() != null) {
          f.putAll(l.draft().itemFields());
          cu.putAll(l.draft().custom());
          UUID type = l.draft().id(LabelDraft.TYPE);
          if (type != null) {
            ctx.db
                .jdbi()
                .withHandle(
                    h ->
                        h.createQuery("SELECT name FROM category_types WHERE id = :i")
                            .bind("i", type)
                            .mapTo(String.class)
                            .findOne())
                .ifPresent(n -> f.put("types", List.of(n)));
          }
        }
        f.putAll(set);
        put(f, "name", name);
        put(f, "category_id", category);
        put(f, "location_id", location);
        put(f, "serial_number", serial);
        put(f, "model", model);
        put(f, "manufacturer", manufacturer);
        put(f, "status", status);
        put(f, "item_condition", condition);
        put(f, "rack_u_start", rackU);
        put(f, "rack_u_height", height);
        put(f, "rack_face", face);
        if (!itemTypes.isEmpty()) {
          f.put("types", itemTypes);
        }
        cu.putAll(custom);
        boolean tty = root.terminal();
        boolean fillAnyway = anyway;
        if (l.state() == State.RESERVED && !fillAnyway && tty) {
          o.print(c + " isn't recorded as printed. Fill it anyway? [y/N] ");
          o.flush();
          String a = in(root).readLine();
          fillAnyway = a != null && a.strip().toLowerCase(Locale.ROOT).startsWith("y");
          if (!fillAnyway) {
            o.println("Nothing changed.");
            return Inv.OK;
          }
        }
        BufferedReader in = tty ? in(root) : null;
        for (int tries = 0; ; tries++) {
          try {
            LabelPoolService.Filled r = pool.fill(ctx.actor(), c, f, cu, tags, fillAnyway);
            if (root.json()) {
              o.println(Out.json(Out.item(r.item())));
            } else {
              o.println(
                  c + " is now " + r.item().name() + "  (undo: inv labels undo-fill " + c + ")");
            }
            return Inv.OK;
          } catch (ValidationException v) {
            // in a terminal: ask for what is missing, one by one, the draft as default (9.1)
            if (in == null || v.field() == null || tries > 20 || v.code().startsWith("label_")) {
              throw v;
            }
            String key = v.field();
            o.print(v.getMessage() + " " + key + ": ");
            o.flush();
            String a = in.readLine();
            if (a == null || a.isBlank()) {
              throw v;
            }
            if ("custom".equals(key)) {
              int eq = a.indexOf('=');
              if (eq < 1) {
                throw v;
              }
              cu.put(a.substring(0, eq).strip(), a.substring(eq + 1).strip());
            } else {
              f.put(key, a.strip());
            }
          }
        }
      }
    }
  }

  static void put(Map<String, Object> m, String k, Object v) {
    if (v != null) {
      m.put(k, v);
    }
  }

  // ================================================================== draft

  @Command(
      name = "draft",
      mixinStandardHelpOptions = true,
      description = "Edit or clear a label's draft.")
  public static final class Draft implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String code;

    @Option(names = "--name")
    String name;

    @Option(names = {"--cat", "--category"})
    String category;

    @Option(names = {"--loc", "--location"})
    String location;

    @Option(names = "--u")
    Integer u;

    @Option(names = "--face")
    String face;

    @Option(names = "--serial")
    String serial;

    @Option(names = "--model")
    String model;

    @Option(names = "--mfr")
    String manufacturer;

    @Option(names = "--note")
    String note;

    @Option(names = "--clear", description = "Empty the draft.")
    boolean clear;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        String c = one(ctx, code);
        LabelPoolService pool = new LabelPoolService(ctx.db);
        Label l = pool.find(c).orElseThrow();
        Label after;
        if (clear) {
          after = pool.saveDraft(ctx.actor(), c, null, null);
        } else {
          LabelDraft d =
              (l.draft() == null ? LabelDraft.empty() : l.draft())
                  .merge(
                      LabelDraft.empty()
                          .with(LabelDraft.NAME, name)
                          .with(LabelDraft.CATEGORY, categoryId(ctx, category))
                          .with(LabelDraft.LOCATION, locationId(ctx, location))
                          .with(LabelDraft.RACK_U, u)
                          .with(
                              LabelDraft.RACK_FACE,
                              u == null ? face : face == null ? "front" : face)
                          .with(LabelDraft.SERIAL, serial)
                          .with(LabelDraft.MODEL, model)
                          .with(LabelDraft.MANUFACTURER, manufacturer)
                          .with(LabelDraft.NOTE, note));
          after = pool.saveDraft(ctx.actor(), c, d, null);
        }
        PrintWriter o = spec.commandLine().getOut();
        if (parent.root.json()) {
          o.println(Out.json(json(after)));
        } else {
          o.println(
              c
                  + (after.hasDraft()
                      ? " draft: "
                          + after.draft().summary(null)
                          + (after.draftLocationCode() == null
                              ? ""
                              : " · at " + after.draftLocationCode())
                      : " has no draft"));
        }
        return Inv.OK;
      }
    }
  }

  // ================================================================== void / unvoid / printed

  @Command(name = "void", mixinStandardHelpOptions = true, description = "Throw labels away (7.7).")
  public static final class VoidCmd implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(arity = "1..*")
    List<String> codes;

    @Option(names = "--reason", required = true, description = "misprinted, damaged, lost or other")
    String reason;

    @Option(names = "--note")
    String note;

    @Override
    public Integer call() {
      LabelPoolService.VoidReason r;
      try {
        r = LabelPoolService.VoidReason.valueOf(reason.strip().toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException e) {
        throw new ValidationException(
            "reason_invalid", "reason", "--reason: misprinted, damaged, lost or other");
      }
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<String> c = codes(ctx, codes);
        int n = new LabelPoolService(ctx.db).voidLabels(ctx.actor(), c, r, note);
        say(parent.root, spec, n + " label(s) voided: " + String.join(", ", c));
        return Inv.OK;
      }
    }
  }

  @Command(
      name = "unvoid",
      mixinStandardHelpOptions = true,
      description = "Bring back thrown-away labels (admin).")
  public static final class Unvoid implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(arity = "1..*")
    List<String> codes;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<String> c = codes(ctx, codes);
        int n = new LabelPoolService(ctx.db).bringBack(ctx.actor(), c);
        say(parent.root, spec, n + " label(s) brought back: " + String.join(", ", c));
        return Inv.OK;
      }
    }
  }

  @Command(
      name = "printed",
      mixinStandardHelpOptions = true,
      description = "Mark labels as printed (or --not).")
  public static final class Printed implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(arity = "1..*", description = "Codes or ranges HL-000600..HL-000629")
    List<String> codes;

    @Option(names = "--not", description = "Mark as not printed (the printer jammed).")
    boolean not;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<String> c = codes(ctx, codes);
        LabelPoolService pool = new LabelPoolService(ctx.db);
        int n = not ? pool.markNotPrinted(ctx.actor(), c) : pool.markPrinted(ctx.actor(), c);
        say(parent.root, spec, n + " label(s) marked " + (not ? "not printed" : "printed"));
        return Inv.OK;
      }
    }
  }

  @Command(name = "reprint", mixinStandardHelpOptions = true, description = "Print labels again.")
  public static final class Reprint implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(arity = "1..*")
    List<String> codes;

    @Option(names = "--printer")
    String printer;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<String> c = codes(ctx, codes);
        LabelPoolService pool = new LabelPoolService(ctx.db);
        for (String x : c) {
          Label l = pool.find(x).orElseThrow();
          if (l.state() != State.PENDING && l.state() != State.RESERVED) {
            throw new ValidationException(
                "label_state",
                "asset_tag",
                x
                    + " is "
                    + l.state().label().toLowerCase(Locale.ROOT)
                    + ", so it can't be printed as a blank label.");
          }
        }
        PrintService ps = new PrintService(ctx.db);
        Printer p = Batch.pickPrinter(ctx, ps, printer);
        PrintService.Outcome po =
            ps.print(ctx.actor(), p, null, c.stream().map(PrintService::blankTarget).toList(), 1);
        if ("pdf".equals(po.mode())) {
          pool.markPrinted(ctx.actor(), c);
        }
        PrintCommand.report(parent.root, spec.commandLine().getOut(), p, po, c.size());
        return Inv.OK;
      }
    }
  }

  @Command(name = "undo-fill", mixinStandardHelpOptions = true, description = "Undo a fill (7.5).")
  public static final class UndoFill implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String code;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        String c = one(ctx, code);
        Label l = new LabelPoolService(ctx.db).undoFill(ctx.actor(), c);
        say(
            parent.root,
            spec,
            c
                + " is waiting to be filled again"
                + (l.hasDraft() ? " (draft: " + l.draft().summary(null) + ")" : ""));
        return Inv.OK;
      }
    }
  }

  // ================================================================== batches

  @Command(name = "batches", mixinStandardHelpOptions = true, description = "List batches.")
  public static final class Batches implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--json")
    boolean json;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<LabelPoolService.Batch> list = new LabelPoolService(ctx.db).batches();
        PrintWriter o = spec.commandLine().getOut();
        if (json || parent.root.json()) {
          o.println(
              Out.json(
                  list.stream()
                      .map(
                          b -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("id", b.id().toString());
                            m.put("first", b.firstTag());
                            m.put("last", b.lastTag());
                            m.put("labels", b.labelCount());
                            m.put("note", b.note());
                            m.put("by", b.createdByName());
                            m.put(
                                "created_at",
                                b.createdAt() == null ? null : b.createdAt().toString());
                            m.put("cancelled", b.cancelledAt() != null);
                            m.put("reserved", b.reserved());
                            m.put("pending", b.pending());
                            m.put("filled", b.filled());
                            m.put("voided", b.voided());
                            return m;
                          })
                      .toList()));
          return Inv.OK;
        }
        List<List<String>> rows = new ArrayList<>();
        for (LabelPoolService.Batch b : list) {
          rows.add(
              List.of(
                  b.id().toString(),
                  b.firstTag() + " … " + b.lastTag(),
                  String.valueOf(b.reserved()),
                  String.valueOf(b.pending()),
                  String.valueOf(b.filled()),
                  String.valueOf(b.voided()),
                  Out.nz(b.note()) + (b.cancelledAt() == null ? "" : " (cancelled)")));
        }
        Out.table(
            o, List.of("ID", "CODES", "NOT PRINTED", "WAITING", "FILLED", "VOIDED", "NOTE"), rows);
        return Inv.OK;
      }
    }
  }

  @Command(
      name = "batch-cancel",
      mixinStandardHelpOptions = true,
      description = "Cancel a batch: voids its labels without a draft.")
  public static final class BatchCancel implements Callable<Integer> {
    @ParentCommand LabelsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String id;

    @Override
    public Integer call() {
      UUID b;
      try {
        b = UUID.fromString(id.strip());
      } catch (IllegalArgumentException e) {
        throw new ValidationException("batch_invalid", "batch", "Not a batch id: " + id);
      }
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<String> kept = new LabelPoolService(ctx.db).cancelBatch(ctx.actor(), b);
        say(
            parent.root,
            spec,
            "Batch cancelled"
                + (kept.isEmpty() ? "" : "; kept (they have drafts): " + String.join(", ", kept)));
        return Inv.OK;
      }
    }
  }

  static void say(Inv root, CommandLine.Model.CommandSpec spec, String text) {
    if (root.json()) {
      spec.commandLine().getOut().println(Out.json(Map.of("message", text)));
    } else if (!root.quiet()) {
      spec.commandLine().getOut().println(text);
    }
  }
}
