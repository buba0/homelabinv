package dev.homelabinv.desktop.ui;

import dev.homelabinv.desktop.util.UiState;
import java.awt.Component;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.util.Arrays;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.UIManager;

/**
 * The design system's rules in one place (FIXES F-18a): spacing (4 / 8 / 12 / 16 / 24 / 32 px),
 * MigLayout constraints made from them, text styles that scale with the text-size setting, and
 * remembered window sizes. No screen invents its own numbers.
 */
public final class Ui {
  public static final int S4 = 4;
  public static final int S8 = 8;
  public static final int S12 = 12;
  public static final int S16 = 16;
  public static final int S24 = 24;
  public static final int S32 = 32;

  private Ui() {}

  // ------------------------------------------------------------------ layout

  /** Window and dialog edges: 16. */
  public static String dialogInsets() {
    return "insets " + S16;
  }

  /** A form: right-aligned labels, 8 between label and field, 8 between rows. */
  public static String formColumns() {
    return "[right]" + S8 + "[grow,fill]";
  }

  public static String formLayout() {
    return dialogInsets() + ", wrap 2, gapy " + S8 + ", hidemode 3";
  }

  /**
   * A pixel size given for the default text size (13 pt), scaled with the text-size setting (FIXES
   * F-18b pass 2): fixed widths, heights, row heights and window sizes use this, so nothing clips
   * at 20 pt and nothing floats at 11 pt. Returns {@code at13} unchanged at 13 pt.
   */
  public static int px(int at13) {
    return Math.round(at13 * bodySize() / 13f);
  }

  /** MigLayout fixed width, scaled: {@code w <px>!}. */
  public static String w(int at13) {
    return "w " + px(at13) + "!";
  }

  /**
   * MigLayout minimum width, scaled, that may grow with the window: {@code wmin <px>} (issue #7:
   * tables and lists use this instead of the fixed {@link #w}).
   */
  public static String minW(int at13) {
    return "wmin " + px(at13);
  }

  /** MigLayout minimum height, scaled, that may grow with the window: {@code hmin <px>}. */
  public static String minH(int at13) {
    return "hmin " + px(at13);
  }

  /** MigLayout fixed height, scaled: {@code h <px>!}. */
  public static String h(int at13) {
    return "h " + px(at13) + "!";
  }

  /**
   * A window or viewport size given for 13 pt: grows with larger text, but never shrinks below the
   * 13 pt size (small text gets more room, not a cramped window).
   */
  public static java.awt.Dimension size(int w13, int h13) {
    return new java.awt.Dimension(Math.max(w13, px(w13)), Math.max(h13, px(h13)));
  }

  /** Gap above a new section. */
  public static String sectionGap() {
    return "gaptop " + S24;
  }

  // ------------------------------------------------------------------ text

  /** The body size (13 pt by default), following the text-size setting. */
  public static float bodySize() {
    Font f = UIManager.getFont("defaultFont");
    return f == null ? 13f : f.getSize2D();
  }

  private static float scaled(float pt) {
    return pt * bodySize() / 13f;
  }

  public static Font body() {
    Font f = UIManager.getFont("defaultFont");
    return f != null ? f : new Font(Font.SANS_SERIF, Font.PLAIN, 13);
  }

  /** Screen title: 20 pt semibold (bold where the font has no semibold). */
  public static Font title() {
    return body().deriveFont(Font.BOLD, scaled(20));
  }

  /** Section heading: 15 pt bold. */
  public static Font heading() {
    return body().deriveFont(Font.BOLD, scaled(15));
  }

  /** Secondary text: 12 pt (grey: use {@link #secondaryLabel}). */
  public static Font secondary() {
    return body().deriveFont(Font.PLAIN, scaled(12));
  }

  private static String monoFamily;

  /** Monospace for tags, serials, IPs and MACs: DejaVu Sans Mono where installed. */
  public static Font mono() {
    if (monoFamily == null) {
      String[] fams =
          GraphicsEnvironment.isHeadless()
              ? new String[0]
              : GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
      monoFamily =
          Arrays.asList(fams).contains("DejaVu Sans Mono")
              ? "DejaVu Sans Mono"
              : Arrays.asList(fams).contains("Menlo")
                  ? "Menlo"
                  : Arrays.asList(fams).contains("Consolas") ? "Consolas" : Font.MONOSPACED;
    }
    return new Font(monoFamily, Font.PLAIN, Math.round(bodySize()));
  }

  public static JLabel titleLabel(String text) {
    JLabel l = new JLabel(text);
    l.setFont(title());
    return l;
  }

  public static JLabel headingLabel(String text) {
    JLabel l = new JLabel(text);
    l.setFont(heading());
    return l;
  }

  public static JLabel secondaryLabel(String text) {
    JLabel l = new JLabel(text);
    l.setFont(secondary());
    l.setForeground(Tokens.MUTED_TEXT.color());
    return l;
  }

  /** Sets the accessible name and tooltip of an icon-only button (accessibility rule). */
  public static <T extends JComponent> T named(T c, String name) {
    c.setToolTipText(name);
    c.getAccessibleContext().setAccessibleName(name);
    return c;
  }

  // ------------------------------------------------------------------ windows

  /**
   * Restores the window's size and position from ui-state.json (key {@code win.<key>.*}) and saves
   * them when it moves or resizes. The window stays within the screen and at least {@code min}
   * (given at 13 pt and scaled with the text size).
   */
  public static void rememberBounds(Window w, String key, int minW13, int minH13) {
    int minW = size(minW13, minH13).width;
    int minH = size(minW13, minH13).height;
    w.setMinimumSize(new java.awt.Dimension(minW, minH));
    int x = UiState.getInt("win." + key + ".x", Integer.MIN_VALUE);
    int y = UiState.getInt("win." + key + ".y", Integer.MIN_VALUE);
    int width = UiState.getInt("win." + key + ".w", -1);
    int height = UiState.getInt("win." + key + ".h", -1);
    if (width > 0 && height > 0) {
      w.setSize(Math.max(minW, width), Math.max(minH, height));
    }
    if (x != Integer.MIN_VALUE && y != Integer.MIN_VALUE) {
      w.setLocation(x, y);
    }
    keepOnScreen(w);
    w.addComponentListener(
        new ComponentAdapter() {
          @Override
          public void componentResized(ComponentEvent e) {
            save();
          }

          @Override
          public void componentMoved(ComponentEvent e) {
            save();
          }

          void save() {
            if (!w.isShowing()) {
              return;
            }
            UiState.putInt("win." + key + ".x", w.getX());
            UiState.putInt("win." + key + ".y", w.getY());
            UiState.putInt("win." + key + ".w", w.getWidth());
            UiState.putInt("win." + key + ".h", w.getHeight());
          }
        });
  }

  /** Never larger than the screen, never off it. */
  public static void keepOnScreen(Window w) {
    Rectangle s =
        w.getGraphicsConfiguration() == null
            ? new Rectangle(0, 0, 1280, 800)
            : w.getGraphicsConfiguration().getBounds();
    int width = Math.min(w.getWidth(), s.width);
    int height = Math.min(w.getHeight(), s.height - 40);
    w.setSize(width, height);
    int x = Math.max(s.x, Math.min(w.getX(), s.x + s.width - width));
    int y = Math.max(s.y, Math.min(w.getY(), s.y + s.height - height));
    w.setLocation(x, y);
  }

  /** Centres {@code w} on its parent (dialogs), then keeps it on screen. */
  public static void centre(Window w, Component parent) {
    w.setLocationRelativeTo(parent);
    keepOnScreen(w);
  }
}
