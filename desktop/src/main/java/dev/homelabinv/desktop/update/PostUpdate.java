package dev.homelabinv.desktop.update;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.DbStatusService;
import dev.homelabinv.core.update.DesktopInstaller;
import dev.homelabinv.core.update.InstallLayout;
import dev.homelabinv.core.update.UpdateRecords;
import dev.homelabinv.core.update.UpdateStatus;
import dev.homelabinv.desktop.components.MarkdownView;
import java.awt.Window;
import java.nio.file.Path;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import net.miginfocom.swing.MigLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What the app does when the swap script starts it (SPEC-UPDATE 4.4): {@code --post-update V}
 * reports "ok" once connected, {@code --verify-only} runs the start-up checks without a window,
 * {@code --update-failed V} explains a rollback.
 */
public final class PostUpdate {
  private static final Logger LOG = LoggerFactory.getLogger(PostUpdate.class);
  private static String postUpdate;
  private static String updateFailed;
  private static boolean verifyOnly;

  private PostUpdate() {}

  public static void parse(String[] args) {
    for (int i = 0; i < args.length; i++) {
      switch (args[i]) {
        case "--post-update" -> postUpdate = i + 1 < args.length ? args[i + 1] : null;
        case "--update-failed" -> updateFailed = i + 1 < args.length ? args[i + 1] : null;
        case "--verify-only" -> verifyOnly = true;
        default -> {}
      }
    }
  }

  public static boolean verifyOnly() {
    return verifyOnly;
  }

  /** Writes phase "ok" for the swap script (managed installs only). */
  public static void reportOk() {
    if (postUpdate == null) {
      return;
    }
    InstallLayout l = InstallLayout.detect();
    if (!l.managed()) {
      return;
    }
    try {
      UpdateStatus old =
          UpdateStatus.read(l.base())
              .orElse(new UpdateStatus("swapped", null, postUpdate, null, null, null));
      if (!"ok".equals(old.phase())) {
        new UpdateStatus("ok", old.from(), postUpdate, null, null, null).write(l.base());
      }
    } catch (RuntimeException e) {
      LOG.warn("couldn't write update-status.json: {}", e.getMessage());
    }
  }

  /**
   * {@code --verify-only}: load config, Swing classes, connect, check the schema; write ok and exit
   * 0. A database that's down is not the new version's fault, so it still counts as ok.
   */
  public static void runVerifyOnly(Path configPath) {
    try {
      Class.forName("javax.swing.plaf.nimbus.NimbusLookAndFeel");
      AppConfig cfg = AppConfig.load(configPath);
      if (cfg.get("db.user").isPresent()) {
        try (Database db = Database.open(cfg, PoolPurpose.DESKTOP)) {
          LOG.info("verify-only: {}", new DbStatusService(db).schemaState().describe());
        } catch (dev.homelabinv.core.error.HomelabInvException e) {
          LOG.info(
              "verify-only: database not reachable ({}), not the update's fault", e.getMessage());
        }
      }
      reportOk();
      System.exit(0);
    } catch (Throwable t) {
      LOG.error("verify-only failed", t);
      System.exit(1);
    }
  }

  /** After the main window shows: "Updated to …" once, or the rollback explanation. */
  public static void afterWindow(Window owner, Database db) {
    if (updateFailed != null) {
      DesktopUpdates.markFailed(updateFailed);
      InstallLayout l = InstallLayout.detect();
      String log = l.managed() ? DesktopInstaller.tail(l.log(), 50) : "";
      JTextArea a = new JTextArea(log, 14, 80);
      a.setEditable(false);
      JPanel p = new JPanel(new MigLayout("wrap 1", "[grow,fill]"));
      p.add(
          new JLabel(
              "Update to "
                  + updateFailed
                  + " failed and was undone. It won't be offered again until a newer version appears."));
      p.add(new JScrollPane(a));
      JOptionPane.showMessageDialog(owner, p, "Update failed", JOptionPane.WARNING_MESSAGE);
      UpdateRecords.record(db, null, "desktop", updateFailed, null, "rolled back");
      updateFailed = null;
    }
    if (postUpdate != null) {
      String v = postUpdate;
      postUpdate = null;
      UpdateRecords.record(db, null, "desktop", null, v, "ok");
      DesktopUpdates u = DesktopUpdates.get(db);
      var m = u.cache() == null ? null : safeManifest(u);
      Object[] options = {"What's new", "OK"};
      int c =
          JOptionPane.showOptionDialog(
              owner,
              "Updated to " + v + ".",
              "HomelabInv updated",
              JOptionPane.DEFAULT_OPTION,
              JOptionPane.INFORMATION_MESSAGE,
              null,
              options,
              options[1]);
      if (c == 0) {
        MarkdownView mv = new MarkdownView(t -> {});
        mv.setMarkdown(
            m == null || m.notesMarkdown() == null
                ? "No release notes available."
                : m.notesMarkdown());
        JScrollPane sp = new JScrollPane(mv);
        sp.setPreferredSize(new java.awt.Dimension(520, 300));
        JOptionPane.showMessageDialog(owner, sp, "What's new in " + v, JOptionPane.PLAIN_MESSAGE);
      }
    }
  }

  static dev.homelabinv.core.update.ReleaseManifest safeManifest(DesktopUpdates u) {
    try {
      return u.checker().manifest(u.checker().cache());
    } catch (RuntimeException e) {
      return null;
    }
  }
}
