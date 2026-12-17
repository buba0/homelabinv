package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Loan;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.RmaCase;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.domain.StatusTransitions;
import dev.homelabinv.core.domain.Vendor;
import dev.homelabinv.core.domain.VendorKind;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.repo.LoanDao;
import dev.homelabinv.core.repo.LocationDao;
import dev.homelabinv.core.repo.NoteDao;
import dev.homelabinv.core.repo.PurchaseDao;
import dev.homelabinv.core.repo.RmaDao;
import dev.homelabinv.core.repo.VendorDao;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * The status machine with required fields, side effects and child cascades (SPEC 5). Refuses
 * transitions not in 5.2 ({@code status_transition_invalid}) and missing fields ({@code
 * status_fields_missing}); admins may override with a reason of 10+ characters.
 */
public final class StatusService {
  /** What to do with a child when its parent changes status (SPEC 5.4). */
  public enum ChildMode {
    FOLLOW,
    DETACH
  }

  /** A child's choice; {@code detachTo} null = the parent's location. */
  public record ChildChoice(ChildMode mode, UUID detachTo) {}

  /** Kinds of input the dialog draws for a field. */
  public enum FieldKind {
    TEXT,
    LONG_TEXT,
    DATE,
    DECIMAL,
    BOOL,
    CHOICE,
    VENDOR,
    ITEM,
    CONDITION
  }

  /** One field the status change asks for. */
  public record FieldSpec(
      String key,
      String label,
      FieldKind kind,
      boolean required,
      List<String> options,
      String defaultValue,
      String hint) {}

  /** Everything the dialog / CLI needs to know about a target. */
  public record Requirements(
      Status target,
      List<FieldSpec> fields,
      boolean cascades,
      ChildMode defaultChildMode,
      List<Item> children,
      boolean overrideNeeded) {}

  /** A status change request. */
  public record Change(
      UUID itemId,
      int version,
      Status target,
      Map<String, String> fields,
      boolean override,
      String reason,
      Map<UUID, ChildChoice> children) {
    public Change {
      fields = fields == null ? Map.of() : fields;
      children = children == null ? Map.of() : children;
    }
  }

  /** The result: the updated item, warnings (e.g. warranty expired), a replacement item if made. */
  public record Result(Item item, List<String> warnings, Item replacement) {}

  /** Statuses whose children get the follow / detach choice (SPEC 5.4). */
  public static final Set<Status> CASCADING =
      EnumSet.of(Status.IN_REPAIR, Status.RMA, Status.LENT_OUT, Status.SOLD, Status.DISPOSED);

  public static final List<String> DISPOSAL_METHODS =
      List.of("recycled", "e-waste", "binned", "donated", "parts_harvested");
  public static final List<String> RMA_OUTCOMES =
      List.of("repaired", "replaced", "refunded", "rejected");

  private final Database db;

  public StatusService(Database db) {
    this.db = db;
  }

  /** Targets the actor may pick: the 5.2 targets, or every other status for an admin. */
  public static Set<Status> targets(Actor actor, Item item) {
    Set<Status> s = StatusTransitions.allowed(item.status(), item.consumable());
    if (actor.role() == Role.ADMIN) {
      Set<Status> all = EnumSet.allOf(Status.class);
      all.remove(item.status());
      if (item.consumable()) {
        all.retainAll(StatusTransitions.CONSUMABLE);
      }
      return all;
    }
    return s;
  }

  public Requirements requirements(Actor actor, UUID itemId, Status target) {
    return db.jdbi().withHandle(h -> requirements(h, ItemService.get(h, itemId), target));
  }

