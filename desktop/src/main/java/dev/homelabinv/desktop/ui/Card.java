package dev.homelabinv.desktop.ui;

import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LayoutManager;
import java.awt.RenderingHints;
import javax.swing.BorderFactory;
import javax.swing.JPanel;
import net.miginfocom.swing.MigLayout;

/** A rounded surface with a hairline border and 16 px padding (FIXES F-18a). */
public final class Card extends JPanel {
  private static final long serialVersionUID = 1L;

  public Card() {
    this(new MigLayout("insets " + Ui.S16 + ", wrap 1", "[grow,fill]"));
  }

  public Card(LayoutManager layout) {
    super(layout);
    setOpaque(false);
    setBorder(BorderFactory.createEmptyBorder(1, 1, 1, 1));
  }

  @Override
  protected void paintComponent(Graphics g) {
    Graphics2D g2 = (Graphics2D) g.create();
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g2.setColor(Tokens.SURFACE.color());
    g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);
    g2.setColor(Tokens.BORDER.color());
    g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);
    g2.dispose();
    super.paintComponent(g);
  }
}
