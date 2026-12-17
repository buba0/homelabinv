package dev.homelabinv.desktop.update;

import dev.homelabinv.desktop.frame.MainFrame;
import java.awt.Color;
import java.awt.Cursor;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;

/** Status bar badge: "Update 1.4.2" (red when critical), download progress, "Restart to update". */
public final class UpdateBadge {
  private UpdateBadge() {}

  public static JComponent create(MainFrame f) {
    DesktopUpdates u = DesktopUpdates.get(f.ctx().db());
    JLabel l = new JLabel();
    l.setName("updateBadge");
    l.setOpaque(true);
    l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    l.setBorder(javax.swing.BorderFactory.createEmptyBorder(1, 6, 1, 6));
    Runnable paint =
        () -> {
          var o = u.offer();
          boolean critical = o.manifest() != null && o.manifest().critical();
          boolean show =
              switch (u.phase()) {
                case NONE -> false;
                case AVAILABLE, FAILED -> !u.snoozed() || critical;
                case DOWNLOADING, READY -> true;
              };
          l.setVisible(show);
          if (!show) {
            return;
          }
          String v = o.manifest() == null ? "" : o.manifest().version();
          l.setText(
              switch (u.phase()) {
                case DOWNLOADING -> "Downloading " + v + " " + u.percent() + "%";
                case READY ->
                    u.swapOnExit()
                        ? v + " installs when you close the app"
                        : "Restart to update to " + v;
                case FAILED -> "Update " + v + " failed";
                default -> "Update " + v;
              });
          l.setBackground(
              critical || u.phase() == DesktopUpdates.Phase.FAILED
                  ? new Color(0xdc2626)
                  : new Color(0x16a34a));
          l.setForeground(Color.WHITE);
          l.setToolTipText(critical ? "Security or data-loss fix" : "Click for details");
        };
    u.onChange(paint);
    paint.run();
    l.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            UpdateDialog.open(SwingUtilities.getWindowAncestor(l), u);
          }
        });
    return l;
  }
}
