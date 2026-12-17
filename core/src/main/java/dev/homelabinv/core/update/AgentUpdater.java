package dev.homelabinv.core.update;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.DbStatusService;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.Agent;
import dev.homelabinv.core.notify.NotificationService;
import dev.homelabinv.core.repo.AgentDao;
import dev.homelabinv.core.service.SettingsService;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The agent's unattended updates (SPEC-UPDATE 5.3, 5.4): rules 1–5, "Update now", the post-update
 * health report, and the migrate agent's exception (6.3).
 */
public final class AgentUpdater {
  private static final Logger LOG = LoggerFactory.getLogger(AgentUpdater.class);

  /** Exit code meaning "restart me on the new jar" (5.3 step 6). */
  public static final int EXIT_RESTART = 75;

  /** The shared settings that steer agents. */
  public record Rules(
      String mode,
      LocalTime windowStart,
      LocalTime windowEnd,
      int delayHours,
      ZoneId zone,
      String migrateBy,
      String migrateAgent) {
    public static Rules defaults() {
      return new Rules(
          "auto",
          LocalTime.of(3, 0),
          LocalTime.of(5, 0),
          24,
          ZoneId.systemDefault(),
          "agent",
          null);
    }
  }

  /** What to do now; {@code state} goes into {@code agents.update_state} (null = up to date). */
  public record Decision(boolean install, String state, String reason) {}

  private final Database db;
  private final AppConfig cfg;
  private final String name;
  private final UpdateChecker checker;
  private final Optional<JarInstaller.Layout> layout;
  private final Clock clock;
  private final String java;

  public AgentUpdater(
      Database db,
      AppConfig cfg,
      String name,
      UpdateChecker checker,
      Optional<JarInstaller.Layout> layout,
      Clock clock,
      String java) {
    this.db = db;
    this.cfg = cfg;
    this.name = name;
    this.checker = checker;
    this.layout = layout;
    this.clock = clock;
    this.java = java;
  }

  public static AgentUpdater standard(Database db, AppConfig cfg, String name) {
    return new AgentUpdater(
        db,
        cfg,
        name,
        UpdateChecker.standard(db, UpdateChecker.Program.AGENT),
        JarInstaller.detect(),
        Clock.systemUTC(),
        JarInstaller.javaExe());
  }

  public Rules rules() {
    return db.jdbi()
        .withHandle(
            h -> {
              String w = SettingsService.getString(h, "update.agent_window", "03:00-05:00");
              String[] p = w.split("-");
              return new Rules(
                  SettingsService.getString(h, "update.agent_mode", "auto"),
                  LocalTime.parse(p[0].trim()),
                  LocalTime.parse(p.length > 1 ? p[1].trim() : "05:00"),
                  Integer.parseInt(SettingsService.getString(h, "update.agent_delay_hours", "24")),
                  ZoneId.of(
                      SettingsService.getString(
                          h,
                          "display_timezone",
                          dev.homelabinv.core.service.LocalDefaults.zoneId())),
                  SettingsService.getString(h, "update.migrate_by", "agent"),
                  SettingsService.getString(h, "update.migrate_agent", null));
            });
  }

  /**
   * This agent's minute inside the window, the same on every run (so agents don't all restart at
   * once).
   */
  static int minuteOffset(String agent, Rules r) {
    long len = Duration.between(r.windowStart(), r.windowEnd()).toMinutes();
    if (len <= 0) {
      len += 24 * 60;
    }
    return (int) Math.floorMod(agent.hashCode(), Math.max(1, len - 1));
  }

  static boolean inWindow(ZonedDateTime local, String agent, Rules r) {
    int day = 24 * 60;
    int start = r.windowStart().toSecondOfDay() / 60;
    int len = Math.floorMod(r.windowEnd().toSecondOfDay() / 60 - start, day);
    if (len == 0) {
      len = day;
    }
    int since = Math.floorMod(local.toLocalTime().toSecondOfDay() / 60 - start, day);
    return since >= minuteOffset(agent, r) && since < len;
  }

  /**
   * Rules 1–5 of 5.4. {@code urgent} = "Update now" or "update required" (skips 3 and 4, allows a
   * new MAJOR). {@code migrateAgent} may install although a migration is pending (6.3).
   */
  static Decision decide(
      Rules r,
      UpdateChecker.Offer offer,
      AppVersion running,
      int dbSchema,
      boolean idle,
      boolean urgent,
      String failedVersion,
      String agent,
      ZonedDateTime now,
      boolean migrateAgent) {
    if (!offer.available()) {
      return new Decision(
          false, failedVersion != null ? "failed:" + failedVersion : null, offer.reason());
    }
    ReleaseManifest m = offer.manifest();
    if ("off".equals(r.mode()) && !urgent) {
      return new Decision(false, null, "Agent updates are off");
    }
    if ("notify".equals(r.mode()) && !urgent) {
      return new Decision(false, "update available", "update.agent_mode is notify");
    }
    if (m.version().equals(failedVersion) && !urgent) {
      return new Decision(false, "failed:" + failedVersion, m.version() + " failed here before");
    }
    // rule 1
    if (!m.agentAutoUpdate()) {
      return new Decision(
          false, "update available", "Release " + m.version() + " is not for unattended agents");
    }
    boolean sameMajor =
        AppVersion.parseVersion(m.version()).getMajor() == running.semver().getMajor();
    if (!sameMajor && !urgent) {
      return new Decision(
          false, "update available", "A new MAJOR version is never installed unattended");
    }
    // rule 2
    if (m.schemaVersion() != dbSchema && !migrateAgent) {
      return new Decision(
          false,
          "update available",
          "Waiting for the database migration (schema "
              + dbSchema
              + " → "
              + m.schemaVersion()
              + ")");
    }
    if (!urgent) {
      // rule 3
      if (m.releasedAt() != null
          && m.releasedAt().plus(Duration.ofHours(r.delayHours())).isAfter(now.toInstant())) {
        return new Decision(
            false, "waiting for window", "Release is younger than " + r.delayHours() + " h");
      }
      // rule 4
      if (!inWindow(now.withZoneSameInstant(r.zone()), agent, r)) {
        return new Decision(false, "waiting for window", "Outside the update window");
      }
    }
    // rule 5
    if (!idle) {
      return new Decision(false, "waiting for window", "Busy printing");
    }
    return new Decision(true, "restarting", null);
  }