  static Requirements requirements(Handle h, Item item, Status target) {
    List<FieldSpec> f = new ArrayList<>();
    String today = today(h).toString();
    // leaving
    if (item.status() == Status.LENT_OUT && target != Status.LENT_OUT) {
      f.add(
          new FieldSpec(
              "condition_in",
              "Condition on return",
              FieldKind.CONDITION,
              false,
              ConditionService.activeCodes(h),
              item.condition().db(),
              null));
    }
    if (item.status() == Status.RMA && target != Status.RMA) {
      f.add(
          new FieldSpec(
              "outcome", "RMA outcome", FieldKind.CHOICE, true, RMA_OUTCOMES, null, null));
      f.add(
          new FieldSpec(
              "replacement_serial",
              "Replacement serial",
              FieldKind.TEXT,
              false,
              List.of(),
              null,
              "if replaced"));
      f.add(
          new FieldSpec(
              "replacement",
              "If replaced",
              FieldKind.CHOICE,
              false,
              List.of("same_tag", "new_item"),
              "same_tag",
              "same_tag: keep this tag with the new serial; new_item: new item, this one disposed"));
    }
    switch (target) {
      case RECEIVED ->
          f.add(
              new FieldSpec(
                  "received_date", "Received date", FieldKind.DATE, false, List.of(), today, null));
      case DEPLOYED -> {
        // owner request 2026-12-07: not every deployed item has a hostname (a radio). The
        // category decides: Hostname "Required" in Categories and Fields makes it required here,
        // "Hidden" leaves it out, otherwise it is optional.
        dev.homelabinv.core.domain.FieldMode hm =
            item.categoryId() == null
                ? dev.homelabinv.core.domain.FieldMode.SHOWN
                : CategoryService.form(h, item.categoryId())
                    .mode(dev.homelabinv.core.domain.BuiltinField.HOSTNAME);
        if (hm != dev.homelabinv.core.domain.FieldMode.HIDDEN) {
          boolean required =
              hm == dev.homelabinv.core.domain.FieldMode.REQUIRED && item.hostname() == null;
          f.add(
              new FieldSpec(
                  "hostname",
                  "Hostname",
                  FieldKind.TEXT,
                  required,
                  List.of(),
                  item.hostname(),
                  required ? "this category requires a hostname" : "optional"));
        }
        f.add(
            new FieldSpec("role_note", "Role note", FieldKind.TEXT, false, List.of(), null, null));
      }
      case SPARE ->
          f.add(
              new FieldSpec(
                  "spare_for",
                  "Spare for (asset tag)",
                  FieldKind.ITEM,
                  false,
                  List.of(),
                  null,
                  null));
      case IN_REPAIR ->
          f.add(
              new FieldSpec(
                  "issue",
                  "Issue summary",
                  FieldKind.LONG_TEXT,
                  true,
                  List.of(),
                  null,
                  "saved as an issue note"));
      case RMA -> {
        f.add(new FieldSpec("vendor", "Vendor", FieldKind.VENDOR, true, List.of(), null, null));
        f.add(
            new FieldSpec(
                "case_number", "RMA / case number", FieldKind.TEXT, true, List.of(), null, null));
        f.add(new FieldSpec("sent_on", "Date sent", FieldKind.DATE, true, List.of(), today, null));
        f.add(
            new FieldSpec(
                "tracking_out", "Tracking number", FieldKind.TEXT, false, List.of(), null, null));
        f.add(
            new FieldSpec(
                "expected_return",
                "Expected return",
                FieldKind.DATE,
                false,
                List.of(),
                null,
                null));
      }
      case LENT_OUT -> {
        f.add(
            new FieldSpec(
                "borrower", "Borrower name", FieldKind.TEXT, true, List.of(), null, null));
        int days = SettingsService.get(h, "loans.default_days").map(n -> n.asInt(14)).orElse(14);
        f.add(
            new FieldSpec(
                "due_on",
                "Due date",
                FieldKind.DATE,
                false,
                List.of(),
                today(h).plusDays(days).toString(),
                null));
        f.add(new FieldSpec("contact", "Contact", FieldKind.TEXT, false, List.of(), null, null));
      }
      case FOR_SALE -> {
        f.add(
            new FieldSpec(
                "asking_price",
                "Asking price",
                FieldKind.DECIMAL,
                true,
                List.of(),
                null,
                currency(h)));
        f.add(
            new FieldSpec(
                "listing_url", "Listing URL", FieldKind.TEXT, false, List.of(), null, null));
      }
      case SOLD -> {
        f.add(
            new FieldSpec("sold_date", "Sold date", FieldKind.DATE, true, List.of(), today, null));
        f.add(
            new FieldSpec(
                "sold_price", "Sold price", FieldKind.DECIMAL, true, List.of(), null, currency(h)));
        f.add(new FieldSpec("sold_to", "Buyer", FieldKind.TEXT, false, List.of(), null, null));
        f.add(
            new FieldSpec("sold_via", "Sold via", FieldKind.VENDOR, false, List.of(), null, null));
      }
      case DISPOSED -> {
        f.add(new FieldSpec("disposed_on", "Date", FieldKind.DATE, true, List.of(), today, null));
        f.add(
            new FieldSpec(
                "method", "Method", FieldKind.CHOICE, true, DISPOSAL_METHODS, null, null));
        if (isDisk(h, item)) {
          f.add(
              new FieldSpec(
                  "data_wiped",
                  "Data wiped / destroyed",
                  FieldKind.BOOL,
                  true,
                  List.of(),
                  null,
                  "required for disks"));
        }
      }
      case LOST ->
          f.add(
              new FieldSpec(
                  "last_seen", "Date last seen", FieldKind.DATE, true, List.of(), null, null));
      case RETIRED ->
          f.add(new FieldSpec("why", "Reason", FieldKind.TEXT, false, List.of(), null, null));
      default -> {}
    }
    List<Item> kids = new ItemDao(h).children(item.id());
    boolean cascades = CASCADING.contains(target) && !kids.isEmpty();
    ChildMode def =
        target == Status.RMA || target == Status.DISPOSED ? ChildMode.DETACH : ChildMode.FOLLOW;
    boolean override = !StatusTransitions.isAllowed(item.status(), target);
    return new Requirements(target, f, cascades, def, kids, override);
  }

