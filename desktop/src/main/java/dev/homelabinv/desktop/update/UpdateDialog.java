package dev.homelabinv.desktop.update;

import dev.homelabinv.core.update.InstallLayout;
import dev.homelabinv.core.update.ReleaseManifest;
import dev.homelabinv.desktop.components.MarkdownView;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Desktop;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.net.URI;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import net.miginfocom.swing.MigLayout;

/** The Update dialog (SPEC-UPDATE 4.1) and the manual route for unmanaged installs (4.5). */
public final class UpdateDialog {
  private UpdateDialog() {}

  public static void open(Window owner, DesktopUpdates u) {
    var o = u.offer();
    ReleaseManifest m = o.manifest();
    if (m == null) {
      checkNow(owner, u);
      return;
    }
    JDialog d = new JDialog(owner, "Update HomelabInv", JDialog.ModalityType.APPLICATION_MODAL);
    JPanel p =
        new JPanel(new MigLayout("insets 12, wrap 1, fillx", "[grow,fill]", "[][][grow,fill][][]"));
    p.add(
        new JLabel(
            "<html><b style='font-size:120%'>"
                + u.checker().running().version()
                + " → "
                + m.version()
                + "</b>"
                + (m.critical()
                    ? " &nbsp;<span style='color:#dc2626'><b>critical fix</b></span>"
                    : "")
                + "</html>"));
    p.add(
        new JLabel(
            "Released "
                + (m.releasedAt() == null ? "?" : m.releasedAt().toString().substring(0, 10))
                + (o.asset() == null
                    ? ""
                    : " · download " + (o.asset().size() / 1024 / 1024 + 1) + " MB")
                + (m.schemaVersion() > u.checker().running().schemaVersion()
                    ? " · changes the database (schema "
                        + u.checker().running().schemaVersion()
                        + " → "
                        + m.schemaVersion()
                        + ")"
                    : "")));
    MarkdownView notes = new MarkdownView(tag -> {});
    notes.setMarkdown(m.notesMarkdown() == null ? "" : m.notesMarkdown());
    JScrollPane sp = new JScrollPane(notes);
    sp.setPreferredSize(new java.awt.Dimension(560, 260));
    p.add(sp);
    JProgressBar bar = new JProgressBar(0, 100);
    JLabel status = new JLabel(" ");
    p.add(bar);
    p.add(status);
    JPanel buttons = new JPanel(new MigLayout("insets 0", "[]push[][][]"));
    p.add(buttons);
    InstallLayout l = u.layout();
    if (!o.available() && o.tooOld()) {
      status.setText(o.reason());
      JButton page = new JButton("Open the release page");
      page.addActionListener(e -> browse(owner, o.releaseUrl()));
      buttons.add(page, "skip 1");
    } else if (!l.managed()) {
      manual(buttons, status, owner, u, l, m, o.releaseUrl());
    } else {
      JButton update = new JButton("Update and restart");
      update.setName("updateAndRestart");
      JButton closing = new JButton("When I close the app");
      JButton later = new JButton("Later");
      JButton skip = new JButton("Skip this version");
      skip.setEnabled(!m.critical());
      buttons.add(skip);
      buttons.add(later);
      buttons.add(closing);
      buttons.add(update);
      Runnable refresh =
          () -> {
            bar.setVisible(u.phase() == DesktopUpdates.Phase.DOWNLOADING);
            bar.setValue(u.percent());
            closing.setVisible(u.phase() == DesktopUpdates.Phase.READY && !u.swapOnExit());
            switch (u.phase()) {
              case DOWNLOADING -> {
                status.setText("Downloading in the background… you can keep working.");
                update.setText("Cancel download");
              }
              case READY -> {
                status.setText("HomelabInv " + m.version() + " is ready.");
                update.setText("Restart now");
              }
              case FAILED -> {
                status.setText("<html><span style='color:#dc2626'>" + u.error() + "</span></html>");
                update.setText("Try again");
              }
              default -> {
                status.setText(" ");
                update.setText("Update and restart");
              }
            }
          };
      u.onChange(refresh);
      refresh.run();
      update.addActionListener(
          e -> {
            switch (u.phase()) {
              case DOWNLOADING -> u.cancelDownload();
              case READY -> {
                String block = DesktopUpdates.blocker();
                if (block != null) {
                  JOptionPane.showMessageDialog(d, block);
                  return;
                }
                try {
                  u.restartNow();
                } catch (RuntimeException ex) {
                  ErrorDialog.show(d, ex);
                }
              }
              default -> u.startDownload();
            }
          });
      closing.addActionListener(
          e -> {
            u.swapWhenClosing();
            d.dispose();
          });
      later.addActionListener(
          e -> {
            u.later();
            d.dispose();
          });
      skip.addActionListener(
          e -> {
            u.skip(m.version());
            d.dispose();
          });
    }
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
  }

