package dev.homelabinv.desktop.update;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.update.DesktopInstaller;
import dev.homelabinv.core.update.InstallLayout;
import dev.homelabinv.core.update.Platform;
import dev.homelabinv.core.update.UpdateChecker;
import dev.homelabinv.core.update.UpdateException;
import dev.homelabinv.core.update.UpdateRecords;
import dev.homelabinv.desktop.util.UiState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The desktop updater's state (SPEC-UPDATE 4.1): checks at start and every 6 h ± 30 min, the
 * current offer, the background download, and "ready to restart". One per process.
 */
public final class DesktopUpdates {
  private static final Logger LOG = LoggerFactory.getLogger(DesktopUpdates.class);
  private static DesktopUpdates instance;

  /** What the badge shows. */
  public enum Phase {
    NONE,
    AVAILABLE,
    DOWNLOADING,
    READY,
    FAILED
  }

  private final UpdateChecker checker;
  private final InstallLayout layout;
  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private volatile UpdateChecker.Cache cache;
  private volatile UpdateChecker.Offer offer =
      new UpdateChecker.Offer(false, null, null, null, false, null);
  private volatile Phase phase = Phase.NONE;
  private volatile long done;
  private volatile long total;
  private volatile String error;
  private volatile SwingWorker<Void, Void> download;
  private volatile boolean swapOnExit;
  private final Database db;

  private DesktopUpdates(Database db) {
    this.db = db;
    this.checker = UpdateChecker.standard(db, UpdateChecker.Program.DESKTOP);
    this.layout = InstallLayout.detect();
  }

  public static synchronized DesktopUpdates get(Database db) {
    if (instance == null) {
      instance = new DesktopUpdates(db);
      instance.schedule();
    }
    return instance;
  }

  public UpdateChecker checker() {
    return checker;
  }

  public InstallLayout layout() {
    return layout;
  }

  public UpdateChecker.Offer offer() {
    return offer;
  }

  public UpdateChecker.Cache cache() {
    return cache;
  }

  public Phase phase() {
    return phase;
  }

  public int percent() {
    return total <= 0 ? 0 : (int) (100 * done / total);
  }

  public String error() {
    return error;
  }

  public void onChange(Runnable r) {
    listeners.add(r);
  }

  void fire() {
    SwingUtilities.invokeLater(() -> listeners.forEach(Runnable::run));
  }

  // ---- per-desktop choices (ui-state.json) ----

  static Set<String> skipped() {
    Set<String> s = new HashSet<>(UiState.getList("update.skipped"));
    s.addAll(UiState.getList("update.failed"));
    return s;
  }

  public void skip(String version) {
    List<String> l = new ArrayList<>(UiState.getList("update.skipped"));
    if (!l.contains(version)) {
      l.add(version);
    }
    UiState.putList("update.skipped", l);
    recompute();
  }

  public static void markFailed(String version) {
    List<String> l = new ArrayList<>(UiState.getList("update.failed"));
    if (!l.contains(version)) {
      l.add(version);
    }
    UiState.putList("update.failed", l);
  }

  /** "Later": hide the badge for 24 h (a critical update: at most a day, too). */
  public void later() {
    UiState.putString("update.snooze_until", Instant.now().plusSeconds(24 * 3600).toString());
    fire();
  }

  public boolean snoozed() {
    String s = UiState.getString("update.snooze_until", null);
    return s != null && Instant.parse(s).isAfter(Instant.now());
  }

  static String channelOverride() {
    String c = UiState.getString("update.channel", null);
    return c == null || c.isBlank() ? null : c;
  }

  // ---- checking ----

  void schedule() {
    Random r = new Random();
    Timer first = new Timer(5_000, e -> checkInBackground(false));
    first.setRepeats(false);
    first.start();
    int every = (6 * 3600 + r.nextInt(3600) - 1800) * 1000;
    new Timer(every, e -> checkInBackground(false)).start();
  }

  /** Check (from the shared cache unless {@code force}), off the EDT. */
  public void checkInBackground(boolean force) {
    new SwingWorker<UpdateChecker.Cache, Void>() {
      @Override
      protected UpdateChecker.Cache doInBackground() {
        return checker.check(force, channelOverride());
      }

      @Override
      protected void done() {
        try {
          cache = get();
          recompute();
        } catch (Exception e) {
          LOG.info("update check failed: {}", e.getMessage());
        }
      }
    }.execute();
  }

