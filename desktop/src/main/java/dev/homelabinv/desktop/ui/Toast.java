package dev.homelabinv.desktop.ui;

import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Window;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import net.miginfocom.swing.MigLayout;

/**
 * A short confirmation at the bottom right of the window, e.g. "Moved 3 items · Undo" (FIXES
 * F-18a). It disappears after 4 seconds, does not take focus, and keeps the last text for the
 * tests.
 */
public final class Toast {
  private static volatile String last;

  private Toast() {}

  /** The text of the last toast shown (tests). */
  public static String last() {
    return last;
  }

  public static void show(Window owner, String message) {
    show(owner, message, null, null);
  }

  /** Shows the toast; {@code actionLabel} (e.g. "Undo") runs {@code action} and closes it. */
  public static void show(Window owner, String message, String actionLabel, Runnable action) {
    java.util.Map<String, Runnable> actions = new java.util.LinkedHashMap<>();
    if (actionLabel != null && action != null) {
      actions.put(actionLabel, action);
    }
    show(owner, message, actions, 4000);
  }

  /**
   * Shows the toast with several actions (e.g. "Open", "Undo" after a fill, PENDING-LABELS 5.3) for
   * {@code millis}; each button runs its action and closes the toast.
   */
  public static void show(
      Window owner, String message, java.util.Map<String, Runnable> actions, int millis) {
    last = message;
    if (owner == null || !owner.isShowing() || java.awt.GraphicsEnvironment.isHeadless()) {
      return;
    }
    JWindow w = new JWindow(owner);
    w.setFocusableWindowState(false);
    w.setName("toast");
    JPanel p =
        new JPanel(new MigLayout("insets " + Ui.S8 + " " + Ui.S16 + ", gap " + Ui.S12)) {
          private static final long serialVersionUID = 1L;

          @Override
          protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(Tokens.TEXT.color());
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
            g2.dispose();
          }
        };
    p.setOpaque(false);
    JLabel l = new JLabel(message);
    l.setForeground(Tokens.SURFACE.color());
    p.add(l);
    Timer t = new Timer(millis, e -> w.dispose());
    t.setRepeats(false);
    actions.forEach(
        (actionLabel, action) -> {
          JButton b = new JButton(actionLabel);
          b.setName("toast." + actionLabel);
          b.setFocusable(false);
          b.addActionListener(
              e -> {
                t.stop();
                w.dispose();
                action.run();
              });
          p.add(b);
        });
    w.setBackground(new java.awt.Color(0, 0, 0, 0));
    w.setContentPane(p);
    w.pack();
    Point o = owner.getLocationOnScreen();
    w.setLocation(
        o.x + owner.getWidth() - w.getWidth() - Ui.S24,
        o.y + owner.getHeight() - w.getHeight() - Ui.S32);
    SwingUtilities.invokeLater(() -> w.setVisible(true));
    t.start();
  }
}