  static void manual(
      JPanel buttons,
      JLabel status,
      Window owner,
      DesktopUpdates u,
      InstallLayout l,
      ReleaseManifest m,
      String releaseUrl) {
    switch (l.kind()) {
      case DEB -> {
        String cmd = "sudo apt install ~/Downloads/homelabinv_" + m.version() + "_amd64.deb";
        status.setText(
            "<html>This install (.deb in /opt) is updated by the package manager. Download the new"
                + " .deb from the release page, then run:<br><code>"
                + cmd
                + "</code><br>Switch to the tar.gz"
                + " install (README) for one-click updates.</html>");
        JButton copy = new JButton("Copy command");
        copy.addActionListener(
            e ->
                Toolkit.getDefaultToolkit()
                    .getSystemClipboard()
                    .setContents(new StringSelection(cmd), null));
        buttons.add(copy, "skip 1");
      }
      case MSI ->
          status.setText(
              "<html>This install (MSI) is updated by running the new MSI from the release page."
                  + " Switch to the zip install (README) for one-click updates.</html>");
      case DMG ->
          status.setText(
              "<html>Download the .dmg from the release page and drag HomelabInv to"
                  + " Applications to replace the old version.</html>");
      default ->
          status.setText("Running from a jar: download the new version from the release page.");
    }
    JButton page = new JButton("Open the release page");
    page.addActionListener(e -> browse(owner, releaseUrl));
    buttons.add(page);
  }

  static void browse(Window owner, String url) {
    try {
      if (url != null && Desktop.isDesktopSupported()) {
        Desktop.getDesktop().browse(URI.create(url));
      }
    } catch (Exception e) {
      JOptionPane.showMessageDialog(owner, url);
    }
  }

  /** Help → Check for updates: asks GitHub now and says what happened. */
  public static void checkNow(Window owner, DesktopUpdates u) {
    if (u.checker().running().isDev()) {
      JOptionPane.showMessageDialog(
          owner,
          "This is a development build ("
              + u.checker().running().version()
              + "); it doesn't update itself.");
      return;
    }
    new javax.swing.SwingWorker<dev.homelabinv.core.update.UpdateChecker.Cache, Void>() {
      @Override
      protected dev.homelabinv.core.update.UpdateChecker.Cache doInBackground() {
        return u.checker().check(true, DesktopUpdates.channelOverride());
      }

      @Override
      protected void done() {
        try {
          var c = get();
          u.checkInBackground(false);
          var o = u.checker().offer(c, DesktopUpdates.skipped());
          if (o.available()) {
            open(owner, u);
          } else {
            String msg =
                c.error() != null
                    ? (c.rateLimitReset() != null
                        ? "GitHub rate limit reached, next check at "
                            + java.time.LocalTime.ofInstant(
                                    c.rateLimitReset(), java.time.ZoneId.systemDefault())
                                .withNano(0)
                        : "Couldn't check: " + c.error())
                    : "HomelabInv " + u.checker().running().version() + " is up to date.";
            JOptionPane.showMessageDialog(
                owner, msg, "Check for updates", JOptionPane.INFORMATION_MESSAGE);
          }
        } catch (Exception e) {
          ErrorDialog.show(owner, e);
        }
      }
    }.execute();
  }
}