  Agent me() {
    return db.jdbi().withExtension(AgentDao.class, d -> d.findByName(name)).orElse(null);
  }

  void setState(String s) {
    db.jdbi().useExtension(AgentDao.class, d -> d.setUpdateState(name, s));
  }

  static String failedVersion(Agent a) {
    String s = a == null ? null : a.updateState();
    return s != null && s.startsWith("failed:") ? s.substring("failed:".length()) : null;
  }

  /** Is this agent the one that migrates (6.3)? */
  public boolean isMigrateAgent(Rules r) {
    return "agent".equals(r.migrateBy())
        && name.equals(r.migrateAgent())
        && cfg.migrateUser().isPresent();
  }

  /**
   * Called every 60 s from the agent loop. Returns true when a new jar is in place and the agent
   * should exit with {@link #EXIT_RESTART}.
   */
  public boolean tick(boolean holdsScheduler, boolean updateRequired) {
    if (checker.running().isDev()) {
      return false;
    }
    Agent a = me();
    boolean requested = a != null && a.updateRequested();
    UpdateChecker.Cache c = holdsScheduler ? checker.check(false, null) : checker.cache();
    UpdateChecker.Offer offer = checker.offer(c, Set.of());
    Rules r = rules();
    SchemaState schema = new DbStatusService(db).schemaState();
    boolean idle = db.jdbi().withExtension(AgentDao.class, d -> d.busyCount(name)) == 0;
    String failed = failedVersion(a);
    if (offer.available() && failed != null && !offer.manifest().version().equals(failed)) {
      failed = null; // a newer release clears the failure
    }
    Decision d =
        decide(
            r,
            offer,
            checker.running(),
            schema.current(),
            idle,
            requested || updateRequired,
            failed,
            name,
            ZonedDateTime.now(clock),
            isMigrateAgent(r));
    if (updateRequired && !d.install()) {
      setState("update required");
      return false;
    }
    if (!d.install()) {
      setState(d.state());
      return false;
    }
    if (layout.isEmpty()) {
      setState("update available");
      LOG.warn(
          "update {} available, but this agent doesn't run from the jar layout (SPEC-UPDATE 5.1)",
          offer.manifest().version());
      return false;
    }
    String to = offer.manifest().version();
    String from = checker.running().version();
    try {
      JarInstaller.Layout l = layout.get();
      checker.download(c, offer.asset(), l.lib(), null);
      JarInstaller.install(l, to, java);
      new UpdateStatus("switched", from, to, 0, null, null).write(l.base());
      db.jdbi()
          .useExtension(
              AgentDao.class,
              x -> {
                x.setUpdateState(name, "restarting");
                x.setUpdateRequested(name, false);
              });
      LOG.info("updated jar {} -> {}; restarting", from, to);
      return true;
    } catch (UpdateException e) {
      LOG.warn("agent update to {} failed: {}", to, e.getMessage());
      setState("failed:" + to);
      UpdateRecords.record(db, null, "agent " + name, from, to, "failed: " + e.getMessage());
      return false;
    }
  }

  /**
   * At start: report the outcome of an update (5.4 health check). Call after register + heartbeat.
   */
  public void afterStart(Path base) {
    Optional<UpdateStatus> st = UpdateStatus.read(base);
    if (st.isEmpty()) {
      return;
    }
    UpdateStatus s = st.get();
    String running = checker.running().version();
    if ("switched".equals(s.phase()) && running.equals(s.to())) {
      s.withPhase("ok").write(base);
      setState(null);
      MigrationRunner.notify(
          db,
          "agent_updated",
          "agent-upd:" + name + ":" + s.to(),
          "Agent " + name + " updated to " + s.to(),
          "From " + s.from() + ".");
      UpdateRecords.record(db, null, "agent " + name, s.from(), s.to(), "ok");
    } else if ("rolled_back".equals(s.phase())) {
      s.withPhase("rolled_back_reported").write(base);
      setState("failed:" + s.to());
      db.useTransaction(
          h ->
              NotificationService.create(
                  h,
                  "agent_update_failed",
                  "agent-upd-fail:" + name + ":" + s.to(),
                  "Agent " + name + ": update to " + s.to() + " failed",
                  "The new version didn't start three times, so the agent went back to "
                      + running
                      + ".",
                  null,
                  null));
      UpdateRecords.record(db, null, "agent " + name, s.from(), s.to(), "rolled back");
    }
  }
}
