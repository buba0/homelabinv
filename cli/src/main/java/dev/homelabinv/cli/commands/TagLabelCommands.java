package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.TagHistoryDao;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.ReassignPlan;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.core.service.TagService;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Function;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv tag state / history / reassign / swap / claim / adopt / reuse / undo}: reassigning
 * printed labels from the terminal (LABEL-REASSIGN.md 8). Every command uses {@link TagService}.
 */
final class TagLabelCommands {
  private TagLabelCommands() {}

  // ==================================================================== shared flow

  /**
   * Plan, show, ask, run, report. {@code build} makes the request (it may resolve items, so it gets
   * the open context). Exit codes: 0 done (or a dry run), 2 refused, 3 not found, 5 conflict, 9 a
   * warning needs --accept-warnings.
   */
  static int run(
      TagCommand parent,
      CommandLine.Model.CommandSpec spec,
      ReassignOptions o,
      Function<CliContext, ReassignRequest> build) {
    Inv root = parent.root;
    boolean json = o.json || root.json();
    PrintWriter out = spec.commandLine().getOut();
    PrintWriter err = spec.commandLine().getErr();
    try (CliContext ctx = CliContext.open(root)) {
      TagService tags = new TagService(ctx.db);
      var actor = ctx.actor();
      ReassignRequest req = o.apply(build.apply(ctx));
      ReassignPlan plan = tags.plan(actor, req);
      if (!plan.ok()) {
        int code = refusalExit(plan);
        if (json) {
          out.println(Out.json(planJson(plan, true)));
        } else {
          printPlan(out, plan);
        }
        err.println("error: " + plan.refusal().message());
        if (plan.refusal().adminOption() != null
            && plan.refusal().adminOption() != ReassignRequest.Override.NONE) {
          err.println("  (an admin can: " + adminHint(plan) + ")");
        }
        return code;
      }
      if (json && !o.yes) {
        out.println(Out.json(planJson(plan, true)));
        return Inv.OK;
      }
      boolean accept = o.acceptWarnings;
      if (!o.yes) {
        printPlan(out, plan);
        if (!ask(root, out, "Reassign?")) {
          out.println("Nothing changed.");
          return Inv.OK;
        }
        accept = true; // "y" after the warnings were shown = I understand
      } else if (plan.needsAck() && !accept) {
        if (json) {
          out.println(Out.json(planJson(plan, true)));
        } else {
          printPlan(out, plan);
        }
        err.println("error: this needs --accept-warnings: " + firstAck(plan));
        return Inv.NEEDS_ACCEPT;
      }
      req = req.withAcceptWarnings(accept);
      // the versions the user saw: someone else's change meanwhile is a conflict (exit 5)
      req =
          req.withVersions(
              plan.from() == null ? null : plan.from().version(),
              plan.to() == null ? null : plan.to().version());
      TagService.ReassignResult r = tags.reassign(actor, req);
      List<Item> toPrint = new ArrayList<>();
      if (o.print) {
        toPrint = printTargets(ctx, r);
      }
      if (json) {
        Map<String, Object> m = planJson(r.plan(), false);
        m.put("reassignment_id", r.reassignmentId().toString());
        m.put("from_item", r.from() == null ? null : shortItem(r.from()));
        m.put("to_item", r.to() == null ? null : shortItem(r.to()));
        out.println(Out.json(m));
      } else {
        for (String t : r.plan().todo()) {
          out.println("  [ ] " + t);
        }
        out.println(
            "Done. Reassignment "
                + r.reassignmentId()
                + "  (undo: inv tag undo "
                + r.reassignmentId()
                + ")");
      }
      if (o.print && !toPrint.isEmpty()) {
        var ps = new dev.homelabinv.core.print.PrintService(ctx.db);
        var p = ps.printer(o.printer);
        var po = ps.print(actor, p, null, ps.itemTargets(toPrint), 1);
        if (!json) {
          PrintCommand.report(root, err, p, po, toPrint.size());
        }
      } else if (o.print && !json && !root.quiet()) {
        err.println("No labels need printing.");
      }
      return Inv.OK;
    }
  }

