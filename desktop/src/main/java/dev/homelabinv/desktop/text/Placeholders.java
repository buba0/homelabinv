package dev.homelabinv.desktop.text;

import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.HierarchyEvent;
import javax.swing.border.AbstractBorder;
import javax.swing.border.Border;
import javax.swing.border.CompoundBorder;
import javax.swing.text.JTextComponent;

/**
 * FIXES F-18b: Nimbus ignores the {@code JTextField.placeholderText} client property, so empty
 * fields gave no hint. Every text field that has the property gets a border that paints the hint in
 * the muted colour while the field is empty and not focused.
 */
public final class Placeholders {
  public static final String KEY = "JTextField.placeholderText";
  private static boolean installed;

  private Placeholders() {}

  public static synchronized void install() {
    if (installed) {
      return;
    }
    installed = true;
    Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            e -> {
              if (e instanceof HierarchyEvent he
                  && (he.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0
                  && he.getComponent() instanceof JTextComponent t
                  && t.isShowing()) {
                attach(t);
              }
            },
            AWTEvent.HIERARCHY_EVENT_MASK);
  }

  /** Adds the hint painter to one field (idempotent); also usable without {@link #install}. */
  public static void attach(JTextComponent t) {
    if (t.getClientProperty(KEY) == null || t.getBorder() instanceof Hinted) {
      return;
    }
    Border old = t.getBorder();
    t.setBorder(new Hinted(old));
    t.addFocusListener(
        new java.awt.event.FocusAdapter() {
          @Override
          public void focusGained(java.awt.event.FocusEvent e) {
            t.repaint();
          }

          @Override
          public void focusLost(java.awt.event.FocusEvent e) {
            t.repaint();
          }
        });
  }

  /** The original border plus the hint. */
  static final class Hinted extends CompoundBorder {
    private static final long serialVersionUID = 1L;

    Hinted(Border outside) {
      super(outside, new Hint());
    }
  }

  static final class Hint extends AbstractBorder {
    private static final long serialVersionUID = 1L;

    @Override
    public Insets getBorderInsets(Component c, Insets insets) {
      insets.set(0, 0, 0, 0);
      return insets;
    }

    @Override
    public void paintBorder(Component c, Graphics g, int x, int y, int w, int h) {
      if (!(c instanceof JTextComponent t) || t.getDocument().getLength() > 0 || t.isFocusOwner()) {
        return;
      }
      Object hint = t.getClientProperty(KEY);
      if (hint == null) {
        return;
      }
      Graphics2D g2 = (Graphics2D) g.create();
      try {
        g2.setRenderingHint(
            RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setFont(t.getFont());
        g2.setColor(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
        FontMetrics fm = g2.getFontMetrics();
        Insets in = t.getInsets();
        Insets margin = t.getMargin() == null ? new Insets(0, 0, 0, 0) : t.getMargin();
        int left = Math.max(in.left, x + margin.left);
        int textH = t.getHeight() - in.top - in.bottom;
        int baseline =
            t instanceof javax.swing.JTextField
                ? in.top + (textH - fm.getHeight()) / 2 + fm.getAscent()
                : in.top + fm.getAscent();
        g2.clipRect(in.left, in.top, t.getWidth() - in.left - in.right, textH);
        g2.drawString(hint.toString(), left, baseline);
      } finally {
        g2.dispose();
      }
    }
  }
}
