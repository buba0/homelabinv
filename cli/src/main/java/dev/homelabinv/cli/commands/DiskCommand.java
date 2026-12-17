package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.service.SmartImport;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv disk import-smart *.json} (SPEC 13.3). */
@Command(
    name = "disk",
    mixinStandardHelpOptions = true,
    description = "Disk tools.",
    subcommands = {DiskCommand.ImportSmart.class})
public final class DiskCommand {
  @ParentCommand Inv root;

  @Command(
      name = "import-smart",
      mixinStandardHelpOptions = true,
      description = "Update disks from 'smartctl -a --json' files, matched by serial number.")
  static final class ImportSmart implements Callable<Integer> {
    @ParentCommand DiskCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(arity = "1..*", description = "smartctl JSON files")
    List<Path> files;

    @Override
    public Integer call() throws Exception {
      Map<String, String> m = new LinkedHashMap<>();
      for (Path p : files) {
        m.put(p.getFileName().toString(), Files.readString(p, StandardCharsets.UTF_8));
      }
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<SmartImport.Result> res = new SmartImport(ctx.db).importFiles(ctx.actor(), m);
        var out = spec.commandLine().getOut();
        boolean unknown = false;
        if (parent.root.json()) {
          List<Map<String, Object>> rows = new ArrayList<>();
          for (SmartImport.Result r : res) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("file", r.file());
            x.put("serial_number", r.serial());
            x.put("asset_tag", r.item() == null ? null : r.item().assetTag());
            x.put("smart_status", r.status());
            x.put("power_on_hours", r.powerOnHours());
            x.put("wear_percent", r.wearPercent());
            x.put("message", r.message());
            rows.add(x);
            unknown |= r.item() == null;
          }
          out.println(Out.json(rows));
        } else {
          List<List<String>> rows = new ArrayList<>();
          for (SmartImport.Result r : res) {
            rows.add(
                List.of(
                    r.file(),
                    Out.nz(r.serial()),
                    r.item() == null ? "?" : r.item().assetTag(),
                    Out.nz(r.status()),
                    Out.nz(r.powerOnHours()),
                    Out.nz(r.message())));
            unknown |= r.item() == null;
          }
          Out.table(out, List.of("File", "Serial", "Tag", "SMART", "Hours", "Result"), rows);
        }
        return unknown ? Inv.NOT_FOUND : Inv.OK;
      }
    }
  }
}
