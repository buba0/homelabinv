package dev.homelabinv.desktop.ui;

import dev.homelabinv.desktop.text.ValueArea;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import net.miginfocom.swing.MigLayout;

/** An info, warning or error bar inside a screen or dialog (FIXES F-18a). Text is selectable. */
public final class InlineMessage extends JPanel {
  private static final long serialVersionUID = 1L;

  /** How serious it is. */
  public enum Kind {
    INFO,
    SUCCESS,
    WARNING,
    ERROR
  }

  private final Kind kind;
  private final ValueArea text = new ValueArea("");
  private final JLabel icon = new JLabel();

  public InlineMessage(Kind kind, String message) {
    super(new MigLayout("insets " + Ui.S8 + " " + Ui.S12 + ", gap " + Ui.S8, "[][grow,fill][]"));
    this.kind = kind;
    setOpaque(false);
    setName("inlineMessage");
    icon.setIcon(Icons.get(iconName(), 16, accent()));
    add(icon, "aligny top");
    add(text);
    setMessage(message);
  }

  /** Adds a button on the right (e.g. "Retry"). */
  public JButton action(String label, Runnable r) {
    JButton b = new JButton(label);
    b.addActionListener(e -> r.run());
    add(b, "aligny center");
    return b;
  }

  public void setMessage(String message) {
    text.setText(message == null ? "" : message);
    setVisible(message != null && !message.isBlank());
  }

  private String iconName() {
    return switch (kind) {
      case INFO -> "info";
      case SUCCESS -> "check";
      case WARNING -> "warning";
      case ERROR -> "error";
    };
  }

  private Color accent() {
    return switch (kind) {
      case INFO -> Tokens.ACCENT.color();
      case SUCCESS -> Tokens.SUCCESS.color();
      case WARNING -> Tokens.WARNING.color();
      case ERROR -> Tokens.DANGER.color();
    };
  }

  private Color tint() {
    return switch (kind) {
      case INFO -> Tokens.INFO_TINT.color();
      case SUCCESS -> Tokens.SUCCESS_TINT.color();
      case WARNING -> Tokens.WARNING_TINT.color();
      case ERROR -> Tokens.DANGER_TINT.color();
    };
  }

  @Override
  protected void paintComponent(Graphics g) {
    Graphics2D g2 = (Graphics2D) g.create();
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g2.setColor(tint());
    g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
    g2.setColor(accent());
    g2.fillRoundRect(0, 0, 4, getHeight() - 1, 4, 4);
    g2.dispose();
    super.paintComponent(g);
  }
}
