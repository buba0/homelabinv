package dev.homelabinv.desktop.ui;

import javax.swing.Action;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import net.miginfocom.swing.MigLayout;

/**
 * What a list shows when it has nothing (FIXES F-18a): an icon, a one-line title, one sentence and
 * an optional primary action, e.g. "No items here yet · Add item".
 */
public final class EmptyState extends JPanel {
  private static final long serialVersionUID = 1L;

  public EmptyState(String icon, String title, String sentence, Action action) {
    super(new MigLayout("insets " + Ui.S32 + ", wrap 1, align center center", "[center]"));
    setOpaque(false);
    setName("emptyState");
    JLabel i = new JLabel(Icons.get(icon == null ? "empty" : icon, 48, Tokens.MUTED_TEXT.color()));
    add(i);
    JLabel t = Ui.headingLabel(title);
    t.setHorizontalAlignment(SwingConstants.CENTER);
    add(t, "gaptop " + Ui.S8);
    if (sentence != null) {
      add(Ui.secondaryLabel(sentence));
    }
    if (action != null) {
      add(Buttons.primary(action), "gaptop " + Ui.S12);
    }
  }
}
