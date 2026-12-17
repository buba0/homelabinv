package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.Inv;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.DbStatusService;
import dev.homelabinv.core.db.Schema;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.DymoDeviceFinder;
import dev.homelabinv.core.print.DymoUsb;
import dev.homelabinv.core.print.PrintAgent;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.update.AgentUpdater;
import dev.homelabinv.core.update.AppVersion;
import dev.homelabinv.core.update.JarInstaller;
import dev.homelabinv.core.update.MigrationRunner;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/** {@code inv agent --name pi-dymo} and {@code inv agent doctor} (SPEC 6.7, 11.2). */
@Command(
    name = "agent",
    mixinStandardHelpOptions = true,
    description = "Run the print agent and scheduler in the foreground.",
    subcommands = {AgentCommand.Doctor.class})
public final class AgentCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Option(names = "--name", description = "Agent name (default: hostname).")
  String name;

  @Option(names = "--no-scheduler", description = "Print only, never run scheduled jobs.")
  boolean noScheduler;

  static String agentName(String name) {
    return name != null && !name.isBlank() ? name : PrintService.localAgentName();
  }

  @Override
  public Integer call() throws InterruptedException {
    AppConfig cfg = root.config();
    String n = agentName(name);
    try (Database db = Database.open(cfg, PoolPurpose.AGENT)) {
      AgentUpdater up = AgentUpdater.standard(db, cfg, n);
      var out = spec.commandLine().getOut();
      // SPEC-UPDATE 6.1/6.3: wait for (or run) a pending migration; update at once if required
      while (true) {
        SchemaState s = new DbStatusService(db).schemaState();
        if (s.writable()) {
          break;
        }
        if (s.kind() == SchemaState.Kind.NEWER) {
          out.println(s.describe());
          out.flush();
          if (up.tick(false, true)) {
            return AgentUpdater.EXIT_RESTART;
          }
        } else if (s.kind() == SchemaState.Kind.OLDER && up.isMigrateAgent(up.rules())) {
          Path dir = backupDir(db);
          out.println(
              "Migrating schema "
                  + s.current()
                  + " → "
                  + Schema.EXPECTED_VERSION
                  + " (backup to "
                  + dir
                  + ")");
          out.flush();
          var o =
              MigrationRunner.run(
                  cfg,
                  db,
                  dir,
                  s.current(),
                  Schema.EXPECTED_VERSION,
                  AppVersion.current().version());
          if (o.migrated()) {
            continue;
          }
          out.println(
              o.busy()
                  ? "Another program is migrating; waiting."
                  : "Migration not done: " + o.error());
        } else {
          out.println(s.describe() + " Waiting; checking again in 60 s.");
        }
        out.flush();
        Thread.sleep(60_000);
      }
      PrintAgent agent = new PrintAgent(db, n, !noScheduler);
      Runtime.getRuntime().addShutdownHook(new Thread(agent::close, "agent-stop"));
      JarInstaller.detect().ifPresent(l -> agent.onStarted(() -> up.afterStart(l.base())));
      agent.updateHook(
          () -> {
            try {
              return up.tick(agent.holdsScheduler(), false);
            } catch (RuntimeException e) {
              return false;
            }
          });
      out.println(
          "Agent "
              + n
              + " "
              + AppVersion.current().version()
              + " running"
              + (noScheduler ? " (print only)" : "")
              + ". Ctrl+C stops it.");
      out.flush();
      agent.runForever();
      if (agent.exitCode() == AgentUpdater.EXIT_RESTART) {
        out.println("Updated; exiting with 75 so the service manager restarts the new version.");
        out.flush();
      }
      return agent.exitCode();
    }
  }

  /** {@code update.backup_dir}, else {@code <agent base>/backups}, else the config folder's. */
  static Path backupDir(Database db) {
    String s =
        db.jdbi()
            .withHandle(
                h ->
                    dev.homelabinv.core.service.SettingsService.getString(
                        h, "update.backup_dir", null));
    if (s != null && !s.isBlank()) {
      return Path.of(s);
    }
    return JarInstaller.detect()
        .map(l -> l.base().resolve("backups"))
        .orElse(
            Path.of(
                System.getProperty("user.home"), ".local", "share", "homelabinv-cli", "backups"));
  }

  /** Checks DB access, HID devices and each printer's connection, with fixes. */
  @Command(
      name = "doctor",
      mixinStandardHelpOptions = true,
      description = "Check the agent's setup.")
  public static final class Doctor implements Callable<Integer> {
    @ParentCommand AgentCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      PrintWriter out = spec.commandLine().getOut();
      String n = agentName(parent.name);
      int problems = 0;
      AppConfig cfg = parent.root.config();
      try (Database db = Database.open(cfg, PoolPurpose.CLI)) {
        new DbStatusService(db).requireCurrent();
        out.println("ok   database " + db.host() + " reachable, schema current");
        List<Printer> mine =
            new PrintService(db)
                .printers().stream()
                    .filter(p -> n.equalsIgnoreCase(p.agentName()) || !p.viaAgent())
                    .toList();
        List<DymoDeviceFinder.HidInfo> hid = List.of();
        try {
          hid = DymoUsb.list();
          out.println("ok   HID: " + hid.size() + " device(s)");
          for (DymoDeviceFinder.HidInfo f : hid) {
            out.println("       " + (f.dymo() ? "DYMO " : "     ") + f);
          }
        } catch (RuntimeException | UnsatisfiedLinkError e) {
          out.println("FAIL HID library: " + e.getMessage());
          problems++;
        }
        for (Printer p : mine) {
          String where = p.viaAgent() ? " (agent " + p.agentName() + ")" : " (direct)";
          String c = p.connection();
          if (c.startsWith("hid:")) {
            boolean any = DymoDeviceFinder.pick(hid, c).isPresent();
            if (any) {
              out.println("ok   " + p.name() + where + ": DYMO visible");
              if (System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("linux")
                  && hid.stream()
                      .filter(DymoDeviceFinder.HidInfo::dymo)
                      .anyMatch(f -> f.path() != null && !Files.isWritable(Path.of(f.path())))) {
                out.println("FAIL " + p.name() + ": no write access to the hidraw device");
                out.println(
                    "     fix: echo 'SUBSYSTEM==\"hidraw\", ATTRS{idVendor}==\"0922\", MODE=\"0660\", GROUP=\"plugdev\"' | sudo tee /etc/udev/rules.d/91-dymo.rules");
                out.println(
                    "          sudo udevadm control --reload; sudo usermod -aG plugdev $USER; then replug the DYMO");
                problems++;
              }
            } else {
              out.println("FAIL " + p.name() + where + ": no DYMO matches " + c);
              for (String line : DymoDeviceFinder.explain(hid, c, n).split("\n")) {
                out.println("     " + line);
              }
              problems++;
            }
          } else if (c.startsWith("tcp://")) {
            URI u = URI.create(c);
            int port = u.getPort() < 0 ? 9100 : u.getPort();
            try (Socket s = new Socket()) {
              s.connect(new InetSocketAddress(u.getHost(), port), 3000);
              out.println(
                  "ok   " + p.name() + where + ": " + u.getHost() + ":" + port + " answers");
            } catch (Exception e) {
              out.println(
                  "FAIL "
                      + p.name()
                      + where
                      + ": "
                      + u.getHost()
                      + ":"
                      + port
                      + " "
                      + e.getMessage());
              out.println("     fix: check the IP in Labels → Printers and that port 9100 is open");
              problems++;
            }
          } else if (c.startsWith("raw:")) {
            String q = c.substring(4);
            boolean found = false;
            for (var ps : javax.print.PrintServiceLookup.lookupPrintServices(null, null)) {
              found |= ps.getName().equalsIgnoreCase(q);
            }
            out.println(
                (found ? "ok   " : "FAIL ")
                    + p.name()
                    + where
                    + ": OS queue \""
                    + q
                    + "\""
                    + (found ? "" : " not found"));
            if (!found) {
              out.println(
                  "     fix (Linux CUPS): lpadmin -p " + q + " -E -v usb://Zebra/... -m raw");
              problems++;
            }
          } else if (c.startsWith("file:")) {
            Path f = Path.of(c.substring(5));
            boolean ok = Files.isWritable(f);
            out.println(
                (ok ? "ok   " : "FAIL ")
                    + p.name()
                    + where
                    + ": "
                    + f
                    + (ok ? " writable" : " not writable"));
            problems += ok ? 0 : 1;
          } else {
            out.println("ok   " + p.name() + where + ": " + c);
          }
        }
      }
      out.println(problems == 0 ? "All good." : problems + " problem(s).");
      return problems == 0 ? Inv.OK : Inv.PRINTER;
    }
  }
}
