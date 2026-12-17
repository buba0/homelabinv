package dev.homelabinv.desktop.theme;

import dev.homelabinv.core.domain.Status;
import java.awt.Color;
import java.awt.Component;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.table.TableCellRenderer;

/**
 * The shared status chip (SPEC 12.1, FIXES F-16): a dot in the status colour and the readable name
 * on a light tint of it. Also usable as a plain component for header strips.
 */
public final class StatusChipRenderer extends JComponent implements TableCellRenderer {
  private Status status;
  private boolean selected;
  private Color selBg;

  public StatusChipRenderer() {
    setOpaque(false);
  }

  public static Color colour(Status s) {
    return Color.decode(s.hex());
  }

  /** Black or white, whichever reads better on {@code bg} (WCAG relative luminance). */
  public static Color textOn(Color bg) {
    double l = 0.2126 * lin(bg.getRed()) + 0.7152 * lin(bg.getGreen()) + 0.0722 * lin(bg.getBlue());
    return l > 0.36 ? Color.BLACK : Color.WHITE;
  }

  private static double lin(int c) {
    double v = c / 255.0;
    return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
  }

  public void setStatus(Status s) {
    this.status = s;
    setToolTipText(null);
    repaint();
  }

  @Override
  public Component getTableCellRendererComponent(
      JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
    status = value instanceof Status s ? s : null;
    selected = isSelected;
    selBg = table.getSelectionBackground();
    return this;
  }

  @Override
  public java.awt.Dimension getPreferredSize() {
    FontMetrics fm =
        getFontMetrics(
            getFont() == null
                ? new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.PLAIN, 12)
                : getFont());
    String t = status == null ? "In stock" : dev.homelabinv.core.i18n.Labels.of(status);
    return new java.awt.Dimension(fm.stringWidth(t) + 26, fm.getHeight() + 6);
  }

  /** {@code a} mixed with {@code b}: share = how much of {@code b}. */
  static Color mix(Color a, Color b, double share) {
    return new Color(
        (int) Math.round(a.getRed() * (1 - share) + b.getRed() * share),
        (int) Math.round(a.getGreen() * (1 - share) + b.getGreen() * share),
        (int) Math.round(a.getBlue() * (1 - share) + b.getBlue() * share));
  }

  static boolean dark() {
    Color bg = javax.swing.UIManager.getColor("nimbusLightBackground");
    return bg != null && (bg.getRed() + bg.getGreen() + bg.getBlue()) / 3 < 110;
  }

  @Override
  protected void paintComponent(Graphics g) {
    Graphics2D g2 = (Graphics2D) g.create();
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g2.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    if (selected && selBg != null) {
      g2.setColor(selBg);
      g2.fillRect(0, 0, getWidth(), getHeight());
    }
    if (status != null) {
      // FIXES F-16: a small coloured dot + the name, on a light tint, darker text, 11.5 pt
      java.awt.Font base = getFont() == null ? g2.getFont() : getFont();
      g2.setFont(base.deriveFont(base.getSize2D() * 11.5f / 13f));
      FontMetrics fm = g2.getFontMetrics();
      String t = dev.homelabinv.core.i18n.Labels.of(status);
      int dot = Math.max(6, fm.getAscent() / 2);
      int w = Math.min(getWidth() - 4, fm.stringWidth(t) + dot + 18);
      int h = Math.min(getHeight() - 4, fm.getHeight() + 2);
      int y = (getHeight() - h) / 2;
      Color c = colour(status);
      boolean dark = dark();
      g2.setColor(mix(c, dark ? new Color(0x2b2b2b) : Color.WHITE, dark ? 0.70 : 0.85));
      g2.fillRoundRect(2, y, w, h, 8, 8);
      g2.setColor(c);
      g2.fillOval(9, y + (h - dot) / 2, dot, dot);
      g2.setColor(mix(c, dark ? Color.WHITE : Color.BLACK, dark ? 0.55 : 0.45));
      g2.drawString(t, 9 + dot + 6, y + (h - fm.getHeight()) / 2 + fm.getAscent());
    }
    g2.dispose();
  }
}