  void recompute() {
    if (cache == null) {
      return;
    }
    UpdateChecker.Offer o = checker.offer(cache, skipped());
    boolean changed =
        offer.manifest() == null
            || o.manifest() == null
            || !o.manifest().version().equals(offer.manifest().version());
    offer = o;
    if (changed && phase != Phase.DOWNLOADING && phase != Phase.READY) {
      phase = o.available() ? Phase.AVAILABLE : Phase.NONE;
      if (o.available() && layout.managed() && autoDownload()) {
        startDownload();
      }
    }
    fire();
  }

  boolean autoDownload() {
    try {
      return db.jdbi()
          .withHandle(
              h ->
                  dev.homelabinv.core.service.SettingsService.getBool(
                      h, "update.desktop_auto_download", true));
    } catch (RuntimeException e) {
      return true;
    }
  }

  // ---- download and unpack ----

  public synchronized void startDownload() {
    if (!offer.available()
        || !layout.managed()
        || phase == Phase.DOWNLOADING
        || phase == Phase.READY) {
      return;
    }
    var o = offer;
    var c = cache;
    phase = Phase.DOWNLOADING;
    error = null;
    done = 0;
    total = o.asset().size();
    fire();
    download =
        new SwingWorker<>() {
          @Override
          protected Void doInBackground() {
            String os = Platform.current().os();
            DesktopInstaller.checkSpace(layout.base(), o.asset().size());
            Path dir = layout.updates().resolve(o.manifest().version());
            Path f = null;
            for (int attempt = 1; ; attempt++) {
              try {
                f =
                    checker.download(
                        c,
                        o.asset(),
                        dir,
                        (d, t) -> {
                          done = d;
                          total = t;
                          fire();
                          if (isCancelled()) {
                            throw new UpdateException("Cancelled");
                          }
                        });
                break;
              } catch (UpdateException e) {
                if (attempt >= 3
                    || isCancelled()
                    || !e.getMessage().startsWith("Download corrupted")) {
                  throw e;
                }
              }
            }
            DesktopInstaller.unpack(
                layout, f, checker.running().version(), o.manifest().version(), os);
            return null;
          }

          @Override
          protected void done() {
            try {
              get();
              phase = Phase.READY;
            } catch (java.util.concurrent.CancellationException e) {
              phase = Phase.AVAILABLE;
            } catch (Exception e) {
              Throwable t = e.getCause() != null ? e.getCause() : e;
              error = t.getMessage();
              phase = Phase.FAILED;
              LOG.warn("update download failed: {}", error);
            }
            fire();
          }
        };
    download.execute();
  }

  public void cancelDownload() {
    if (download != null) {
      download.cancel(true);
    }
  }

  // ---- restart ----

  /** Refuses while scans wait to be sent (main spec 7.6). */
  public static String blocker() {
    Path p = UiState.file().resolveSibling("pending-scans.json");
    try {
      if (Files.isRegularFile(p) && Files.size(p) > 2) {
        return "Some scans are still waiting to be saved. Send them first (Tools → Pending scans).";
      }
    } catch (java.io.IOException e) {
      return null;
    }
    return null;
  }

  /** Restart now: start the swap script, then exit. */
  public void restartNow() {
    try {
      DesktopInstaller.startSwap(
          layout, offer.manifest().version(), false, false, Platform.current().os());
      UpdateRecords.record(
          db,
          null,
          "desktop",
          checker.running().version(),
          offer.manifest().version(),
          "restarting");
      System.exit(0);
    } catch (java.io.IOException e) {
      throw new UpdateException("Couldn't start the update: " + e.getMessage(), e);
    }
  }

  /** "When I close the app": the swap runs at exit with --verify-only. */
  public void swapWhenClosing() {
    if (swapOnExit) {
      return;
    }
    swapOnExit = true;
    String v = offer.manifest().version();
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  try {
                    DesktopInstaller.startSwap(layout, v, true, false, Platform.current().os());
                  } catch (Exception e) {
                    LOG.warn("couldn't start the swap at exit: {}", e.getMessage());
                  }
                },
                "update-swap"));
    fire();
  }

  public boolean swapOnExit() {
    return swapOnExit;
  }

  /** Help → About → Roll back: swap app and app.old, restart. */
  public void rollback() {
    try {
      markFailed(checker.running().version());
      DesktopInstaller.startSwap(
          layout, checker.running().version(), false, true, Platform.current().os());
      UpdateRecords.record(
          db, null, "desktop", checker.running().version(), "previous", "rolled back by the user");
      System.exit(0);
    } catch (java.io.IOException e) {
      throw new UpdateException("Couldn't start the rollback: " + e.getMessage(), e);
    }
  }
}
