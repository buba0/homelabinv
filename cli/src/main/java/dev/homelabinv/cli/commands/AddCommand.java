package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.service.ItemService;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/** {@code inv add --cat "Hard drive" --name "WD Red 8TB" --loc HOME-LAB-SH2 ...} (SPEC 11.2). */
@Command(name = "add", mixinStandardHelpOptions = true, description = "Create an item.")
public final class AddCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Option(names = "--cat", required = true, description = "Category name.")
  String category;

  @Option(names = "--name", required = true)
  String name;

  @Option(names = "--loc", description = "Location code.")
  String location;

  @Option(names = "--parent", description = "Put it inside this item (asset tag).")
  String parent;

  @Option(names = "--slot", description = "Slot inside the parent, e.g. \"Bay 3\".")
  String slot;

  @Option(names = "--serial")
  String serial;

  @Option(names = "--model")
  String model;

  @Option(names = "--mfr", description = "Manufacturer (created if new).")
  String manufacturer;

  @Option(names = "--status", description = "Initial status (default in_stock).")
  String status;

  @Option(names = "--condition")
  String condition;

  @Option(names = "--qty", description = "Quantity (consumables).")
  String quantity;

  @Option(names = "--tag-as", description = "Use this asset tag instead of the next free one.")
  String assetTag;

  @Option(names = "--tag", split = ",", description = "Tags, e.g. --tag 10gbe,spare.")
  List<String> tags = new ArrayList<>();

  @Option(
      names = "--item-type",
      split = ",",
      description = "Type(s) inside the category, e.g. --item-type Label (FIXES F-02).")
  List<String> itemTypes = new ArrayList<>();

  @Option(names = "--set", description = "Any other field, e.g. --set hostname=pve02.")
  Map<String, String> set = new LinkedHashMap<>();

  @Option(names = "--custom", description = "Custom field, e.g. --custom capacity_bytes=8TB.")
  Map<String, String> custom = new LinkedHashMap<>();

  @Option(names = "--count", description = "Create N items with consecutive tags.")
  int count = 1;

  @Option(names = "--rack-u", description = "Lowest rack U (location must be a rack).")
  Integer rackU;

  @Option(names = "--height", description = "Rack height in U.")
  Integer height;

  @Option(names = "--price", description = "Price each: creates a purchase line (8.1).")
  java.math.BigDecimal price;

  @Option(names = "--vendor", description = "Vendor of that purchase (created if new).")
  String vendor;

  @Option(names = "--bought", description = "Order date YYYY-MM-DD (default today).")
  String bought;

  @Option(names = "--warranty-months")
  Integer warrantyMonths;

  @Option(names = "--print", description = "Print a label on the default (or --printer) printer.")
  boolean print;

  @Option(names = "--printer", description = "Printer for --print.")
  String printer;

  @Option(names = "--face", description = "front, rear or both.")
  String face;

  /** Hooks later phases add (purchase line, printing). */
  public interface AfterCreate {
    void run(CliContext ctx, AddCommand cmd, List<Item> created);
  }

  static final List<AfterCreate> AFTER = new ArrayList<>();

  @Override
  public Integer call() {
    Map<String, Object> f = new LinkedHashMap<>(set);
    f.put("name", name);
    f.put("category_id", category);
    put(f, "location_id", location);
    put(f, "parent_id", parent);
    put(f, "slot", slot);
    put(f, "serial_number", serial);
    put(f, "model", model);
    put(f, "manufacturer_id", manufacturer);
    put(f, "status", status);
    put(f, "item_condition", condition);
    put(f, "quantity", quantity);
    put(f, "asset_tag", assetTag);
    put(f, "rack_u_start", rackU);
    put(f, "rack_u_height", height);
    put(f, "rack_face", face);
    if (!itemTypes.isEmpty()) {
      f.put("types", itemTypes);
    }
    try (CliContext ctx = CliContext.open(root)) {
      ItemService items = new ItemService(ctx.db);
      List<Item> created = items.create(ctx.actor(), f, new LinkedHashMap<>(custom), tags, count);
      PrintWriter out = spec.commandLine().getOut();
      for (AfterCreate a : AFTER) {
        a.run(ctx, this, created);
      }
      if (price != null || vendor != null || bought != null || warrantyMonths != null) {
        java.time.LocalDate od;
        try {
          od = bought == null ? null : java.time.LocalDate.parse(bought);
        } catch (java.time.format.DateTimeParseException e) {
          throw new dev.homelabinv.core.error.ValidationException(
              "date_invalid", "bought", "--bought: YYYY-MM-DD");
        }
        new dev.homelabinv.core.service.PurchaseService(ctx.db)
            .create(
                ctx.actor(),
                new dev.homelabinv.core.service.PurchaseService.PurchaseInput(
                    vendor, null, od, null, null, null, null, null),
                created.stream()
                    .map(
                        i ->
                            new dev.homelabinv.core.service.PurchaseService.ExistingLine(
                                i.id(), price, warrantyMonths, null))
                    .toList(),
                List.of());
      }
      boolean auto =
          ctx.db
              .jdbi()
              .withHandle(
                  h ->
                      dev.homelabinv.core.service.SettingsService.getBool(
                          h, "labels.auto_print", false));
      if (print || auto) {
        var ps = new dev.homelabinv.core.print.PrintService(ctx.db);
        var p = ps.printer(printer);
        var o = ps.print(ctx.actor(), p, null, ps.itemTargets(created), 1);
        if (!root.json()) {
          PrintCommand.report(root, spec.commandLine().getErr(), p, o, created.size());
        }
      }
      if (root.json()) {
        out.println(
            Out.json(
                count == 1 ? Out.item(created.get(0)) : created.stream().map(Out::item).toList()));
      } else {
        for (Item i : created) {
          out.println(i.assetTag() + "  " + i.name());
        }
        if (serial != null && !root.quiet()) {
          var dupes = items.duplicateSerials(serial, created.get(0).id());
          if (!dupes.isEmpty()) {
            spec.commandLine()
                .getErr()
                .println(
                    "warning: serial "
                        + serial
                        + " is also on "
                        + String.join(", ", dupes.stream().map(Item::assetTag).toList()));
          }
        }
      }
      return Inv.OK;
    }
  }

  private static void put(Map<String, Object> m, String k, Object v) {
    if (v != null) {
      m.put(k, v);
    }
  }
}
