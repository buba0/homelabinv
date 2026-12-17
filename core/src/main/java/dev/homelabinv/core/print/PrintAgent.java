package dev.homelabinv.core.print;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.error.PrinterException;
import dev.homelabinv.core.repo.AgentDao;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.LabelJobDao;
import dev.homelabinv.core.repo.PrinterDao;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The print agent (SPEC 6.7): registers, heartbeats every 30 s, claims queued jobs for its printers
 * every 2 s with {@code FOR UPDATE SKIP LOCKED}, and, unless disabled, competes for the scheduler
 * with {@code GET_LOCK} so exactly one agent runs scheduled jobs.
 */
public final class PrintAgent implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(PrintAgent.class);
  public static final String SCHEDULER_LOCK = "homelabinv.scheduler";
  public static final Duration STALE = Duration.ofMinutes(5);
  public static final String VERSION = dev.homelabinv.core.update.AppVersion.current().version();

  /** A scheduled job the scheduler holder runs (filled by phase 7 and later). */
  public record ScheduledJob(String name, Duration every, Consumer<Database> run) {}

  /** Scheduled jobs; the agent holding the lock runs each one at its interval. */
  public static final List<ScheduledJob> JOBS = new CopyOnWriteArrayList<>();

  private static final java.util.Map<Database, dev.homelabinv.core.notify.WebhookService> WEBHOOKS =
      new java.util.concurrent.ConcurrentHashMap<>();

  static {
    JOBS.add(
        new ScheduledJob(
            "purge_label_jobs",
            Duration.ofHours(6),
            db ->
                db.jdbi()
                    .useExtension(
                        LabelJobDao.class,
                        d ->
                            d.purgeFinished(
                                Instant.now()
                                    .minus(
                                        Duration.ofDays(
                                            db.jdbi()
                                                .withHandle(
                                                    h ->
                                                        dev.homelabinv.core.service.SettingsService
                                                            .get(h, "jobs.retention_days")
                                                            .map(n -> n.asInt(30))
                                                            .orElse(30))))))));
    // SPEC-MENUS 9.3: values of deleted fields are kept under _removed for 30 days
    JOBS.add(
        new ScheduledJob(
            "purge_removed_values",
            Duration.ofHours(24),
            db -> dev.homelabinv.core.service.CategoryService.purgeRemovedValues(db, 30)));
    // SPEC 9.2: blobs no attachment references any more
    JOBS.add(
        new ScheduledJob(
            "purge_blobs",
            Duration.ofHours(24),
            dev.homelabinv.core.service.AttachmentService::purgeOrphanBlobs));
    // SPEC 13.1: alert checks, then sending to the channels (only the scheduler holder runs these)
    JOBS.add(
        new ScheduledJob(
            "alerts",
            Duration.ofMinutes(5),
            db -> {
              dev.homelabinv.core.notify.Alerts a = new dev.homelabinv.core.notify.Alerts(db);
              a.runChecks();
              a.sendPending();
            }));
    // SPEC 13.2: webhooks; one service per database so retry back-off survives between runs
    JOBS.add(
        new ScheduledJob(
            "webhooks",
            Duration.ofSeconds(30),
            db ->
                WEBHOOKS
                    .computeIfAbsent(db, dev.homelabinv.core.notify.WebhookService::new)
                    .dispatch()));
  }

  private final Database db;
  private final String name;
  private final boolean scheduler;
  private Handle lockHandle;
  private volatile boolean holdsScheduler;
  private volatile boolean running = true;
  private final java.util.Map<String, Instant> lastRun =
      new java.util.concurrent.ConcurrentHashMap<>();

  public PrintAgent(Database db, String name, boolean scheduler) {
    this.db = db;
    this.name = name;
    this.scheduler = scheduler;
  }

  public String name() {
    return name;
  }

  public boolean holdsScheduler() {
    return holdsScheduler;
  }

  public void register() {
    db.jdbi()
        .useExtension(
            AgentDao.class,
            d ->
                d.register(
                    Ids.newId(),
                    name,
                    System.getProperty("os.name") + " " + System.getProperty("os.arch"),
                    VERSION));
  }

  public void heartbeat() {
    db.jdbi().useExtension(AgentDao.class, d -> d.heartbeat(name, holdsScheduler));
  }

  /** Tries to take (or keep) the scheduler lock. The lock lives as long as its connection. */
  public boolean tryHoldScheduler() {
    if (!scheduler) {
      return false;
    }
    if (holdsScheduler && lockHandle != null) {
      try {
        lockHandle.createQuery("SELECT 1").mapTo(Integer.class).one();
        return true;
      } catch (RuntimeException e) {
        LOG.warn("scheduler lock connection lost", e);
        releaseLock();
      }
    }
    try {
      if (lockHandle == null) {
        lockHandle = db.jdbi().open();
      }
      Integer got =
          lockHandle
              .createQuery("SELECT GET_LOCK(:n, 0)")
              .bind("n", SCHEDULER_LOCK)
              .mapTo(Integer.class)
              .one();
      holdsScheduler = got != null && got == 1;
    } catch (RuntimeException e) {
      LOG.warn("scheduler lock failed", e);
      releaseLock();
    }
    return holdsScheduler;
  }

  private void releaseLock() {
    if (lockHandle != null) {
      try {
        // the handle goes back to the pool, so release explicitly
        if (holdsScheduler) {
          lockHandle
              .createQuery("SELECT RELEASE_LOCK(:n)")
              .bind("n", SCHEDULER_LOCK)
              .mapTo(Integer.class)
              .one();
        }
      } catch (RuntimeException ignored) {
        // connection gone: MySQL already dropped the lock
      }
      try {
        lockHandle.close();
      } catch (RuntimeException ignored) {
        // connection already gone
      }
      lockHandle = null;
    }
    holdsScheduler = false;
  }

  /** Runs scheduled jobs that are due (only when holding the lock). Returns names run. */
  public List<String> runDueJobs() {
    List<String> ran = new ArrayList<>();
    if (!holdsScheduler) {
      return ran;
    }
    Instant now = Instant.now();
    for (ScheduledJob j : JOBS) {
      Instant last = lastRun.get(j.name());
      if (last == null || !now.isBefore(last.plus(j.every()))) {
        lastRun.put(j.name(), now);
        try {
          j.run().accept(db);
          ran.add(j.name());
        } catch (RuntimeException e) {
          LOG.error("scheduled job {} failed", j.name(), e);
        }
      }
    }
    return ran;
  }

  /** Puts jobs claimed more than 5 minutes ago back in the queue. */
  public int requeueStale() {
    return db.jdbi()
        .withExtension(LabelJobDao.class, d -> d.requeueStale(Instant.now().minus(STALE)));
  }

  /** Claims up to 5 jobs in one transaction (SPEC 6.7 SQL). */
  public List<UUID> claim() {
    return db.tx(
        h -> {
          LabelJobDao d = h.attach(LabelJobDao.class);
          List<UUID> ids = d.lockQueued(name);
          if (!ids.isEmpty()) {
            d.claim(ids, name);
          }
          return ids;
        });
  }

  /** One loop pass: claim, then print each job and record the outcome. Returns jobs printed. */
  public int pollOnce() {
    int printed = 0;
    for (UUID id : claim()) {
      printed += printJob(id) ? 1 : 0;
    }
    return printed;
  }

  boolean printJob(UUID id) {
    LabelJobDao d = db.jdbi().onDemand(LabelJobDao.class);
    var job = d.findById(id).orElse(null);
    if (job == null) {
      return false;
    }
    try {
      Printer p =
          db.jdbi()
              .withExtension(PrinterDao.class, x -> x.findById(job.printerId()))
              .orElseThrow(() -> new PrinterException("Printer was deleted."));
      PrinterIo.send(p, job.payloadKind(), d.payload(id));
      d.finish(id, "printed", null);
      db.jdbi().useHandle(h -> dev.homelabinv.core.service.TagService.jobPrinted(h, id));
      LOG.info("printed job {} on {}", id, p.name());
      return true;
    } catch (RuntimeException e) {
      LOG.warn("job {} failed: {}", id, e.getMessage());
      d.finish(id, "failed", PrintService.trim(e.getMessage()));
      return false;
    }
  }

  private Runnable onStarted = () -> {};
  private java.util.function.BooleanSupplier updateHook = () -> false;
  private volatile int exitCode = 0;

  /** Runs once after the first heartbeat (SPEC-UPDATE 5.4: report a finished update). */
  public void onStarted(Runnable r) {
    this.onStarted = r;
  }

  /** Called every 60 s between jobs; true = a new jar is in place, exit with code 75. */
  public void updateHook(java.util.function.BooleanSupplier hook) {
    this.updateHook = hook;
  }

  public int exitCode() {
    return exitCode;
  }

  /**
   * Runs until {@link #close()}: heartbeat every 30 s, job loop every 2 s, update check every 60 s.
   */
  public void runForever() throws InterruptedException {
    register();
    tryHoldScheduler();
    heartbeat();
    try {
      onStarted.run();
    } catch (RuntimeException e) {
      LOG.warn("after start: {}", e.getMessage());
    }
    long lastBeat = System.nanoTime();
    long lastUpdate = System.nanoTime();
    while (running) {
      try {
        if (System.nanoTime() - lastBeat >= Duration.ofSeconds(30).toNanos()) {
          tryHoldScheduler();
          heartbeat();
          lastBeat = System.nanoTime();
        }
        requeueStale();
        pollOnce();
        runDueJobs();
        if (System.nanoTime() - lastUpdate >= Duration.ofSeconds(60).toNanos()) {
          lastUpdate = System.nanoTime();
          if (updateHook.getAsBoolean()) {
            exitCode = dev.homelabinv.core.update.AgentUpdater.EXIT_RESTART;
            running = false;
            break;
          }
        }
      } catch (RuntimeException e) {
        LOG.warn("agent loop: {}", e.getMessage());
      }
      Thread.sleep(2000);
    }
    releaseLock();
  }

  @Override
  public void close() {
    running = false;
    releaseLock();
  }
}
