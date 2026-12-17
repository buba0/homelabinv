package dev.homelabinv.desktop.theme;

import java.awt.Color;
import java.awt.Font;
import java.util.Locale;
import java.util.Map;
import javax.swing.UIDefaults;
import javax.swing.UIManager;

/** Nimbus colours and font size (SPEC 12.1). Call after setting Nimbus, before any window. */
public final class NimbusTheme {
  /** "Nimbus Light" (stock) or "Nimbus Dark". {@link LiveTheme} switches it while running. */
  public enum Theme {
    LIGHT,
    DARK;

    public static Theme parse(String s) {
      return "dark".equalsIgnoreCase(s == null ? "" : s.trim()) ? DARK : LIGHT;
    }
  }

  private static final Map<String, String> DARK_KEYS =
      Map.of(
          "control", "#3c3f41",
          "info", "#2b2b2b",
          "nimbusBase", "#18202a",
          "nimbusBlueGrey", "#3c3f41",
          "nimbusLightBackground", "#2b2b2b",
          "nimbusFocus", "#4a88c7",
          "nimbusSelectionBackground", "#2f65ca",
          "nimbusSelectedText", "#ffffff",
          "text", "#e6e6e6",
          "nimbusDisabledText", "#8a8a8a");

  private NimbusTheme() {}

  public static void apply(Theme theme, int fontSize) {
    int size = Math.max(11, Math.min(40, fontSize));
    if (theme == Theme.DARK) {
      DARK_KEYS.forEach((k, hex) -> UIManager.put(k, Color.decode(hex)));
    } else {
      DARK_KEYS.keySet().forEach(k -> UIManager.put(k, null)); // back to stock Nimbus
    }
    UIDefaults d = UIManager.getLookAndFeelDefaults();
    if (theme == Theme.DARK) {
      lightenDarkText(d);
    }
    d.put("defaultFont", new Font(Font.SANS_SERIF, Font.PLAIN, size));
    d.put("Table.rowHeight", Math.round(size * 1.8f));
  }

  /**
   * Nimbus derives menu text (menu bar, menus, menu items) from a dark base colour even when "text"
   * is light, which leaves near-black text on the dark grey bar. Every enabled text colour that is
   * still dark becomes the light text colour. Hover and selected states are left alone.
   */
  static void lightenDarkText(UIDefaults d) {
    Color text = Color.decode(DARK_KEYS.get("text"));
    java.util.List<Object> keys = new java.util.ArrayList<>(d.keySet());
    for (Object k : keys) {
      String key = String.valueOf(k);
      if (!(key.endsWith("textForeground") || key.endsWith(".foreground"))
          || key.contains("Disabled")
          || key.contains("Selected")
          || key.contains("MouseOver")
          || key.contains("Pressed")
          || key.startsWith("ToolBarSeparator")) {
        continue;
      }
      if (d.get(k) instanceof Color c && luminance(c) < 0.25) {
        d.put(k, text);
      }
    }
    // Nimbus draws selected text in nimbusLightBackground: white in light, near-black in dark,
    // which left the highlighted row of every list, table and suggestion list unreadable
    Color white = Color.WHITE;
    for (Object k : keys) {
      String key = String.valueOf(k);
      if (key.contains("Selected")
          && !key.contains("Disabled")
          && (key.endsWith("textForeground") || key.endsWith(".foreground"))
          && d.get(k) instanceof Color c
          && luminance(c) < 0.25) {
        d.put(k, white);
      }
    }
    d.put("List.selectionForeground", white);
    d.put("Table.selectionForeground", white);
    d.put("Tree.selectionForeground", white);
    d.put("menu", Color.decode("#3c3f41"));
    // Nimbus paints the menu bar and drop-down menus light grey; paint them flat and dark
    d.put("MenuBar[Enabled].backgroundPainter", flat("#313335", "#45484a", false));
    d.put("MenuBar:Menu[Selected].backgroundPainter", flat("#2f65ca", null, false));
    d.put("PopupMenu[Enabled].backgroundPainter", flat("#313335", "#5a5d60", true));
    d.put("PopupMenu[Disabled].backgroundPainter", flat("#313335", "#5a5d60", true));
    d.put("PopupMenuSeparator[Enabled].backgroundPainter", separator("#5a5d60"));
    d.put("MenuItem:MenuItemAccelerator[Enabled].textForeground", Color.decode("#adb4bf"));
  }

  /** A painter that fills with {@code fill}, with a bottom line or a full border. */
  static javax.swing.Painter<javax.swing.JComponent> flat(String fill, String line, boolean box) {
    Color f = Color.decode(fill);
    Color l = line == null ? null : Color.decode(line);
    return (g, c, w, h) -> {
      g.setColor(f);
      g.fillRect(0, 0, w, h);
      if (l != null) {
        g.setColor(l);
        if (box) {
          g.drawRect(0, 0, w - 1, h - 1);
        } else {
          g.drawLine(0, h - 1, w, h - 1);
        }
      }
    };
  }

  static javax.swing.Painter<javax.swing.JComponent> separator(String line) {
    Color l = Color.decode(line);
    return (g, c, w, h) -> {
      g.setColor(l);
      g.drawLine(4, h / 2, w - 4, h / 2);
    };
  }

  static double luminance(Color c) {
    return (0.2126 * c.getRed() + 0.7152 * c.getGreen() + 0.0722 * c.getBlue()) / 255.0;
  }

  /** Name of the active look and feel, e.g. for the About box and the GUI smoke test. */
  public static String activeLookAndFeel() {
    return UIManager.getLookAndFeel().getName().toLowerCase(Locale.ROOT).contains("nimbus")
        ? "Nimbus"
        : UIManager.getLookAndFeel().getName();
  }
}
