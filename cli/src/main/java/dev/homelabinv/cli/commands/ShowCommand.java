package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.HistoryEvent;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.repo.HistoryDao;
import dev.homelabinv.core.repo.ManufacturerDao;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.HistoryText;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.Permissions;
import java.io.PrintWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv show HL-123}: fields, location path, children, last 10 history events (SPEC 11.2). */
@Command(name = "show", mixinStandardHelpOptions = true, description = "Show one item in full.")
public final class ShowCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(index = "0", description = "Asset tag, serial number or MAC.")
  String item;

  /** Extra sections later phases add to {@code inv show} (purchases, interfaces, ...). */
  public interface Section {
    void add(CliContext ctx, Item item, Map<String, Object> json, List<String> text);
  }

  static final List<Section> SECTIONS = new ArrayList<>();

  static {
    // interfaces and connections, purchase and warranty (SPEC 11.2 "show")
    SECTIONS.add(
        (ctx, item, json, text) -> {
          var net = new dev.homelabinv.core.service.NetworkService(ctx.db);
          var ifs = net.interfaces(item.id());
          var cs = net.connections(item.id());
          List<Map<String, Object>> jl = new ArrayList<>();
          for (var i : ifs) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("name", i.name());
            m.put("kind", i.kind());
            m.put("mac", i.mac());
            m.put("ip", i.ip());
            String to =
                cs.stream()
                    .filter(c -> c.aInterfaceId().equals(i.id()) || c.bInterfaceId().equals(i.id()))
                    .map(
                        c ->
                            c.aInterfaceId().equals(i.id())
                                ? c.bItemTag() + " " + c.bPort()
                                : c.aItemTag() + " " + c.aPort())
                    .findFirst()
                    .orElse(null);
            m.put("connected_to", to);
            jl.add(m);
          }
          json.put("interfaces", jl);
          if (!ifs.isEmpty()) {
            text.add("Interfaces");
            for (var m : jl) {
              text.add(
                  "  "
                      + m.get("name")
                      + "  "
                      + m.get("kind")
                      + (m.get("mac") == null ? "" : "  " + m.get("mac"))
                      + (m.get("ip") == null ? "" : "  " + m.get("ip"))
                      + (m.get("connected_to") == null ? "" : "  → " + m.get("connected_to")));
            }
          }
          var ps = new dev.homelabinv.core.service.PurchaseService(ctx.db);
          var lines = ps.linesForItem(item.id());
          if (!lines.isEmpty()) {
            var chip = ps.chip(item.id());
            json.put("warranty", chip.text());
            json.put("total_cost", ps.totalCost(item.id()).toPlainString());
            text.add(
                "Purchase       "
                    + lines.get(0).unitPrice().stripTrailingZeros().toPlainString()
                    + " · "
                    + chip.text()
                    + " · total cost "
                    + ps.totalCost(item.id()).stripTrailingZeros().toPlainString());
          }
        });
    SECTIONS.add(
        (ctx, item, json, text) -> {
          var loans = new dev.homelabinv.core.service.LoanService(ctx.db);
          var ls = loans.forItem(item.id());
          var rmas = loans.rmaCases(item.id());
          json.put(
              "loans",
              ls.stream()
                  .map(
                      l ->
                          Map.of(
                              "borrower",
                              l.borrowerName(),
                              "loaned_on",
                              l.loanedOn().toString(),
                              "due_on",
                              String.valueOf(l.dueOn()),
                              "returned_on",
                              String.valueOf(l.returnedOn())))
                  .toList());
          json.put(
              "rma_cases",
              rmas.stream()
                  .map(
                      r ->
                          Map.of(
                              "case_number",
                              r.caseNumber(),
                              "vendor",
                              String.valueOf(r.vendorName()),
                              "sent_on",
                              r.sentOn().toString(),
                              "outcome",
                              String.valueOf(r.outcome())))
                  .toList());
          ls.stream()
              .filter(l -> l.open())
              .findFirst()
              .ifPresent(
                  l ->
                      text.add(
                          "\nLent to "
                              + l.borrowerName()
                              + " since "
                              + l.loanedOn()
                              + (l.dueOn() == null ? "" : ", due " + l.dueOn())));
          for (var r : rmas) {
            text.add(
                (text.isEmpty() ? "\n" : "")
                    + "RMA "
                    + r.caseNumber()
                    + " with "
                    + r.vendorName()
                    + " sent "
                    + r.sentOn()
                    + (r.outcome() == null ? " (open)" : " → " + r.outcome()));
          }
        });
  }

  @Override
  public Integer call() {
    try (CliContext ctx = CliContext.open(root)) {
      Permissions.require(ctx.actor(), Action.VIEW);
      ItemService items = new ItemService(ctx.db);
      LocationService locs = new LocationService(ctx.db);
      Item i = items.resolve(item);
      Category cat = new CategoryService(ctx.db).get(i.categoryId());
      List<Location> crumb = i.locationId() == null ? List.of() : locs.breadcrumb(i.locationId());
      String path = String.join(" › ", crumb.stream().map(Location::name).toList());
      String code = crumb.isEmpty() ? "" : crumb.get(crumb.size() - 1).code();
      List<Item> parents = items.ancestors(i.id());
      List<Item> kids = items.children(i.id());
      List<String> tags = items.tags(i.id());
      List<dev.homelabinv.core.service.LinkService.LinkView> links =
          new dev.homelabinv.core.service.LinkService(ctx.db).links(i.id()); // FIXES F-04
      String mfr =
          i.manufacturerId() == null
              ? null
              : ctx.db
                  .jdbi()
                  .withExtension(ManufacturerDao.class, d -> d.findById(i.manufacturerId()))
                  .map(m -> m.name())
                  .orElse(null);
      List<HistoryEvent> hist =
          ctx.db.jdbi().withExtension(HistoryDao.class, d -> d.forEntity("item", i.id(), 10));
      PrintWriter out = spec.commandLine().getOut();
      Map<String, Object> json = Out.item(i);
      List<String> extra = new ArrayList<>();
      for (Section s : SECTIONS) {
        s.add(ctx, i, json, extra);
      }
      if (root.json()) {
        json.put("category", cat.name());
        json.put("manufacturer", mfr);
        json.put("location_code", code);
        json.put("location_path", path);
        json.put("parents", parents.stream().map(Item::assetTag).toList());
        json.put("children", kids.stream().map(Out::item).toList());
        json.put("tags", tags);
        json.put("links", links.stream().map(LinkCommand::json).toList());
        json.put(
            "history",
            hist.stream()
                .map(
                    e -> {
                      Map<String, Object> m = new LinkedHashMap<>();
                      m.put("action", e.action());
                      m.put("actor", e.actorName());
                      m.put("source", e.source());
                      m.put("occurred_at", e.occurredAt().toString());
                      m.put("text", HistoryText.sentence(e));
                      return m;
                    })
                .toList());
        out.println(Out.json(json));
        return Inv.OK;
      }
      out.println(root.ansi().string("@|bold " + i.assetTag() + "  " + i.name() + "|@"));
      row(
          out,
          "Status",
          Out.status(root.ansi(), i.status())
              + "  ("
              + dev.homelabinv.core.i18n.Labels.of(i.condition())
              + ")");
      row(out, "Category", cat.name());
      List<String> types = new dev.homelabinv.core.service.ItemService(ctx.db).types(i.id());
      if (!types.isEmpty()) {
        row(out, "Type", String.join(", ", types));
      }
      row(out, "Manufacturer", mfr);
      row(out, "Model", i.model());
      row(out, "Part number", i.partNumber());
      row(out, "Serial", i.serialNumber());
      row(out, "Location", code.isEmpty() ? null : code + "  (" + path + ")");
      if (i.racked()) {
        row(
            out,
            "Rack",
            "U"
                + i.rackUStart()
                + (i.rackUHeight() > 1 ? "–U" + i.rackUEnd() : "")
                + " "
                + dev.homelabinv.core.i18n.Labels.of(i.rackFace()));
      }
      if (!parents.isEmpty()) {
        row(
            out,
            "Inside",
            String.join(
                    " › ",
                    parents.reversed().stream().map(p -> p.assetTag() + " " + p.name()).toList())
                + (i.slot() == null ? "" : "  [" + i.slot() + "]"));
      }
      if (i.consumable()) {
        row(
            out,
            "Quantity",
            Out.nz(i.quantity())
                + " "
                + i.unit()
                + (i.minQuantity() == null ? "" : "  (min " + Out.nz(i.minQuantity()) + ")"));
      }
      row(out, "Hostname", i.hostname());
      row(out, "IP", i.primaryIp());
      row(out, "OS", i.os());
      row(out, "Firmware", i.firmware());
      row(out, "Power", i.powerDrawW() == null ? null : i.powerDrawW() + " W");
      row(out, "Tags", tags.isEmpty() ? null : String.join(", ", tags));
      for (var l : links) {
        row(out, "Link", LinkCommand.line(l));
      }
      row(out, "URL", i.externalUrl());
      i.custom()
          .forEach(
              (k, v) -> {
                if (!k.equals("_removed")) {
                  row(out, k, Out.nz(v));
                }
              });
      if (i.description() != null) {
        out.println();
        out.println(i.description());
      }
      for (String line : extra) {
        out.println(line);
      }
      if (!kids.isEmpty()) {
        out.println();
        out.println("Contains:");
        for (Item k : kids) {
          out.println(
              "  "
                  + k.assetTag()
                  + "  "
                  + k.name()
                  + (k.slot() == null ? "" : "  [" + k.slot() + "]")
                  + "  "
                  + Out.status(root.ansi(), k.status()));
        }
      }
      if (!hist.isEmpty()) {
        out.println();
        out.println("History:");
        Instant now = Instant.now();
        for (HistoryEvent e : hist) {
          out.println("  " + HistoryText.sentence(e) + HistoryText.suffix(e, now));
        }
      }
      return Inv.OK;
    }
  }

  static void row(PrintWriter out, String label, String value) {
    if (value != null && !value.isBlank()) {
      out.printf("  %-14s %s%n", label, value);
    }
  }
}
