package dev.homelabinv.desktop.theme;

import dev.homelabinv.desktop.ui.Tokens;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.border.Border;
import javax.swing.border.CompoundBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.MatteBorder;
import javax.swing.plaf.UIResource;

/**
 * Switches theme, text size and UI scale in the running app (no restart). Nimbus is installed again
 * with the new colours, and every open window is updated. Colours that code set from {@link Tokens}
 * (links, errors, hints, borders) are swapped to the other theme's value.
 */
public final class LiveTheme {
  private LiveTheme() {}

  /** The text size Nimbus gets: the text-size setting times the UI scale. */
  public static int effectiveSize(int fontSize, String scale) {
    double s;
    try {
      s = Double.parseDouble(scale == null ? "1.0" : scale.trim());
    } catch (NumberFormatException e) {
      s = 1.0;
    }
    s = Math.max(1.0, Math.min(2.0, s));
    return (int) Math.round(Math.max(11, Math.min(20, fontSize)) * s);
  }

  /** Applies {@code theme} at {@code size} (already scaled) to every open window. On the EDT. */
  public static void apply(NimbusTheme.Theme theme, int size) {
    boolean wasDark = Tokens.dark();
    dev.homelabinv.desktop.menu.MacIntegration.installLookAndFeel();
    NimbusTheme.apply(theme, size);
    dev.homelabinv.desktop.text.MacKeyBindings.install();
    boolean nowDark = Tokens.dark();
    for (Window w : Window.getWindows()) {
      if (wasDark != nowDark) {
        remap(w, wasDark);
      }
      SwingUtilities.updateComponentTreeUI(w);
      w.invalidate();
      w.validate();
      w.repaint();
    }
  }

  /** Swaps token colours of the old theme for the new theme's in {@code c} and its children. */
  static void remap(Component c, boolean fromDark) {
    if (c instanceof JComponent j) {
      Color fg = j.isForegroundSet() ? j.getForeground() : null;
      if (fg != null && !(fg instanceof UIResource)) {
        Color n = swap(fg, fromDark);
        if (n != null) {
          j.setForeground(n);
        }
      }
      Color bg = j.isBackgroundSet() ? j.getBackground() : null;
      if (bg != null && !(bg instanceof UIResource)) {
        Color n = swap(bg, fromDark);
        if (n != null) {
          j.setBackground(n);
        }
      }
      Border b = j.getBorder();
      if (b != null && !(b instanceof UIResource)) {
        Border nb = swap(b, fromDark);
        if (nb != b) {
          j.setBorder(nb);
        }
      }
    }
    if (c instanceof Container k) {
      for (Component child : k.getComponents()) {
        remap(child, fromDark);
      }
    }
    if (c instanceof Window w) {
      for (Window o : w.getOwnedWindows()) {
        remap(o, fromDark);
      }
    }
  }

  static Color swap(Color c, boolean fromDark) {
    for (Tokens t : Tokens.values()) {
      Color from = fromDark ? t.darkColor() : t.light();
      if (from.getRGB() == c.getRGB()) {
        return fromDark ? t.light() : t.darkColor();
      }
    }
    return null;
  }

  static Border swap(Border b, boolean fromDark) {
    if (b instanceof CompoundBorder cb) {
      Border o = swap(cb.getOutsideBorder(), fromDark);
      Border i = swap(cb.getInsideBorder(), fromDark);
      return o == cb.getOutsideBorder() && i == cb.getInsideBorder()
          ? b
          : BorderFactoryHolder.compound(o, i);
    }
    if (b instanceof MatteBorder mb && mb.getMatteColor() != null) {
      Color n = swap(mb.getMatteColor(), fromDark);
      if (n != null) {
        java.awt.Insets in = mb.getBorderInsets();
        return new MatteBorder(in.top, in.left, in.bottom, in.right, n);
      }
      return b;
    }
    if (b != null && b.getClass() == LineBorder.class) {
      LineBorder lb = (LineBorder) b;
      Color n = swap(lb.getLineColor(), fromDark);
      if (n != null) {
        return new LineBorder(n, lb.getThickness(), lb.getRoundedCorners());
      }
    }
    return b;
  }

  private static final class BorderFactoryHolder {
    static Border compound(Border o, Border i) {
      return new CompoundBorder(o, i);
    }
  }
}
