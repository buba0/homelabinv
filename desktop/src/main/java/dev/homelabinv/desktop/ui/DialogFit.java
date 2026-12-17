package dev.homelabinv.desktop.ui;

import java.awt.AWTEvent;
import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.WindowEvent;
import javax.swing.JDialog;
import javax.swing.JFrame;

/**
 * Dialogs open big enough for their content, so nobody scrolls just to reach the buttons. A dialog
 * smaller than its preferred size (a fixed default, a remembered size, a height cap) grows to it
 * when it opens, up to the usable screen area. Dialogs never shrink here.
 */
public final class DialogFit {
  private DialogFit() {}

  /** Applies {@link #fit} to every dialog and secondary frame when it opens. */
  public static void install() {
    Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            e -> {
              if (e.getID() == WindowEvent.WINDOW_OPENED
                  && e.getSource() instanceof Window w
                  && (w instanceof JDialog
                      || (w instanceof JFrame && !"mainFrame".equals(w.getName())))) {
                fit(w);
              }
            },
            AWTEvent.WINDOW_EVENT_MASK);
  }

  /** The usable screen area (without task bars and docks) of {@code w}'s screen. */
  public static Rectangle workArea(Window w) {
    GraphicsConfiguration gc = w.getGraphicsConfiguration();
    if (gc == null) {
      return new Rectangle(0, 0, 1280, 800);
    }
    Rectangle s = gc.getBounds();
    Insets in = Toolkit.getDefaultToolkit().getScreenInsets(gc);
    return new Rectangle(
        s.x + in.left, s.y + in.top, s.width - in.left - in.right, s.height - in.top - in.bottom);
  }

  /** Grows {@code w} to its preferred size, within the work area, and keeps it on screen. */
  public static void fit(Window w) {
    if (w instanceof JDialog d && !d.isResizable()) {
      return; // fixed-size dialogs (message boxes) size themselves
    }
    Dimension pref = w.getPreferredSize();
    Rectangle area = workArea(w);
    int width = Math.min(Math.max(w.getWidth(), pref.width), area.width);
    int height = Math.min(Math.max(w.getHeight(), pref.height), area.height);
    if (width == w.getWidth() && height == w.getHeight()) {
      return;
    }
    int x = w.getX() - (width - w.getWidth()) / 2; // grow around the centre
    int y = w.getY() - (height - w.getHeight()) / 2;
    x = Math.max(area.x, Math.min(x, area.x + area.width - width));
    y = Math.max(area.y, Math.min(y, area.y + area.height - height));
    w.setBounds(x, y, width, height);
    w.validate();
  }
}
