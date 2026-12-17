package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.ItemService.RackPos;
import dev.homelabinv.core.service.LocationService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv mv HL-123 HL-124 HOME-LAB-RACKA --rack-u 12 --height 2 --face front}. */
@Command(
    name = "mv",
    mixinStandardHelpOptions = true,
    description = "Move items. The last argument is the location.")
public final class MvCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(arity = "2..*", description = "Items..., then the location code.")
  List<String> args = new ArrayList<>();

  @Option(names = "--rack-u", description = "Lowest U (one item, rack locations only).")
  Integer rackU;

  @Option(
      names = "--height",
      description = "Height in U (default: current or the rack_units field, else 1).")
  Integer height;

  @Option(names = "--face", description = "front (default), rear or both.")
  String face;

  @Override
  public Integer call() {
    String code = args.get(args.size() - 1);
    List<String> refs = args.subList(0, args.size() - 1);
    RackPos pos = null;
    if (rackU != null) {
      RackFace f;
      try {
        f = face == null ? RackFace.FRONT : RackFace.parse(face);
      } catch (IllegalArgumentException e) {
        throw new ValidationException("rack_face_invalid", "face", e.getMessage());
      }
      pos = new RackPos(rackU, height == null ? 0 : height, f);
    } else if (height != null || face != null) {
      throw new ValidationException(
          "rack_u_required", "rack_u", "--height and --face need --rack-u.");
    }
    try (CliContext ctx = CliContext.open(root)) {
      ItemService items = new ItemService(ctx.db);
      Location to = new LocationService(ctx.db).byCode(code);
      List<java.util.UUID> ids = new ArrayList<>();
      for (String r : refs) {
        ids.add(items.resolve(r).id());
      }
      List<Item> moved = items.move(ctx.actor(), ids, to.id(), pos);
      if (root.json()) {
        spec.commandLine().getOut().println(Out.json(moved.stream().map(Out::item).toList()));
      } else if (!root.quiet()) {
        for (Item i : moved) {
          spec.commandLine()
              .getOut()
              .println(
                  i.assetTag() + " → " + to.code() + (i.racked() ? " U" + i.rackUStart() : ""));
        }
      }
      return Inv.OK;
    }
  }
}
