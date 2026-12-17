package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.DbStatusService;
import dev.homelabinv.core.update.AppVersion;
import dev.homelabinv.core.update.Downloader;
import dev.homelabinv.core.update.JarInstaller;
import dev.homelabinv.core.update.ReleaseManifest;
import dev.homelabinv.core.update.UpdateChecker;
import dev.homelabinv.core.update.UpdateException;
import dev.homelabinv.core.update.UpdateRecords;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import org.semver4j.Semver;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/** {@code inv update check|apply|rollback|status} (SPEC-UPDATE 5.2). */
@Command(
    name = "update",
    mixinStandardHelpOptions = true,
    description = "Update this CLI (and an agent sharing its folder) from GitHub Releases.",
    subcommands = {
      UpdateCommand.Check.class,
      UpdateCommand.Apply.class,
      UpdateCommand.Rollback.class,
      UpdateCommand.Status.class
    })
public final class UpdateCommand {
  @ParentCommand Inv root;

  static UpdateChecker checker(Database db) {
    return UpdateChecker.standard(db, UpdateChecker.Program.CLI);
  }

  static void notes(PrintWriter out, ReleaseManifest m) {
    out.println(
        "HomelabInv "
            + m.version()
            + (m.critical() ? "  (CRITICAL)" : "")
            + (m.releasedAt() == null
                ? ""
                : ", released " + m.releasedAt().toString().substring(0, 10)));
    if (m.notesMarkdown() != null && !m.notesMarkdown().isBlank()) {
      out.println();
      out.println(m.notesMarkdown().strip().indent(2));
    }
  }

