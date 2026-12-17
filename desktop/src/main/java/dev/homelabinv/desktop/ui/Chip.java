package dev.homelabinv.desktop.ui;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.JComponent;

/**
 * A small rounded label: a coloured dot and text on a light tint of the colour (FIXES F-18a, the
 * same look as status chips). Used for conditions, tags, link chips.
 */
public final class Chip extends JComponent {
  private static final long serialVersionUID = 1L;
  private String text;
  private Color color;

  public Chip(String text, Color color) {
    this.text = text;
    this.color = color;
    setFont(Ui.secondary());
    setToolTipText(text);
  }

  public void set(String text, Color color) {
    this.text = text;
    this.color = color;
    setToolTipText(text);
    revalidate();
    repaint();
  }

  public String text() {
    return text;
  }

  @Override
  public Dimension getPreferredSize() {
    FontMetrics fm = getFontMetrics(getFont());
    return new Dimension(fm.stringWidth(text == null ? "" : text) + 26, fm.getHeight() + 6);
  }

  static Color mix(Color a, Color b, double share) {
    return new Color(
        (int) Math.round(a.getRed() * (1 - share) + b.getRed() * share),
        (int) Math.round(a.getGreen() * (1 - share) + b.getGreen() * share),
        (int) Math.round(a.getBlue() * (1 - share) + b.getBlue() * share));
  }

  @Override
  protected void paintComponent(Graphics g) {
    if (text == null) {
      return;
    }
    Graphics2D g2 = (Graphics2D) g.create();
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g2.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    g2.setFont(getFont());
    FontMetrics fm = g2.getFontMetrics();
    boolean dark = Tokens.dark();
    int h = Math.min(getHeight(), fm.getHeight() + 4);
    int y = (getHeight() - h) / 2;
    int dot = Math.max(6, fm.getAscent() / 2);
    int w = Math.min(getWidth(), fm.stringWidth(text) + dot + 18);
    g2.setColor(mix(color, Tokens.SURFACE.color(), dark ? 0.70 : 0.85));
    g2.fillRoundRect(0, y, w, h, 8, 8);
    g2.setColor(color);
    g2.fillOval(7, y + (h - dot) / 2, dot, dot);
    g2.setColor(mix(color, dark ? Color.WHITE : Color.BLACK, dark ? 0.55 : 0.45));
    g2.drawString(text, 7 + dot + 6, y + (h - fm.getHeight()) / 2 + fm.getAscent());
    g2.dispose();
  }
}
