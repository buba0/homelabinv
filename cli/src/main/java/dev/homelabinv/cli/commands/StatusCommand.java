package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.StatusService;
import dev.homelabinv.core.service.StatusService.ChildChoice;
import dev.homelabinv.core.service.StatusService.ChildMode;
import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv status HL-123 rma --field vendor=Shop --field case_number=RMA-5521} (SPEC 11.2).
 * Missing required fields → exit 2 with the list.
 */
@Command(name = "status", mixinStandardHelpOptions = true, description = "Change an item's status.")
public final class StatusCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(index = "0", description = "Asset tag, serial number or MAC.")
  String item;

  @Parameters(
      index = "1",
      arity = "0..1",
      description = "New status. Leave out to list the allowed targets and their fields.")
  String target;

  @Option(names = "--field", description = "Field for the change, e.g. --field borrower=Piotr.")
  Map<String, String> fields = new LinkedHashMap<>();

  @Option(names = "--override", description = "Admin: force a transition the rules don't allow.")
  boolean override;

  @Option(names = "--reason", description = "Why (needed with --override, min 10 characters).")
  String reason;

  @Option(names = "--children", description = "follow or detach (default per SPEC 5.4).")
  String children;

  @Option(
      names = "--detach-to",
      description = "Location code for detached children (default: the parent's location).")
  String detachTo;

  @Override
  public Integer call() {
    try (CliContext ctx = CliContext.open(root)) {
      ItemService items = new ItemService(ctx.db);
      StatusService service = new StatusService(ctx.db);
      Item i = items.resolve(item);
      PrintWriter out = spec.commandLine().getOut();
      if (target == null) {
        var actor = ctx.actor();
        out.println(
            i.assetTag()
                + " is "
                + dev.homelabinv.core.i18n.Labels.of(i.status())
                + ". Allowed: "
                + String.join(
                    ", ",
                    dev.homelabinv.core.domain.StatusTransitions.allowed(i.status(), i.consumable())
                        .stream()
                        .map(dev.homelabinv.core.i18n.Labels::of)
                        .toList()));
        for (Status s : StatusService.targets(actor, i)) {
          var r = service.requirements(actor, i.id(), s);
          if (!r.fields().isEmpty()) {
            out.println(
                "  "
                    + s
                    + (r.overrideNeeded() ? " (override)" : "")
                    + ": "
                    + String.join(
                        ", ",
                        r.fields().stream()
                            .map(f -> f.key() + (f.required() ? "*" : ""))
                            .toList()));
          }
        }
        return Inv.OK;
      }
      Status to;
      try {
        to = Status.parse(target);
      } catch (IllegalArgumentException e) {
        throw new ValidationException("status_invalid", "status", e.getMessage());
      }
      Map<UUID, ChildChoice> kids = new LinkedHashMap<>();
      if (children != null || detachTo != null) {
        ChildMode mode;
        try {
          mode =
              children == null
                  ? ChildMode.DETACH
                  : ChildMode.valueOf(children.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
          throw new ValidationException(
              "children_invalid", "children", "--children follow or detach");
        }
        UUID loc = null;
        if (detachTo != null) {
          Location l = new LocationService(ctx.db).byCode(detachTo);
          loc = l.id();
        }
        for (Item k : items.children(i.id())) {
          kids.put(k.id(), new ChildChoice(mode, loc));
        }
      }
      StatusService.Result r =
          service.change(
              ctx.actor(),
              new StatusService.Change(i.id(), i.version(), to, fields, override, reason, kids));
      for (String w : r.warnings()) {
        spec.commandLine().getErr().println("warning: " + w);
      }
      if (root.json()) {
        Map<String, Object> m = Out.item(r.item());
        m.put("warnings", r.warnings());
        m.put("replacement", r.replacement() == null ? null : Out.item(r.replacement()));
        out.println(Out.json(m));
      } else if (!root.quiet()) {
        out.println(r.item().assetTag() + ": " + i.status() + " → " + r.item().status());
        if (r.replacement() != null) {
          out.println(
              "Replacement: "
                  + r.replacement().assetTag()
                  + " (serial "
                  + r.replacement().serialNumber()
                  + ")");
        }
      }
      return Inv.OK;
    }
  }
}