  /** Disks need the "data wiped" tick (SPEC 5.3): categories with a capacity_bytes field. */
  static boolean isDisk(Handle h, Item item) {
    for (CustomFieldDef d : CategoryService.fields(h, item.categoryId())) {
      if (d.key().equals("capacity_bytes")) {
        return true;
      }
    }
    return false;
  }

  public Result change(Actor actor, Change c) {
    Permissions.require(actor, Action.CHANGE_STATUS);
    if (c.override()) {
      Permissions.require(actor, Action.STATUS_OVERRIDE);
    }
    return db.tx(h -> changeInTx(h, actor, Ids.newId(), c));
  }

  /** The same change for several items (Items screen bulk action), one transaction. */
  public List<Result> changeMany(
      Actor actor,
      List<Item> items,
      Status target,
      Map<String, String> fields,
      boolean override,
      String reason) {
    Permissions.require(actor, Action.CHANGE_STATUS);
    if (override) {
      Permissions.require(actor, Action.STATUS_OVERRIDE);
    }
    return db.tx(
        h -> {
          UUID req = Ids.newId();
          List<Result> out = new ArrayList<>();
          for (Item i : items) {
            out.add(
                changeInTx(
                    h,
                    actor,
                    req,
                    new Change(i.id(), i.version(), target, fields, override, reason, null)));
          }
          return out;
        });
  }

