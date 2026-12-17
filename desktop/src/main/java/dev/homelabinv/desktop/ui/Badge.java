package dev.homelabinv.desktop.ui;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.JComponent;

/** A count pill (sidebar, tabs). Shown only when the count is above 0 (FIXES F-18a). */
public final class Badge extends JComponent {
  private static final long serialVersionUID = 1L;
  private int count;
  private final Color color;

  public Badge(Color color) {
    this.color = color;
    setFont(Ui.secondary().deriveFont(java.awt.Font.BOLD));
    setVisible(false);
  }

  public void setCount(int n) {
    count = n;
    setVisible(n > 0);
    setToolTipText(n > 0 ? String.valueOf(n) : null);
    revalidate();
    repaint();
  }

  public int count() {
    return count;
  }

  private String text() {
    return count > 99 ? "99+" : String.valueOf(count);
  }

  @Override
  public Dimension getPreferredSize() {
    FontMetrics fm = getFontMetrics(getFont());
    int h = fm.getHeight() + 2;
    return new Dimension(Math.max(h, fm.stringWidth(text()) + 12), h);
  }

  @Override
  protected void paintComponent(Graphics g) {
    Graphics2D g2 = (Graphics2D) g.create();
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g2.setFont(getFont());
    FontMetrics fm = g2.getFontMetrics();
    g2.setColor(color);
    g2.fillRoundRect(0, 0, getWidth(), getHeight(), getHeight(), getHeight());
    g2.setColor(Color.WHITE);
    String t = text();
    g2.drawString(
        t,
        (getWidth() - fm.stringWidth(t)) / 2,
        (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
    g2.dispose();
  }
}