  @Command(
      name = "check",
      description = "Check GitHub now. Exit 0 = up to date, 8 = update available.")
  static final class Check implements Callable<Integer> {
    @ParentCommand UpdateCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      AppConfig cfg = parent.root.config();
      try (Database db = Database.open(cfg, PoolPurpose.CLI)) {
        UpdateChecker uc = checker(db);
        UpdateChecker.Cache c = uc.check(true, null);
        UpdateChecker.Offer o = uc.offer(c, Set.of());
        PrintWriter out = spec.commandLine().getOut();
        if (parent.root.json()) {
          Map<String, Object> m = new LinkedHashMap<>();
          m.put("current", uc.running().version());
          m.put("latest", c.latestVersion());
          m.put("update_available", o.available());
          m.put("reason", o.reason());
          m.put("error", c.error());
          out.println(Out.json(m));
        } else {
          out.println("Installed: " + uc.running().version());
          out.println("Latest:    " + (c.latestVersion() == null ? "-" : c.latestVersion()));
          if (c.error() != null) {
            out.println(
                "Check:     "
                    + c.error()
                    + (c.rateLimitReset() == null
                        ? ""
                        : " (next check after " + Out.TIME.format(c.rateLimitReset()) + ")"));
          }
          if (o.available()) {
            out.println();
            notes(out, o.manifest());
            out.println("Run: inv update apply");
          } else if (o.reason() != null && c.error() == null) {
            out.println(
                o.reason() + (o.tooOld() && o.releaseUrl() != null ? ": " + o.releaseUrl() : ""));
          }
        }
        return o.available() ? Inv.UPDATE_AVAILABLE : Inv.OK;
      }
    }
  }

  @Command(name = "apply", description = "Download, verify, smoke-test and switch to the new jar.")
  static final class Apply implements Callable<Integer> {
    @ParentCommand UpdateCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--version", description = "A specific release (e.g. 1.4.2)")
    String version;

    @Option(names = "--yes", description = "Don't ask")
    boolean yes;

    @Option(
        names = "--from-dir",
        description = "Offline: a folder with update-manifest.json, .sig and the jar")
    Path fromDir;

    @Option(names = "--allow-downgrade", description = "Install an older release (asks twice)")
    boolean allowDowngrade;

    boolean ask(String q) throws java.io.IOException {
      if (yes) {
        return true;
      }
      spec.commandLine().getOut().print(q + " [y/N] ");
      spec.commandLine().getOut().flush();
      String a =
          new BufferedReader(new InputStreamReader(parent.root.stdin(), StandardCharsets.UTF_8))
              .readLine();
      return a != null && a.trim().toLowerCase(java.util.Locale.ROOT).startsWith("y");
    }

    @Override
    public Integer call() throws Exception {
      PrintWriter out = spec.commandLine().getOut();
      JarInstaller.Layout layout =
          JarInstaller.detect()
              .orElseThrow(
                  () ->
                      new UpdateException(
                          "This inv doesn't run from the update layout (<base>/lib/<jar> with current.txt,"
                              + " SPEC-UPDATE 5.1); install it with packaging/cli/install.sh first."));
      AppVersion running = AppVersion.current();
      if (running.isDev()) {
        throw new UpdateException("Development build: no self-update");
      }
      AppConfig cfg = parent.root.config();
      try (Database db = Database.open(cfg, PoolPurpose.CLI)) {
        UpdateChecker uc = checker(db);
        ReleaseManifest m;
        Path jar;
        UpdateChecker.Cache c = null;
        if (fromDir != null) {
          byte[] mj = Files.readAllBytes(fromDir.resolve("update-manifest.json"));
          byte[] ms = Files.readAllBytes(fromDir.resolve("update-manifest.json.sig"));
          m = uc.verifier().verified(mj, ms, null);
          jar = null;
        } else {
          c = version != null ? uc.release(version) : uc.check(true, null);
          m = uc.requireManifest(c);
          jar = null;
        }
        Semver to = AppVersion.parseVersion(m.version());
        if (!to.isGreaterThan(running.semver())) {
          if (!allowDowngrade) {
            out.println("Already on " + running.version() + "; " + m.version() + " is not newer.");
            return Inv.OK;
          }
          int minClient = minClientSchema(db);
          if (m.schemaVersion() < minClient) {
            throw new UpdateException(
                m.version()
                    + " can't write to this database any more (schema "
                    + m.schemaVersion()
                    + " < min_client_schema "
                    + minClient
                    + "); not installed");
          }
          if (!ask("Go BACK from " + running.version() + " to " + m.version() + "?")
              || !ask("Really downgrade to " + m.version() + "?")) {
            return Inv.OK;
          }
        } else {
          Semver min = AppVersion.parseVersion(m.minUpdateFrom());
          if (min != null && running.semver().isLowerThan(min)) {
            throw new UpdateException(
                "Too old to update directly to "
                    + m.version()
                    + "; first update to "
                    + m.minUpdateFrom()
                    + " or reinstall");
          }
          notes(out, m);
          if (!ask("Install " + m.version() + "?")) {
            return Inv.OK;
          }
        }
        ReleaseManifest.Asset a =
            m.cliJar().orElseThrow(() -> new UpdateException("The release has no CLI jar"));
        if (!a.name().equals(JarInstaller.jarName(m.version()))) {
          throw new UpdateException("Unexpected jar name " + a.name());
        }
        if (fromDir != null) {
          Path src = fromDir.resolve(a.name());
          Downloader.verifyLocal(src, a);
          jar = layout.lib().resolve(a.name());
          Files.copy(src, jar, StandardCopyOption.REPLACE_EXISTING);
        } else {
          out.println("Downloading " + a.name() + " (" + a.size() / 1024 / 1024 + " MB)…");
          out.flush();
          jar = uc.download(c, a, layout.lib(), null);
        }
        String old = JarInstaller.install(layout, m.version(), JarInstaller.javaExe());
        UpdateRecords.record(db, null, "cli", running.version(), m.version(), "ok");
        out.println(
            "Updated to "
                + m.version()
                + " (previous: "
                + JarInstaller.Layout.versionOf(old)
                + ").");
        if (Files.exists(layout.base().resolve("update-guard.sh"))
            || Files.exists(layout.base().resolve("update-guard.cmd"))) {
          out.println(
              "If an agent runs from this folder, restart it: sudo systemctl restart homelabinv-agent");
        }
        return Inv.OK;
      }
    }
  }

  static int minClientSchema(Database db) {
    return db.jdbi()
        .withHandle(
            h ->
                Integer.parseInt(
                    dev.homelabinv.core.service.SettingsService.getString(
                        h, "schema.min_client_schema", "0")));
  }

  @Command(name = "rollback", description = "Go back to the previous jar.")
  static final class Rollback implements Callable<Integer> {
    @ParentCommand UpdateCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      JarInstaller.Layout l =
          JarInstaller.detect()
              .orElseThrow(() -> new UpdateException("Not running from the update layout"));
      String now = JarInstaller.rollback(l);
      spec.commandLine()
          .getOut()
          .println(
              "Now on "
                  + JarInstaller.Layout.versionOf(now)
                  + ". If an agent runs from this folder: sudo systemctl restart homelabinv-agent");
      return Inv.OK;
    }
  }

  @Command(name = "status", description = "Installed and previous version, channel, last check.")
  static final class Status implements Callable<Integer> {
    @ParentCommand UpdateCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      PrintWriter out = spec.commandLine().getOut();
      var layout = JarInstaller.detect();
      try (Database db = Database.open(parent.root.config(), PoolPurpose.CLI)) {
        UpdateChecker uc = checker(db);
        UpdateChecker.Settings s = uc.settings();
        UpdateChecker.Cache c = uc.cache();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("installed", uc.running().version());
        m.put(
            "previous",
            layout.map(l -> JarInstaller.Layout.versionOf(l.previousJar())).orElse(null));
        m.put("layout", layout.map(l -> l.base().toString()).orElse("not managed (plain jar)"));
        m.put("enabled", s.enabled());
        m.put("repo", s.repo());
        m.put("channel", s.channel());
        m.put("token", s.token() == null ? "none" : "set");
        m.put("last_check", c.checkedAt() == null ? null : c.checkedAt().toString());
        m.put("latest", c.latestVersion());
        m.put("last_error", c.error());
        m.put(
            "rate_limited_until",
            c.rateLimitReset() == null ? null : c.rateLimitReset().toString());
        m.put("schema", new DbStatusService(db).schemaState().describe());
        if (parent.root.json()) {
          out.println(Out.json(m));
        } else {
          m.forEach((k, v) -> out.printf("%-19s %s%n", k, v == null ? "-" : v));
        }
        return Inv.OK;
      }
    }
  }
}