  private Result changeInTx(Handle h, Actor actor, UUID req, Change c) {
    ItemDao items = new ItemDao(h);
    Item item =
        items.lock(c.itemId()).orElseThrow(() -> new NotFoundException("No item " + c.itemId()));
    if (item.version() != c.version()) {
      throw new StaleDataException(item.assetTag() + " was changed by someone else. Reload?");
    }
    Status from = item.status();
    Status to = c.target();
    if (to == null || to == from) {
      throw new ValidationException(
          "status_same", "status", item.assetTag() + " is already " + from + ".");
    }
    if (item.consumable() && !StatusTransitions.CONSUMABLE.contains(to)) {
      throw new ValidationException(
          "status_consumable",
          "status",
          "Consumables use in_stock, retired or disposed only (stock changes go through stock movements).");
    }
    boolean allowed =
        item.consumable()
            ? StatusTransitions.allowed(from, true).contains(to)
            : StatusTransitions.isAllowed(from, to);
    if (!allowed) {
      if (!c.override()) {
        Set<Status> targets = StatusTransitions.allowed(from, item.consumable());
        throw new ValidationException(
            "status_transition_invalid",
            "status",
            "Can't go from "
                + dev.homelabinv.core.i18n.Labels.of(from)
                + " to "
                + dev.homelabinv.core.i18n.Labels.of(to)
                + ". Allowed: "
                + (targets.isEmpty()
                    ? "none (admin override only)"
                    : String.join(
                        ", ", targets.stream().map(dev.homelabinv.core.i18n.Labels::of).toList()))
                + ".");
      }
      if (actor.role() != Role.ADMIN) {
        throw new PermissionDeniedException("Only admins can override the status rules.");
      }
      if (c.reason() == null || c.reason().trim().length() < 10) {
        throw new ValidationException(
            "override_reason_required",
            "reason",
            "An override needs a reason of at least 10 characters.");
      }
    }
    Requirements req0 = requirements(h, item, to);
    Map<String, String> f = new LinkedHashMap<>();
    c.fields()
        .forEach(
            (k, v) -> {
              if (v != null && !v.isBlank()) {
                f.put(k.trim().toLowerCase(Locale.ROOT), v.trim());
              }
            });
    List<String> missing = new ArrayList<>();
    Set<String> known = new java.util.HashSet<>();
    for (FieldSpec s : req0.fields()) {
      known.add(s.key());
      if (s.required() && !f.containsKey(s.key())) {
        if (s.kind() == FieldKind.DATE
            && s.defaultValue() != null
            && !s.key().equals("last_seen")) {
          f.put(s.key(), s.defaultValue()); // dates default to today
        } else {
          missing.add(s.key());
        }
      }
    }
    if (!missing.isEmpty()) {
      throw new ValidationException(
          "status_fields_missing",
          missing.get(0),
          "Missing for " + to + ": " + String.join(", ", missing));
    }
    for (String k : f.keySet()) {
      if (!known.contains(k)) {
        throw new ValidationException(
            "status_field_unknown",
            k,
            "'"
                + k
                + "' isn't asked for when going to "
                + to
                + ". Fields: "
                + String.join(", ", known));
      }
    }
    if (to == Status.DISPOSED && f.containsKey("data_wiped") && !bool(f.get("data_wiped"))) {
      throw new ValidationException(
          "data_wipe_required",
          "data_wiped",
          "Disks must have their data wiped or destroyed before disposal.");
    }
    List<String> warnings = new ArrayList<>();
    Map<String, Object> cols = new LinkedHashMap<>();
    Map<String, Object> changes = new LinkedHashMap<>();
    cols.put("status", to);
    changes.put("status", Arrays.asList(from.db(), to.db()));
    Item replacement = null;
    LocalDate today = today(h);

    // ---- leaving ----
    if (from == Status.LENT_OUT) {
      LoanDao loans = h.attach(LoanDao.class);
      Loan open = loans.openFor(item.id()).orElse(null);
      Condition in =
          f.containsKey("condition_in")
                  && f.get("condition_in") != null
                  && !f.get("condition_in").isBlank()
              ? ConditionService.resolve(h, f.get("condition_in"), "condition_in")
              : null;
      if (open != null) {
        loans.close(open.id(), today, in == null ? null : in.db(), actor.userId());
        HistoryRecorder.record(
            h,
            actor,
            req,
            "loan",
            open.id(),
            "checkin",
            HistoryRecorder.diff(
                "returned_on",
                null,
                today.toString(),
                "condition_in",
                null,
                in == null ? null : in.db()));
        HistoryRecorder.record(
            h,
            actor,
            req,
            "item",
            item.id(),
            "checkin",
            HistoryRecorder.diff("borrower", open.borrowerName(), null));
      }
      if (in != null && !in.equals(item.condition())) {
        cols.put("item_condition", in);
        changes.put("item_condition", Arrays.asList(item.condition().db(), in.db()));
      }
    }
    if (from == Status.RMA) {
      RmaDao rmas = h.attach(RmaDao.class);
      String outcome = choice("outcome", f.get("outcome"), RMA_OUTCOMES);
      RmaCase open = rmas.openFor(item.id()).orElse(null);
      String newSerial = f.get("replacement_serial");
      if (open != null) {
        rmas.close(open.id(), today, outcome, newSerial, null, actor.userId());
        HistoryRecorder.record(
            h,
            actor,
            req,
            "rma_case",
            open.id(),
            "update",
            HistoryRecorder.diff(
                "outcome",
                null,
                outcome,
                "received_back_on",
                null,
                today.toString(),
                "replacement_serial",
                null,
                newSerial));
      }
      changes.put("rma_outcome", outcome);
      if (outcome.equals("replaced")) {
        String mode = f.getOrDefault("replacement", "same_tag");
        choice("replacement", mode, List.of("same_tag", "new_item"));
        if (mode.equals("same_tag")) {
          if (newSerial != null) {
            cols.put("serial_number", newSerial);
            changes.put("serial_number", Arrays.asList(item.serialNumber(), newSerial));
          }
        } else {
          replacement = createReplacement(h, actor, req, item, to, newSerial);
          // FIXES F-04: the RMA replacement "replaces" the failed item
          LinkService.link(h, actor, replacement.id(), item.id(), "replaces", null);
          // the old item is disposed instead of taking the new status
          cols.put("status", Status.DISPOSED);
          changes.put("status", Arrays.asList(from.db(), Status.DISPOSED.db()));
          changes.put(
              "replaced_by",
              HistoryRecorder.ref(replacement.id(), "asset_tag", replacement.assetTag()));
          to = Status.DISPOSED;
        }
      }
    }

    // ---- entering ----
    switch (c.target()) {
      case RECEIVED -> {
        LocalDate d = date("received_date", f.getOrDefault("received_date", today.toString()));
        if (h.attach(PurchaseDao.class).markReceived(item.id(), d, actor.userId()) > 0) {
          changes.put("purchase_received_date", d.toString());
        }
      }
      case DEPLOYED -> {
        if (f.containsKey("hostname")) {
          Object hn = ItemFields.normalise("hostname", f.get("hostname"));
          if (!hn.equals(item.hostname())) {
            cols.put("hostname", hn);
            changes.put("hostname", Arrays.asList(item.hostname(), hn));
          }
        }
        if (f.containsKey("role_note")) {
          changes.put("role_note", f.get("role_note"));
        }
      }
      case SPARE -> {
        if (f.containsKey("spare_for")) {
          // FIXES F-04: a spare_for link replaces the old spare-for:<tag> tag
          Item target = ItemService.resolve(h, f.get("spare_for"));
          boolean linked =
              LinkService.links(h, item.id()).stream()
                  .anyMatch(
                      l ->
                          l.type().code().equals("spare_for")
                              && l.other().id().equals(target.id()));
          if (!linked) {
            LinkService.link(h, actor, item.id(), target.id(), "spare_for", null);
          }
          changes.put("spare_for", target.assetTag());
        }
      }
      case IN_REPAIR -> {
        UUID note = Ids.newId();
        String body = f.get("issue");
        if (body.length() > 50_000) {
          throw new ValidationException("issue_too_long", "issue", "Max 50,000 characters.");
        }
        h.attach(NoteDao.class).insert(note, item.id(), null, "issue", body, false, actor.userId());
        HistoryRecorder.record(
            h,
            actor,
            req,
            "note",
            note,
            "create",
            HistoryRecorder.diff("kind", null, "issue", "item", null, item.assetTag()));
        if (!ConditionService.faulty(h, item.condition())) {
          cols.put("item_condition", Condition.FAULTY);
          changes.put(
              "item_condition", Arrays.asList(item.condition().db(), Condition.FAULTY.db()));
        }
        changes.put("issue", body.length() > 200 ? body.substring(0, 200) + "…" : body);
      }
      case RMA -> {
        Vendor v = vendor(h, actor, f.get("vendor"));
        LocalDate sent = date("sent_on", f.get("sent_on"));
        UUID rid = Ids.newId();
        String notes =
            f.containsKey("expected_return")
                ? "Expected back " + date("expected_return", f.get("expected_return"))
                : null;
        String cn = f.get("case_number");
        if (cn.length() > 80) {
          throw new ValidationException(
              "case_number_too_long", "case_number", "Max 80 characters.");
        }
        h.attach(RmaDao.class)
            .insert(rid, item.id(), v.id(), cn, sent, f.get("tracking_out"), notes, actor.userId());
        HistoryRecorder.record(
            h,
            actor,
            req,
            "rma_case",
            rid,
            "create",
            HistoryRecorder.diff(
                "case_number",
                null,
                cn,
                "vendor",
                null,
                v.name(),
                "sent_on",
                null,
                sent.toString()));
        changes.put("rma_case", cn);
        LocalDate wEnd = h.attach(PurchaseDao.class).warrantyEnd(item.id());
        if (wEnd != null && wEnd.isBefore(today)) {
          warnings.add("Warranty ended on " + wEnd + ".");
        }
      }
      case LENT_OUT -> {
        UUID lid = Ids.newId();
        String borrower = f.get("borrower");
        if (borrower.length() > 80) {
          throw new ValidationException("borrower_too_long", "borrower", "Max 80 characters.");
        }
        LocalDate due = f.containsKey("due_on") ? date("due_on", f.get("due_on")) : null;
        if (due != null && due.isBefore(today)) {
          throw new ValidationException("due_in_past", "due_on", "The due date is in the past.");
        }
        h.attach(LoanDao.class)
            .insert(
                lid,
                item.id(),
                borrower,
                f.get("contact"),
                today,
                due,
                item.condition().db(),
                from.db(),
                null,
                actor.userId());
        HistoryRecorder.record(
            h,
            actor,
            req,
            "loan",
            lid,
            "create",
            HistoryRecorder.diff(
                "borrower_name",
                null,
                borrower,
                "due_on",
                null,
                due == null ? null : due.toString()));
        HistoryRecorder.record(
            h,
            actor,
            req,
            "item",
            item.id(),
            "checkout",
            HistoryRecorder.diff("borrower", null, borrower));
        changes.put("borrower", borrower);
      }
      case FOR_SALE -> {
        BigDecimal price = decimal("asking_price", f.get("asking_price"));
        changes.put("asking_price", price.toPlainString() + " " + currency(h));
        if (f.containsKey("listing_url")) {
          changes.put("listing_url", f.get("listing_url"));
        }
        UUID note = Ids.newId();
        h.attach(NoteDao.class)
            .insert(
                note,
                item.id(),
                null,
                "note",
                "For sale: "
                    + price.toPlainString()
                    + " "
                    + currency(h)
                    + (f.containsKey("listing_url") ? "\n\n" + f.get("listing_url") : ""),
                false,
                actor.userId());
      }
      case SOLD -> {
        LocalDate d = date("sold_date", f.get("sold_date"));
        BigDecimal price = decimal("sold_price", f.get("sold_price"));
        cols.put("sold_date", d);
        cols.put("sold_price", price);
        cols.put("sold_currency", currency(h));
        changes.put("sold_date", Arrays.asList(null, d.toString()));
        changes.put("sold_price", Arrays.asList(null, price.toPlainString()));
        if (f.containsKey("sold_to")) {
          cols.put("sold_to", f.get("sold_to"));
          changes.put("sold_to", Arrays.asList(null, f.get("sold_to")));
        }
        if (f.containsKey("sold_via")) {
          Vendor v = vendor(h, actor, f.get("sold_via"));
          cols.put("sold_via", v.id());
          changes.put(
              "sold_via", Arrays.asList(null, HistoryRecorder.ref(v.id(), "name", v.name())));
        }
      }
      case DISPOSED -> {
        changes.put("disposed_on", date("disposed_on", f.get("disposed_on")).toString());
        changes.put("method", choice("method", f.get("method"), DISPOSAL_METHODS));
        if (f.containsKey("data_wiped")) {
          changes.put("data_wiped", bool(f.get("data_wiped")));
        }
      }
      case LOST -> changes.put("last_seen", date("last_seen", f.get("last_seen")).toString());
      case RETIRED -> {
        if (f.containsKey("why")) {
          changes.put("why", f.get("why"));
        }
        if (item.racked()) {
          cols.put("rack_u_start", null);
          cols.put("rack_u_height", null);
          changes.put("rack_u_start", Arrays.asList(item.rackUStart(), null));
        }
      }
      default -> {}
    }
    if (!allowed) {
      changes.put("override", true);
      changes.put("reason", c.reason().trim());
    }
    if (items.update(item.id(), item.version(), cols, actor.userId()) == 0) {
      throw new StaleDataException(item.assetTag() + " was changed by someone else. Reload?");
    }
    HistoryRecorder.record(h, actor, req, "item", item.id(), "status_change", changes);
    // ---- children (SPEC 5.4) ----
    if (CASCADING.contains(c.target())) {
      for (Item kid : items.children(item.id())) {
        ChildChoice ch =
            c.children().getOrDefault(kid.id(), new ChildChoice(req0.defaultChildMode(), null));
        Item fresh = items.lock(kid.id()).orElseThrow();
        if (ch.mode() == ChildMode.FOLLOW && !fresh.consumable() && fresh.status() != c.target()) {
          Map<String, Object> kc = new LinkedHashMap<>();
          kc.put("status", c.target());
          items.update(fresh.id(), fresh.version(), kc, actor.userId());
          Map<String, Object> kch = new LinkedHashMap<>();
          kch.put("status", Arrays.asList(fresh.status().db(), c.target().db()));
          kch.put("cascade_from", HistoryRecorder.ref(item.id(), "asset_tag", item.assetTag()));
          HistoryRecorder.record(h, actor, req, "item", fresh.id(), "status_change", kch);
        } else if (ch.mode() == ChildMode.DETACH || fresh.consumable()) {
          UUID loc = ch.detachTo() != null ? ch.detachTo() : item.locationId();
          Location target =
              h.attach(LocationDao.class)
                  .findById(loc)
                  .orElseThrow(() -> new NotFoundException("No location " + loc));
          Map<String, Object> kc = new LinkedHashMap<>();
          kc.put("parent_id", null);
          kc.put("slot", null);
          kc.put("location_id", target.id());
          items.update(fresh.id(), fresh.version(), kc, actor.userId());
          items.setLocationOfDescendants(fresh.id(), target.id(), actor.userId());
          HistoryRecorder.record(
              h,
              actor,
              req,
              "item",
              fresh.id(),
              "move",
              HistoryRecorder.diff(
                  "parent_id",
                  HistoryRecorder.ref(item.id(), "asset_tag", item.assetTag()),
                  null,
                  "location_id",
                  ItemService.display(h, "location_id", fresh.locationId()),
                  HistoryRecorder.ref(target.id(), "code", target.code())));
        }
      }
    }
    return new Result(ItemService.get(h, item.id()), warnings, replacement);
  }

