package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.scan.FillScan;
import dev.homelabinv.core.scan.ReassignScan;
import dev.homelabinv.core.scan.ScanProcessor;
import dev.homelabinv.core.scan.ScanProcessor.Mode;
import dev.homelabinv.core.scan.TagPlaceScan;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv scan --mode move --to HOME-LAB-RACKA}: reads codes from stdin, one per line (a USB
 * scanner in a terminal works), and acts on each in that mode (SPEC 7.2, 11.2).
 */
@Command(
    name = "scan",
    mixinStandardHelpOptions = true,
    description = "Act on scanned codes read from stdin.")
public final class ScanCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Option(
      names = "--mode",
      defaultValue = "view",
      description =
          "view, move, status, checkout, parent, stock, print, link, reassign, fill, tag-place")
  String mode;

  @Option(names = "--cat", description = "fill, tag-place: the category for every label.")
  String category;

  @Option(names = "--to", description = "move: destination location code (or scan it first).")
  String to;

  @Option(names = "--status", description = "status: the target status.")
  String status;

  @Option(names = "--parent", description = "parent: the parent item (or scan it first).")
  String parent;

  @Option(names = "--borrower", description = "checkout: lend to this person.")
  String borrower;

  @Option(names = "--delta", description = "stock: change per scan, e.g. -1 or +10.")
  String delta;

  @Option(
      names = "--old-code",
      paramLabel = "retire|pool",
      description = "reassign: the device's old code: retire (default) or pool.")
  String oldCode;

  @Option(names = "--print", description = "reassign: print the labels needed at the end.")
  boolean print;

  @Option(names = "--printer", description = "reassign: printer for --print.")
  String printer;

  @Option(names = "--reason", description = "reassign: stored in each code's history.")
  String reason;

  @Override
  public Integer call() throws Exception {
    if ("reassign".equalsIgnoreCase(mode.trim())) {
      return reassign();
    }
    Mode m;
    try {
      m = Mode.parse(mode);
    } catch (IllegalArgumentException e) {
      throw new ValidationException("mode_invalid", "mode", "Unknown mode: " + mode);
    }
    if (m == Mode.AUDIT) {
      throw new ValidationException("mode_invalid", "mode", "Use inv audit scan for audits.");
    }
    if (m == Mode.FILL) {
      return fill();
    }
    if (m == Mode.TAG_PLACE) {
      return tagPlace();
    }
    PrintWriter out = spec.commandLine().getOut();
    PrintWriter err = spec.commandLine().getErr();
    int failures = 0;
    try (CliContext ctx = CliContext.open(root)) {
      ScanProcessor p = new ScanProcessor(ctx.db, ctx.actor());
      p.mode(m);
      if (to != null) {
        p.moveTarget(new LocationService(ctx.db).byCode(to));
      }
      if (parent != null) {
        p.parentTarget(new ItemService(ctx.db).resolve(parent));
      }
      if (status != null) {
        p.statusTarget(Status.parse(status));
      }
      if (borrower != null) {
        p.borrower(borrower);
      }
      if (delta != null) {
        try {
          p.stockDelta(new BigDecimal(delta.startsWith("+") ? delta.substring(1) : delta));
        } catch (NumberFormatException e) {
          throw new ValidationException(
              "delta_invalid", "delta", "--delta: a number like -1 or +10");
        }
      }
      if (!root.quiet() && !root.json()) {
        err.println(p.banner() + ". Scan codes, one per line; Ctrl+D ends.");
        err.flush();
      }
      BufferedReader in =
          new BufferedReader(new InputStreamReader(root.stdin(), StandardCharsets.UTF_8));
      String line;
      while ((line = in.readLine()) != null) {
        if (line.isBlank()) {
          continue;
        }
        ScanProcessor.Outcome o = p.handle(line);
        String msg = o.message();
        if (o.next() != ScanProcessor.Next.NONE && o.next() != ScanProcessor.Next.OPEN) {
          msg += cliHint(o.next());
        }
        boolean bad =
            !o.ok() || (o.next() != ScanProcessor.Next.NONE && o.next() != ScanProcessor.Next.OPEN);
        if (bad && !o.ignored()) {
          failures++;
        }
        if (root.json()) {
          Map<String, Object> j = new LinkedHashMap<>();
          j.put("code", line.strip());
          j.put("ok", o.ok() && !bad);
          j.put("ignored", o.ignored());
          j.put("message", msg);
          if (o.item() != null) {
            j.put("asset_tag", o.item().assetTag());
          }
          out.println(Out.json(j));
        } else {
          out.println((o.ignored() ? "  " : bad ? "✗ " : "✓ ") + msg);
        }
        out.flush();
      }
    }
    return failures == 0 ? Inv.OK : Inv.VALIDATION;
  }

  /**
   * {@code inv scan --mode reassign} (LABEL-REASSIGN.md 8): pairs of lines, the label to move then
   * the device's current label. Stops at the first error or anything that needs a decision.
   */
  private int reassign() throws java.io.IOException {
    PrintWriter out = spec.commandLine().getOut();
    PrintWriter err = spec.commandLine().getErr();
    ReassignOptions o = new ReassignOptions();
    o.oldCode = oldCode;
    var fate = o.oldCode();
    try (CliContext ctx = CliContext.open(root)) {
      var actor = ctx.actor();
      ReassignScan rs = new ReassignScan(ctx.db, actor);
      rs.fate(fate);
      rs.reason(reason);
      if (!root.quiet() && !root.json()) {
        err.println(
            "Reassign. Scan the label to move, then the device's current label; Ctrl+D ends.");
        err.flush();
      }
      BufferedReader in =
          new BufferedReader(new InputStreamReader(root.stdin(), StandardCharsets.UTF_8));
      String line;
      int exit = Inv.OK;
      while ((line = in.readLine()) != null) {
        if (line.isBlank()) {
          continue;
        }
        ReassignScan.Outcome r = rs.scan(line);
        String msg =
            switch (r.kind()) {
              case DECIDE ->
                  r.message()
                      + " (use inv tag reassign "
                      + r.code()
                      + (r.to() == null ? "" : " --to " + r.to().assetTag())
                      + ")";
              default -> r.message();
            };
        boolean bad = r.kind() == ReassignScan.Kind.ERROR || r.kind() == ReassignScan.Kind.DECIDE;
        if (root.json()) {
          Map<String, Object> j = new LinkedHashMap<>();
          j.put("code", line.strip());
          j.put("result", r.kind().name().toLowerCase(java.util.Locale.ROOT));
          j.put("ok", !bad);
          j.put("message", msg);
          if (r.pair() != null) {
            j.put("reassignment_id", r.pair().reassignmentId().toString());
          }
          out.println(Out.json(j));
        } else {
          out.println((bad ? "✗ " : r.kind() == ReassignScan.Kind.FIRST ? "  " : "✓ ") + msg);
          if (r.pair() != null) {
            out.println("  undo: inv tag undo " + r.pair().reassignmentId());
          }
        }
        out.flush();
        if (bad) {
          exit = r.needsAck() ? Inv.NEEDS_ACCEPT : Inv.VALIDATION;
          break;
        }
      }
      if (exit == Inv.OK && rs.step() == ReassignScan.Step.DEVICE) {
        err.println("error: " + rs.first() + " has no second scan; nothing changed for it.");
        exit = Inv.VALIDATION;
      }
      if (!root.json() && !root.quiet()) {
        err.println(rs.moved() + " label(s) moved.");
      }
      List<java.util.UUID> ids = rs.toPrint();
      if (print && !ids.isEmpty()) {
        ItemService items = new ItemService(ctx.db);
        List<dev.homelabinv.core.domain.Item> list = new java.util.ArrayList<>();
        for (java.util.UUID id : ids) {
          list.add(items.get(id));
        }
        var ps = new dev.homelabinv.core.print.PrintService(ctx.db);
        var p = ps.printer(printer);
        var po = ps.print(actor, p, null, ps.itemTargets(list), 1);
        if (!root.json()) {
          PrintCommand.report(root, err, p, po, list.size());
        }
      }
      return exit;
    }
  }

  /**
   * {@code inv scan --mode fill} (PENDING-LABELS 6.1): a label line opens it with the draft and the
   * sticky fields (--cat, --to, --status); a line that isn't a code is its serial (quick serial);
   * the next label, or the end, fills it. In a terminal missing required fields are asked for.
   */
  private int fill() throws java.io.IOException {
    PrintWriter out = spec.commandLine().getOut();
    PrintWriter err = spec.commandLine().getErr();
    int failures = 0;
    try (CliContext ctx = CliContext.open(root)) {
      FillScan s = new FillScan(ctx.db, ctx.actor());
      if (category != null) {
        s.sticky(FillScan.CATEGORY, new CategoryService(ctx.db).byName(category).id());
      }
      if (to != null) {
        s.sticky(FillScan.LOCATION, new LocationService(ctx.db).byCode(to).id());
      }
      if (status != null) {
        s.sticky(FillScan.STATUS, Status.parse(status).db());
      }
      if (!root.quiet() && !root.json()) {
        err.println(
            "Fill. Scan a label, then its serial if you like; the next label fills it. Ctrl+D ends.");
        err.flush();
      }
      BufferedReader in =
          new BufferedReader(new InputStreamReader(root.stdin(), StandardCharsets.UTF_8));
      FillScan.Prefill open = null;
      Map<String, Object> fields = null;
      String line;
      while (true) {
        line = in.readLine();
        if (line != null && line.isBlank()) {
          continue;
        }
        FillScan.Outcome o = line == null ? null : s.scan(line);
        if (open != null && (o == null || o.kind() == FillScan.Kind.FORM)) {
          if (!fillOne(s, open, fields, in, out)) {
            failures++;
          }
          open = null;
        }
        if (o == null) {
          break;
        }
        switch (o.kind()) {
          case FORM -> {
            open = o.prefill();
            fields = new LinkedHashMap<>(open.fields());
            report(out, line, true, o.message());
          }
          case UNKNOWN -> {
            if (open != null) {
              fields.put("serial_number", line.strip());
              report(out, line, true, "serial of " + open.code() + ": " + line.strip());
            } else {
              failures++;
              report(out, line, false, o.message());
            }
          }
          case ITEM, LOCATION -> report(out, line, true, o.message());
          case ERROR -> {
            failures++;
            report(out, line, false, o.message());
          }
        }
      }
      if (!root.json() && !root.quiet()) {
        err.println(s.summary() + ".");
      }
    }
    return failures == 0 ? Inv.OK : Inv.VALIDATION;
  }

  /** Fills the open label; in a terminal asks for what's missing, otherwise saves a draft. */
  private boolean fillOne(
      FillScan s,
      FillScan.Prefill p,
      Map<String, Object> fields,
      BufferedReader in,
      PrintWriter out)
      throws java.io.IOException {
    Map<String, Object> custom = new LinkedHashMap<>(p.custom());
    for (int tries = 0; ; tries++) {
      try {
        var r = s.fill(p.code(), fields, custom, List.of(), p.note());
        report(out, p.code(), true, p.code() + " → " + r.item().name());
        return true;
      } catch (ValidationException v) {
        if (!root.terminal() || v.field() == null || tries > 20 || "custom".equals(v.field())) {
          s.saveDraft(p.code(), fields, custom, p.note());
          report(out, p.code(), false, v.getMessage() + " (saved as a draft)");
          return false;
        }
        out.print(p.code() + ": " + v.getMessage() + " " + v.field() + ": ");
        out.flush();
        String a = in.readLine();
        if (a == null || a.isBlank()) {
          s.saveDraft(p.code(), fields, custom, p.note());
          report(out, p.code(), false, v.getMessage() + " (saved as a draft)");
          return false;
        }
        fields.put(v.field(), a.strip());
      } catch (dev.homelabinv.core.error.HomelabInvException e) {
        report(out, p.code(), false, e.getMessage());
        return false;
      }
    }
  }

  /**
   * {@code inv scan --mode tag-place} (PENDING-LABELS 6.2): a location line is the current place
   * (or --to), label lines get it as their draft location. Never creates items.
   */
  private int tagPlace() throws java.io.IOException {
    PrintWriter out = spec.commandLine().getOut();
    PrintWriter err = spec.commandLine().getErr();
    int failures = 0;
    try (CliContext ctx = CliContext.open(root)) {
      TagPlaceScan s = new TagPlaceScan(ctx.db, ctx.actor());
      if (to != null) {
        s.place(new LocationService(ctx.db).byCode(to));
      }
      if (category != null) {
        s.category(new CategoryService(ctx.db).byName(category).id());
      }
      if (!root.quiet() && !root.json()) {
        err.println("Tag & Place. Scan a location, then the labels on things there; Ctrl+D ends.");
        err.flush();
      }
      BufferedReader in =
          new BufferedReader(new InputStreamReader(root.stdin(), StandardCharsets.UTF_8));
      String line;
      while ((line = in.readLine()) != null) {
        if (line.isBlank()) {
          continue;
        }
        TagPlaceScan.Outcome o = s.scan(line);
        boolean ok = o.kind() == TagPlaceScan.Kind.PLACE || o.kind() == TagPlaceScan.Kind.TAGGED;
        String msg =
            o.kind() == TagPlaceScan.Kind.ITEM
                ? o.code() + " is an item (move it with inv scan --mode move)"
                : o.message();
        if (!ok) {
          failures++;
        }
        report(out, line, ok, msg);
      }
      if (!root.json() && !root.quiet()) {
        err.println(s.summary() + ".");
        if (!s.tagged().isEmpty()) {
          err.println("Fill them: inv scan --mode fill, or inv labels fill <code>");
        }
      }
    }
    return failures == 0 ? Inv.OK : Inv.VALIDATION;
  }

  private void report(PrintWriter out, String code, boolean ok, String msg) {
    if (root.json()) {
      Map<String, Object> j = new LinkedHashMap<>();
      j.put("code", code.strip());
      j.put("ok", ok);
      j.put("message", msg);
      out.println(Out.json(j));
    } else {
      out.println((ok ? "✓ " : "✗ ") + msg);
    }
    out.flush();
  }

  static String cliHint(ScanProcessor.Next n) {

    return switch (n) {
      case FILL, NOT_AN_ITEM -> " (fill it: inv labels fill <code>)";
      case VOIDED -> " (an admin can bring it back: inv labels unvoid <code>)";
      case LABEL_INFO -> " (ask an editor to fill it)";
      case UNKNOWN -> " (not in the inventory)";
      case PICK -> " (several items: use the asset tag)";
      case LOAN_DIALOG -> " (give --borrower)";
      case STATUS_DIALOG -> " (use inv status with --field)";
      case STOCK_DIALOG -> " (give --delta)";
      case RETIRED -> " (see inv tag history <code>)";
      default -> "";
    };
  }
}
