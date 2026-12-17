package dev.homelabinv.desktop.scan;

import java.awt.Color;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import net.miginfocom.swing.MigLayout;

/**
 * An info bar under the toolbar after a scan (LABEL-REASSIGN 4.1, 6.4): a retired code explains
 * itself, an unclaimed blank tag offers "Use this blank tag…". Closes with ✕ or the next scan.
 */
public final class ScanInfoBar extends JPanel {
  private static final long serialVersionUID = 1L;

  /** A button on the bar. */
  public record Choice(String name, String text, Runnable run) {}

  private final JLabel text = new JLabel();
  private final JPanel buttons = new JPanel(new MigLayout("insets 0, gap 4"));
  private final transient Runnable onClose;

  public ScanInfoBar(Runnable onClose) {
    super(new MigLayout("insets 4 8 4 8, gap 8", "[grow,fill][][]"));
    this.onClose = onClose;
    setName("scanInfoBar");
    setBackground(new Color(0xfef3c7));
    setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(0xd97706)));
    text.setName("scanInfoText");
    text.setForeground(new Color(0x111827));
    buttons.setOpaque(false);
    JButton close = new JButton("✕");
    close.setName("scanInfoClose");
    close.setToolTipText("Close");
    close.addActionListener(e -> onClose.run());
    add(text);
    add(buttons);
    add(close);
  }

  /** Sets the text and buttons; a button also closes the bar. */
  public void set(String message, java.util.List<Choice> choices) {
    text.setText(message);
    buttons.removeAll();
    for (Choice c : choices) {
      JButton b = new JButton(c.text());
      b.setName(c.name());
      b.addActionListener(
          e -> {
            onClose.run();
            c.run().run();
          });
      buttons.add(b);
    }
    revalidate();
    repaint();
  }

  public String text() {
    return text.getText();
  }
}