  /** SPEC 5.3 leaving rma, outcome replaced, "new item": copy the item with the new serial. */
  private static Item createReplacement(
      Handle h, Actor actor, UUID req, Item old, Status status, String serial) {
    ItemDao dao = new ItemDao(h);
    Map<String, Object> cols = new LinkedHashMap<>();
    UUID id = Ids.newId();
    var cat = CategoryService.get(h, old.categoryId());
    cols.put("asset_tag", ItemService.nextTag(h, ItemService.prefix(h, cat)));
    cols.put("name", old.name());
    cols.put("category_id", old.categoryId());
    cols.put("manufacturer_id", old.manufacturerId());
    cols.put("model", old.model());
    cols.put("part_number", old.partNumber());
    cols.put("serial_number", serial);
    cols.put("status", status);
    cols.put("item_condition", Condition.NEW);
    cols.put("location_id", old.locationId());
    cols.put("quantity", BigDecimal.ONE);
    cols.put("is_consumable", false);
    cols.put("custom", old.custom());
    cols.put("description", old.description());
    dao.insert(id, cols, actor.userId());
    Map<String, Object> ch = new LinkedHashMap<>();
    ch.put("replaces", HistoryRecorder.ref(old.id(), "asset_tag", old.assetTag()));
    ch.put("serial_number", Arrays.asList(null, serial));
    HistoryRecorder.record(h, actor, req, "item", id, "create", ch);
    return ItemService.get(h, id);
  }