  /** The items whose labels the result says to print (4.4 step 5), as they are now. */
  static List<Item> printTargets(CliContext ctx, TagService.ReassignResult r) {
    Set<UUID> ids = new LinkedHashSet<>();
    for (ReassignPlan.Print p : r.plan().prints()) {
      UUID id = p.itemId() != null ? p.itemId() : r.to() == null ? null : r.to().id();
      if (id != null) {
        ids.add(id);
      }
    }
    ItemService items = new ItemService(ctx.db);
    List<Item> out = new ArrayList<>();
    for (UUID id : ids) {
      out.add(items.get(id));
    }
    return out;
  }

  static int refusalExit(ReassignPlan plan) {
    if (plan.state() instanceof TagService.NotAnItemCode n && "unknown".equals(n.kind())) {
      return Inv.NOT_FOUND;
    }
    return Inv.VALIDATION;
  }

  static String adminHint(ReassignPlan plan) {
    return switch (plan.refusal().adminOption()) {
      case REUSE -> "inv tag reuse " + plan.code() + " --item <ref>";
      case ADOPT -> "inv tag adopt " + plan.code() + " --item <ref>";
      case BRING_BACK -> "inv tag claim " + plan.code() + " --item <ref> --bring-back";
      case NONE -> "";
    };
  }

  static String firstAck(ReassignPlan plan) {
    return plan.warnings().stream()
        .filter(ReassignPlan.Warning::needsAck)
        .map(ReassignPlan.Warning::text)
        .findFirst()
        .orElse("");
  }

  /** The summary (4.3) and "! warning" lines, as in LABEL-REASSIGN.md 8. */
  static void printPlan(PrintWriter out, ReassignPlan plan) {
    if (!plan.lines().isEmpty()) {
      for (int i = 0; i < plan.lines().size(); i++) {
        out.println((i + 1) + ". " + plan.lines().get(i));
      }
    }
    for (ReassignPlan.Warning w : plan.warnings()) {
      out.println("! " + w.text());
    }
    out.flush();
  }

  static boolean ask(Inv root, PrintWriter out, String q) {
    out.print(q + " [y/N] ");
    out.flush();
    try {
      String a =
          new BufferedReader(new InputStreamReader(root.stdin(), StandardCharsets.UTF_8))
              .readLine();
      return a != null && a.trim().toLowerCase(Locale.ROOT).startsWith("y");
    } catch (java.io.IOException e) {
      return false;
    }
  }

