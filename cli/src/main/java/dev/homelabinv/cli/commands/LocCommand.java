package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.domain.RackNumbering;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.LocationService.Node;
import dev.homelabinv.core.service.Permissions;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv loc ls|add|rack} (SPEC 11.2). */
@Command(
    name = "loc",
    mixinStandardHelpOptions = true,
    description = "Locations.",
    subcommands = {LocCommand.Ls.class, LocCommand.Add.class, LocCommand.Rack.class})
public final class LocCommand implements Runnable {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  static Map<String, Object> json(Location l) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", l.id().toString());
    m.put("name", l.name());
    m.put("short_code", l.shortCode());
    m.put("code", l.code());
    m.put("type", l.type().db());
    m.put("parent_id", l.parentId() == null ? null : l.parentId().toString());
    m.put("depth", l.depth());
    m.put("rack_units", l.rackUnits());
    m.put("address", l.address());
    m.put("is_offsite", l.offsite());
    return m;
  }

  /** {@code inv loc ls [--tree]}. */
  @Command(
      name = "ls",
      mixinStandardHelpOptions = true,
      description = "Location list or tree with item counts.")
  static final class Ls implements Callable<Integer> {
    @ParentCommand LocCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--tree", description = "Indented tree.")
    boolean tree;

    @Override
    public Integer call() {
      Inv root = parent.root;
      try (CliContext ctx = CliContext.open(root)) {
        Permissions.require(ctx.actor(), Action.VIEW);
        List<Node> nodes = new LocationService(ctx.db).tree();
        PrintWriter out = spec.commandLine().getOut();
        if (root.json()) {
          out.println(
              Out.json(
                  nodes.stream()
                      .map(
                          n -> {
                            Map<String, Object> m = json(n.location());
                            m.put("items", n.directItems());
                            m.put("items_total", n.totalItems());
                            return m;
                          })
                      .toList()));
          return Inv.OK;
        }
        if (tree) {
          for (Node n : nodes) {
            Location l = n.location();
            out.printf(
                "%s%s  %s (%s)  %d item%s%n",
                "  ".repeat(l.depth()),
                l.name(),
                l.code(),
                l.type(),
                n.totalItems(),
                n.totalItems() == 1 ? "" : "s");
          }
          return Inv.OK;
        }
        List<List<String>> rows = new ArrayList<>();
        for (Node n : nodes) {
          Location l = n.location();
          rows.add(
              List.of(
                  l.code(),
                  l.name(),
                  dev.homelabinv.core.i18n.Labels.of(l.type()),
                  String.valueOf(n.directItems()),
                  String.valueOf(n.totalItems())));
        }
        Out.table(out, List.of("CODE", "NAME", "TYPE", "ITEMS", "TOTAL"), rows);
        return Inv.OK;
      }
    }
  }

  /**
   * {@code inv loc add --parent HOME-LAB --name "Rack A" --short RACKA --type rack --units 42}.
   * Streets: {@code inv loc add --name Elm --short ELM --type street}, then {@code --parent ELM
   * --name "Elm 10A" --short 10A --type address}.
   */
  @Command(name = "add", mixinStandardHelpOptions = true, description = "Create a location.")
  static final class Add implements Callable<Integer> {
    @ParentCommand LocCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(
        names = "--parent",
        description = "Parent location code (none for a street or a top-level site).")
    String parentCode;

    @Option(names = "--name", required = true)
    String name;

    @Option(names = "--short", description = "Short code (default: suggested from the name).")
    String shortCode;

    @Option(
        names = "--type",
        required = true,
        description =
            "street, site (or address), building, room, rack, shelf, cabinet, drawer,"
                + " container, vehicle, other.")
    String type;

    @Option(names = "--units", description = "Rack units (racks only, default 42).")
    Integer units;

    @Option(names = "--top-down", description = "Rack numbered from the top (U1 at the top).")
    boolean topDown;

    @Option(names = "--address", description = "Address (streets and sites only).")
    String address;

    @Option(names = "--offsite", description = "An off-site location (backup box elsewhere).")
    boolean offsite;

    @Override
    public Integer call() {
      LocationType t;
      try {
        t = LocationType.parse(type);
      } catch (IllegalArgumentException e) {
        throw new ValidationException("location_type_invalid", "type", e.getMessage());
      }
      try (CliContext ctx = CliContext.open(parent.root)) {
        LocationService locs = new LocationService(ctx.db);
        java.util.UUID pid = parentCode == null ? null : locs.byCode(parentCode).id();
        Location l =
            locs.create(
                ctx.actor(),
                new LocationInput(
                    name,
                    shortCode,
                    t,
                    pid,
                    units,
                    topDown ? RackNumbering.TOP_DOWN : null,
                    address,
                    offsite,
                    null));
        if (parent.root.json()) {
          spec.commandLine().getOut().println(Out.json(json(l)));
        } else {
          spec.commandLine().getOut().println(l.code() + "  " + l.name());
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv loc rack HOME-LAB-RACKA}: ASCII drawing, front and rear, U by U. */
  @Command(name = "rack", mixinStandardHelpOptions = true, description = "ASCII drawing of a rack.")
  static final class Rack implements Callable<Integer> {
    @ParentCommand LocCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Rack location code.")
    String code;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        Permissions.require(ctx.actor(), Action.VIEW);
        Location rack = new LocationService(ctx.db).byCode(code);
        if (!rack.isRack()) {
          throw new ValidationException("not_a_rack", rack.code() + " is not a rack.");
        }
        ItemService items = new ItemService(ctx.db);
        List<Item> occ = items.rackOccupants(rack.id());
        PrintWriter out = spec.commandLine().getOut();
        if (parent.root.json()) {
          out.println(Out.json(occ.stream().map(Out::item).toList()));
          return Inv.OK;
        }
        out.print(draw(rack, occ));
        List<Item> unracked =
            items.inLocation(rack.id(), false).stream()
                .filter(i -> !i.racked() && i.parentId() == null)
                .toList();
        if (!unracked.isEmpty()) {
          out.println(
              "Unracked in this rack: "
                  + String.join(
                      ", ", unracked.stream().map(i -> i.assetTag() + " " + i.name()).toList()));
        }
        return Inv.OK;
      }
    }

    static String draw(Location rack, List<Item> occ) {
      int n = rack.rackUnits();
      int w = 28;
      StringBuilder sb = new StringBuilder();
      sb.append(String.format("%s (%dU)%n", rack.code(), n));
      sb.append(String.format("     %-" + w + "s   %-" + w + "s%n", "FRONT", "REAR"));
      String border = "    +" + "-".repeat(w) + "+  +" + "-".repeat(w) + "+";
      sb.append(border).append('\n');
      int used = 0;
      int watts = 0;
      for (Item i : occ) {
        used += i.rackUHeight();
        watts += i.powerDrawW() == null ? 0 : i.powerDrawW();
      }
      for (int row = 0; row < n; row++) {
        int u = rack.rackNumbering() == RackNumbering.BOTTOM_UP ? n - row : row + 1;
        sb.append(
            String.format(
                "%3d |%s|  |%s| %d%n",
                u, cell(occ, u, RackFace.FRONT, w), cell(occ, u, RackFace.REAR, w), u));
      }
      sb.append(border).append('\n');
      sb.append(String.format("%d / %d U used · %d W%n", Math.min(used, n), n, watts));
      return sb.toString();
    }

    private static String cell(List<Item> occ, int u, RackFace face, int w) {
      for (Item i : occ) {
        boolean onFace = i.rackFace() == RackFace.BOTH || i.rackFace() == face;
        if (onFace && u >= i.rackUStart() && u <= i.rackUEnd()) {
          String text =
              u == i.rackUEnd()
                  ? " " + i.assetTag() + " " + i.name()
                  : (u == i.rackUStart() ? "" : "");
          String s = text.length() > w ? text.substring(0, w - 1) + "…" : text;
          return (s + "#".repeat(w)).substring(0, w).replace('#', u == i.rackUEnd() ? ' ' : '=');
        }
      }
      return " ".repeat(w);
    }
  }
}