  static Vendor vendor(Handle h, Actor actor, String name) {
    VendorDao dao = h.attach(VendorDao.class);
    String n = name.trim();
    if (n.length() > 80) {
      throw new ValidationException("vendor_too_long", "vendor", "Max 80 characters.");
    }
    return dao.findByName(n)
        .orElseGet(
            () -> {
              UUID id = Ids.newId();
              dao.insert(id, n, null, VendorKind.SHOP.db(), actor.userId());
              HistoryRecorder.record(
                  h, actor, "vendor", id, "create", HistoryRecorder.diff("name", null, n));
              return dao.findById(id).orElseThrow();
            });
  }

  static LocalDate today(Handle h) {
    return LocalDate.now(
        ZoneId.of(
            SettingsService.getString(
                h, "display_timezone", dev.homelabinv.core.service.LocalDefaults.zoneId())));
  }

  static String currency(Handle h) {
    return SettingsService.getString(
        h, "currency", dev.homelabinv.core.service.LocalDefaults.currency());
  }

  private static LocalDate date(String key, String v) {
    try {
      return LocalDate.parse(v.trim());
    } catch (DateTimeParseException e) {
      throw new ValidationException("date_invalid", key, key + ": use YYYY-MM-DD.");
    }
  }

  private static BigDecimal decimal(String key, String v) {
    try {
      BigDecimal d = new BigDecimal(v.trim().replace(',', '.'));
      if (d.signum() < 0) {
        throw new ValidationException("price_negative", key, "Must not be negative.");
      }
      return d;
    } catch (NumberFormatException e) {
      throw new ValidationException("number_invalid", key, key + ": not a number.");
    }
  }

  private static String choice(String key, String v, List<String> options) {
    if (v == null) {
      throw new ValidationException("status_fields_missing", key, "Missing: " + key);
    }
    String t = v.trim().toLowerCase(Locale.ROOT);
    if (!options.contains(t)) {
      throw new ValidationException(
          "choice_invalid", key, key + ": one of " + String.join(", ", options));
    }
    return t;
  }

  private static boolean bool(String v) {
    return switch (v.trim().toLowerCase(Locale.ROOT)) {
      case "true", "yes", "y", "1", "on" -> true;
      default -> false;
    };
  }

  private static <E extends Enum<E>> List<String> names(Class<E> type) {
    List<String> out = new ArrayList<>();
    for (E e : type.getEnumConstants()) {
      out.add(e.name().toLowerCase(Locale.ROOT));
    }
    return out;
  }
}