  static Map<String, Object> shortItem(Item i) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", i.id().toString());
    m.put("asset_tag", i.assetTag());
    m.put("name", i.name());
    m.put("status", i.status().db());
    if (i.deletedAt() != null) {
      m.put("deleted", true);
    }
    return m;
  }

  static Map<String, Object> planJson(ReassignPlan p, boolean dryRun) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("dry_run", dryRun);
    m.put("ok", p.ok());
    m.put("mode", p.mode());
    m.put("code", p.code());
    m.put("state", p.state() == null ? null : stateKind(p.state()));
    m.put("from", p.from() == null ? null : shortItem(p.from()));
    m.put("to", p.to() == null ? null : shortItem(p.to()));
    m.put("to_is_new", p.toIsNew());
    m.put("from_new_code", p.fromNewCode());
    m.put("to_old_code", p.toOldCode());
    m.put("old_code_fate", p.oldCodeFate());
    m.put("to_label_state", p.toLabelState() == null ? null : p.toLabelState().db());
    m.put("from_label_state", p.fromLabelState() == null ? null : p.fromLabelState().db());
    m.put("moved_sticker_fits", p.movedStickerFits());
    m.put("lines", p.lines());
    List<Map<String, Object>> ws = new ArrayList<>();
    for (ReassignPlan.Warning w : p.warnings()) {
      Map<String, Object> wm = new LinkedHashMap<>();
      wm.put("code", w.code());
      wm.put("text", w.text());
      wm.put("needs_ack", w.needsAck());
      ws.add(wm);
    }
    m.put("warnings", ws);
    m.put("todo", p.todo());
    List<Map<String, Object>> ps = new ArrayList<>();
    for (ReassignPlan.Print pr : p.prints()) {
      Map<String, Object> pm = new LinkedHashMap<>();
      pm.put("item_id", pr.itemId() == null ? null : pr.itemId().toString());
      pm.put("what", pr.what());
      ps.add(pm);
    }
    m.put("prints", ps);
    if (p.refusal() != null) {
      Map<String, Object> r = new LinkedHashMap<>();
      r.put("code", p.refusal().code());
      r.put("step", p.refusal().step());
      r.put("message", p.refusal().message());
      r.put(
          "admin_option",
          p.refusal().adminOption() == null
              ? null
              : p.refusal().adminOption().name().toLowerCase(Locale.ROOT));
      m.put("refusal", r);
    } else {
      m.put("refusal", null);
    }
    return m;
  }

  static String stateKind(TagService.CodeState s) {
    return switch (s) {
      case TagService.Owned o -> "owned";
      case TagService.Unclaimed u -> "unclaimed";
      case TagService.Retired r -> "retired";
      case TagService.Voided v -> "voided";
      case TagService.NeverIssued n -> "never_issued";
      case TagService.NotAnItemCode n -> n.kind();
    };
  }

  static String date(Instant i) {
    return i == null ? "" : Out.TIME.format(i);
  }

  static Item resolve(CliContext ctx, String ref) {
    return new ItemService(ctx.db).resolve(ref);
  }

  // ==================================================================== state, history, undo

  /** {@code inv tag state HL-000123}. */
  @Command(
      name = "state",
      mixinStandardHelpOptions = true,
      description = "What a label code is now: owner, blank tag, retired, voided, never issued.")
  static final class State implements Callable<Integer> {
    @ParentCommand TagCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", paramLabel = "CODE")
    String code;

    @Option(names = "--json", description = "Machine-readable JSON output.")
    boolean json;

    @Override
    public Integer call() {
      PrintWriter out = spec.commandLine().getOut();
      try (CliContext ctx = CliContext.open(parent.root)) {
        TagService tags = new TagService(ctx.db);
        TagService.CodeState s = tags.stateOf(code);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", s.code());
        m.put("state", stateKind(s));
        String text;
        switch (s) {
          case TagService.Owned o -> {
            Item i = o.item();
            m.put("item", shortItem(i));
            TagService.LabelInfo li = tags.labelInfo(i.id());
            m.put("label_state", li.state().db());
            m.put("label_template", li.templateName());
            m.put("label_printed_at", li.printedAt() == null ? null : li.printedAt().toString());
            m.put("active", o.active());
            text =
                s.code()
                    + "  owned by "
                    + i.name()
                    + " ("
                    + (o.deleted() ? "deleted" : i.status().db())
                    + ")\n  label: "
                    + li.state().db()
                    + (li.printedAt() == null
                        ? ""
                        : ", printed "
                            + date(li.printedAt())
                            + (li.templateName() == null ? "" : " with " + li.templateName()));
          }
          case TagService.Unclaimed u -> {
            m.put("returned_from", u.returnedFrom());
            text =
                s.code()
                    + "  unclaimed blank tag"
                    + (u.returnedFrom() == null ? "" : " (returned from " + u.returnedFrom() + ")");
          }
          case TagService.Retired r -> {
            m.put("retired_at", r.retiredAt() == null ? null : r.retiredAt().toString());
            m.put("last_owner", r.lastOwner() == null ? null : r.lastOwner().itemName());
            m.put("last_owner_code_now", r.lastOwnerCodeNow());
            text =
                s.code()
                    + "  retired"
                    + (r.retiredAt() == null ? "" : " " + date(r.retiredAt()))
                    + (r.lastOwner() == null
                        ? ""
                        : ". Last on "
                            + r.lastOwner().itemName()
                            + (r.lastOwnerCodeNow() == null
                                ? ""
                                : ", which is now " + r.lastOwnerCodeNow()));
          }
          case TagService.Voided v -> {
            m.put("voided_at", v.voidedAt() == null ? null : v.voidedAt().toString());
            text =
                s.code()
                    + "  voided blank tag"
                    + (v.voidedAt() == null ? "" : " (thrown away " + date(v.voidedAt()) + ")");
          }
          case TagService.NeverIssued n -> text = s.code() + "  never issued by HomelabInv";
          case TagService.NotAnItemCode n -> {
            m.put("message", n.message());
            text = (s.code().isEmpty() ? code : s.code()) + "  " + n.message();
          }
        }
        if (json || parent.root.json()) {
          out.println(Out.json(m));
        } else {
          out.println(text);
        }
        return s instanceof TagService.NotAnItemCode n && "unknown".equals(n.kind())
            ? Inv.NOT_FOUND
            : Inv.OK;
      }
    }
  }

  /** {@code inv tag history HL-000123} · {@code inv tag history --item HL-000512}. */
  @Command(
      name = "history",
      mixinStandardHelpOptions = true,
      description = "Every owner a code ever had, or (--item) every code an item ever had.")
  static final class History implements Callable<Integer> {
    @ParentCommand TagCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", arity = "0..1", paramLabel = "CODE")
    String code;

    @Option(names = "--item", description = "An item (tag, serial or MAC): its codes.")
    String item;

    @Option(names = "--json", description = "Machine-readable JSON output.")
    boolean json;

    @Override
    public Integer call() {
      if ((code == null) == (item == null)) {
        throw new ValidationException(
            "history_args", "code", "Give a code, or --item with an item (not both).");
      }
      PrintWriter out = spec.commandLine().getOut();
      try (CliContext ctx = CliContext.open(parent.root)) {
        TagService tags = new TagService(ctx.db);
        List<TagHistoryDao.Row> rows;
        Map<UUID, TagHistoryDao.Reassignment> reasons = new LinkedHashMap<>();
        if (item != null) {
          Item i = resolve(ctx, item);
          rows = tags.itemHistory(i.id());
          tags.reassignmentsForItem(i.id()).forEach(r -> reasons.put(r.id(), r));
        } else {
          rows = tags.history(code);
          tags.reassignmentsForCode(code).forEach(r -> reasons.put(r.id(), r));
          if (rows.isEmpty() && tags.stateOf(code) instanceof TagService.NotAnItemCode) {
            throw new dev.homelabinv.core.error.NotFoundException(
                "No label code matches '" + code + "'");
          }
        }
        if (json || parent.root.json()) {
          List<Map<String, Object>> list = new ArrayList<>();
          for (TagHistoryDao.Row r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("asset_tag", r.assetTag());
            m.put("item_id", r.itemId().toString());
            m.put("item_name", r.itemName());
            m.put("assigned_at", r.assignedAt() == null ? null : r.assignedAt().toString());
            m.put("unassigned_at", r.unassignedAt() == null ? null : r.unassignedAt().toString());
            m.put("how_assigned", r.howAssigned());
            m.put("how_unassigned", r.howUnassigned());
            m.put(
                "reassignment_id",
                r.reassignmentId() == null ? null : r.reassignmentId().toString());
            TagHistoryDao.Reassignment ra =
                r.reassignmentId() == null ? null : reasons.get(r.reassignmentId());
            if (ra != null) {
              m.put("reason", ra.reason());
              m.put("undone", ra.undoneAt() != null);
            }
            list.add(m);
          }
          out.println(Out.json(list));
          return Inv.OK;
        }
        List<List<String>> table = new ArrayList<>();
        for (TagHistoryDao.Row r : rows) {
          TagHistoryDao.Reassignment ra =
              r.reassignmentId() == null ? null : reasons.get(r.reassignmentId());
          String how =
              r.howAssigned()
                  + (r.howUnassigned() == null ? "" : " → " + r.howUnassigned())
                  + (ra != null && ra.reason() != null ? " · \"" + ra.reason() + "\"" : "")
                  + (ra != null && ra.undoneAt() != null ? " (undone)" : "");
          table.add(
              List.of(
                  item != null ? r.assetTag() : r.itemName(),
                  date(r.assignedAt()),
                  r.unassignedAt() == null ? "now" : date(r.unassignedAt()),
                  how,
                  r.reassignmentId() == null ? "" : r.reassignmentId().toString()));
        }
        Out.table(
            out,
            List.of(item != null ? "CODE" : "ITEM", "FROM", "UNTIL", "HOW", "REASSIGNMENT"),
            table);
        return Inv.OK;
      }
    }
  }

  /** {@code inv tag undo <reassignment-id>}. */
  @Command(name = "undo", mixinStandardHelpOptions = true, description = "Undo a reassignment.")
  static final class Undo implements Callable<Integer> {
    @ParentCommand TagCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", paramLabel = "REASSIGNMENT-ID")
    String id;

    @Option(names = "--json", description = "Machine-readable JSON output.")
    boolean json;

    @Override
    public Integer call() {
      UUID rid;
      try {
        rid = UUID.fromString(id.trim());
      } catch (IllegalArgumentException e) {
        throw new ValidationException(
            "id_invalid", "id", "Not a reassignment id: " + id + " (see inv tag history)");
      }
      PrintWriter out = spec.commandLine().getOut();
      try (CliContext ctx = CliContext.open(parent.root)) {
        TagService.UndoResult r = new TagService(ctx.db).undo(ctx.actor(), rid);
        if (json || parent.root.json()) {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("reassignment_id", r.reassignmentId().toString());
          m.put("items", r.items().stream().map(TagLabelCommands::shortItem).toList());
          m.put("created_item", r.createdItem() == null ? null : shortItem(r.createdItem()));
          out.println(Out.json(m));
        } else {
          out.println("Undone. Reassignment " + r.reassignmentId());
          for (Item i : r.items()) {
            out.println("  " + i.assetTag() + "  " + i.name());
          }
          if (r.createdItem() != null) {
            out.println(
                "  "
                    + r.createdItem().name()
                    + " was created by it and now has "
                    + r.createdItem().assetTag()
                    + " (delete it with inv edit if it isn't needed)");
          }
        }
        return Inv.OK;
      }
    }
  }

  // ==================================================================== reassign and friends

  /** Fields for {@code --to-new}: the same options as {@code inv add} (minus --tag-as, --count). */
  static final class NewItemOptions {
    @Option(names = "--cat", description = "--to-new: category name.")
    String category;

    @Option(names = "--name", description = "--to-new: name.")
    String name;

    @Option(names = "--loc", description = "--to-new: location code.")
    String location;

    @Option(names = "--parent", description = "--to-new: inside this item.")
    String parentItem;

    @Option(names = "--slot")
    String slot;

    @Option(names = "--serial")
    String serial;

    @Option(names = "--model")
    String model;

    @Option(names = "--mfr", description = "Manufacturer (created if new).")
    String manufacturer;

    @Option(names = "--status")
    String status;

    @Option(names = "--condition")
    String condition;

    @Option(names = "--qty")
    String quantity;

    @Option(names = "--tag", split = ",", description = "Tags, e.g. --tag 10gbe,spare.")
    List<String> tags = new ArrayList<>();

    @Option(names = "--item-type", split = ",", description = "Type(s) inside the category.")
    List<String> itemTypes = new ArrayList<>();

    @Option(names = "--set", description = "Any other field, e.g. --set hostname=pve02.")
    Map<String, String> set = new LinkedHashMap<>();

    @Option(names = "--custom", description = "Custom field, e.g. --custom capacity_bytes=8TB.")
    Map<String, String> custom = new LinkedHashMap<>();

    boolean any() {
      return category != null
          || name != null
          || location != null
          || parentItem != null
          || slot != null
          || serial != null
          || model != null
          || manufacturer != null
          || status != null
          || condition != null
          || quantity != null
          || !tags.isEmpty()
          || !itemTypes.isEmpty()
          || !set.isEmpty()
          || !custom.isEmpty();
    }

    ReassignRequest.NewItem toNewItem() {
      if (category == null || name == null) {
        throw new ValidationException(
            "new_item_fields", "name", "--to-new needs --cat and --name (like inv add).");
      }
      Map<String, Object> f = new LinkedHashMap<>(set);
      f.put("name", name);
      f.put("category_id", category);
      put(f, "location_id", location);
      put(f, "parent_id", parentItem);
      put(f, "slot", slot);
      put(f, "serial_number", serial);
      put(f, "model", model);
      put(f, "manufacturer_id", manufacturer);
      put(f, "status", status);
      put(f, "item_condition", condition);
      put(f, "quantity", quantity);
      if (!itemTypes.isEmpty()) {
        f.put("types", itemTypes);
      }
      return new ReassignRequest.NewItem(f, new LinkedHashMap<>(custom), tags);
    }

    private static void put(Map<String, Object> m, String k, Object v) {
      if (v != null) {
        m.put(k, v);
      }
    }
  }

  /** {@code inv tag reassign HL-000123 --to HL-000200} or {@code --to-new --cat … --name …}. */
  @Command(
      name = "reassign",
      mixinStandardHelpOptions = true,
      description = "Move a printed label's code to another item, or onto a new item.")
  static final class Reassign implements Callable<Integer> {
    @ParentCommand TagCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", paramLabel = "CODE", description = "The label to move.")
    String code;

    @Option(names = "--to", description = "The item that gets it (its tag, serial or MAC).")
    String to;

    @Option(names = "--to-new", description = "Create a new item with this code (inv add options).")
    boolean toNew;

    @Mixin ReassignOptions options;

    @Mixin NewItemOptions fields;

    @Override
    public Integer call() {
      if ((to == null) == !toNew) {
        throw new ValidationException("target_required", "to", "Give --to <item> or --to-new.");
      }
      if (!toNew && fields.any()) {
        throw new ValidationException(
            "new_item_fields", "to", "Item fields (--cat, --name, …) go with --to-new.");
      }
      return run(
          parent,
          spec,
          options,
          ctx ->
              toNew
                  ? ReassignRequest.toNew(code, fields.toNewItem())
                  : ReassignRequest.move(code, resolve(ctx, to).id()));
    }
  }

  /** {@code inv tag swap HL-000123 HL-000200 [--stickers-already-swapped]}. */
  @Command(
      name = "swap",
      mixinStandardHelpOptions = true,
      description = "Swap two labels' codes (both owners must be active).")
  static final class Swap implements Callable<Integer> {
    @ParentCommand TagCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", paramLabel = "CODE1")
    String code1;

    @Parameters(index = "1", paramLabel = "CODE2")
    String code2;

    @Option(
        names = "--stickers-already-swapped",
        description =
            "The stickers are already on the right devices: fix the records only (the default).")
    boolean stickersInPlace;

    @Option(
        names = {"--swap-stickers", "--no-stickers-already-swapped"},
        description = "You'll swap the stickers too.")
    boolean swapStickers;

    @Mixin ReassignOptions options;

    @Override
    public Integer call() {
      if (options.oldOwner != null || options.oldCode != null) {
        throw new ValidationException(
            "swap_options", "old-owner", "A swap takes no --old-owner or --old-code.");
      }
      if (stickersInPlace && swapStickers) {
        throw new ValidationException(
            "swap_options",
            "swap-stickers",
            "Choose --stickers-already-swapped or --swap-stickers.");
      }
      boolean inPlace = !swapStickers;
      return run(
          parent,
          spec,
          options,
          ctx -> ReassignRequest.swap(code1, ownerOf(ctx, code2).id(), inPlace));
    }

    private static Item ownerOf(CliContext ctx, String code) {
      TagService.CodeState s = new TagService(ctx.db).stateOf(code);
      if (s instanceof TagService.Owned o) {
        return o.item();
      }
      if (s instanceof TagService.NotAnItemCode n && "unknown".equals(n.kind())) {
        throw new dev.homelabinv.core.error.NotFoundException(
            "No item has the label " + code.trim());
      }
      throw new ValidationException(
          "swap_needs_owned",
          "code",
          code.trim() + " isn't on any item, so there's nothing to swap.");
    }
  }

  /** Common base for claim / adopt / reuse: {@code CODE --item <ref>}. */
  abstract static class OntoItem implements Callable<Integer> {
    @ParentCommand TagCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", paramLabel = "CODE")
    String code;

    @Option(
        names = "--item",
        required = true,
        description = "The item that gets the code (tag, serial or MAC).")
    String item;

    @Mixin ReassignOptions options;

    abstract ReassignRequest.Override override();

    /** The mode the code must lead to (claim_existing, adopt, reuse). */
    abstract String expectedMode();

    @Override
    public Integer call() {
      if (options.oldOwner != null) {
        throw new ValidationException(
            "old_owner_invalid", "old-owner", "--old-owner only applies to inv tag reassign.");
      }
      return run(
          parent,
          spec,
          options,
          ctx -> {
            ReassignRequest r =
                ReassignRequest.move(this.code, resolve(ctx, item).id()).withOverride(override());
            // the code must be what this command is for: no silent move of an owned code
            TagService.CodeState s = new TagService(ctx.db).stateOf(this.code);
            String want = expectedMode();
            boolean fits =
                switch (s) {
                  case TagService.Unclaimed u -> "claim_existing".equals(want);
                  case TagService.Voided v -> "claim_existing".equals(want);
                  case TagService.Retired x -> "reuse".equals(want);
                  case TagService.NeverIssued n -> "adopt".equals(want);
                  case TagService.Owned o -> false;
                  case TagService.NotAnItemCode n -> true; // refused by the plan
                };
            if (!fits) {
              throw new ValidationException("wrong_command", "code", wrongCommand(s, this.code));
            }
            return r;
          });
    }

    private static String wrongCommand(TagService.CodeState s, String code) {
      return switch (s) {
        case TagService.Owned o ->
            s.code()
                + " is on "
                + o.item().name()
                + ". Use inv tag reassign "
                + s.code()
                + " --to <item>.";
        case TagService.Unclaimed u ->
            s.code()
                + " is an unclaimed blank tag. Use inv tag claim "
                + s.code()
                + " --item <item>.";
        case TagService.Voided v ->
            s.code()
                + " is a voided blank tag. Use inv tag claim "
                + s.code()
                + " --item <item> --bring-back (admins).";
        case TagService.Retired r ->
            s.code() + " is retired. Use inv tag reuse " + s.code() + " --item <item> (admins).";
        case TagService.NeverIssued n ->
            s.code()
                + " was never issued. Use inv tag adopt "
                + s.code()
                + " --item <item> (admins).";
        case TagService.NotAnItemCode n -> n.message();
      };
    }
  }

  /** {@code inv tag claim HL-000600 --item HL-000200}: a blank tag onto an existing item (5.2). */
  @Command(
      name = "claim",
      mixinStandardHelpOptions = true,
      description = "Put an unclaimed blank tag on an existing item.")
  static final class Claim extends OntoItem {
    @Option(
        names = "--bring-back",
        description = "Admins: un-void a blank tag that was marked as thrown away, and use it.")
    boolean bringBack;

    @Override
    ReassignRequest.Override override() {
      return bringBack ? ReassignRequest.Override.BRING_BACK : ReassignRequest.Override.NONE;
    }

    @Override
    String expectedMode() {
      return "claim_existing";
    }
  }

  /** {@code inv tag adopt HL-001500 --item HL-000200} (admins, 3.1). */
  @Command(
      name = "adopt",
      mixinStandardHelpOptions = true,
      description = "Admins: give an item a code in HomelabInv format that was never issued.")
  static final class Adopt extends OntoItem {
    @Override
    ReassignRequest.Override override() {
      return ReassignRequest.Override.ADOPT;
    }

    @Override
    String expectedMode() {
      return "adopt";
    }
  }

  /** {@code inv tag reuse HL-000200 --item HL-000300} (admins, 3.1). */
  @Command(
      name = "reuse",
      mixinStandardHelpOptions = true,
      description = "Admins: give an item a retired code whose sticker was kept after all.")
  static final class Reuse extends OntoItem {
    @Override
    ReassignRequest.Override override() {
      return ReassignRequest.Override.REUSE;
    }

    @Override
    String expectedMode() {
      return "reuse";
    }
  }
}
