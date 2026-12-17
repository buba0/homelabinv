package dev.homelabinv.desktop.ui;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import net.miginfocom.swing.MigLayout;

/** A section heading (15 pt bold) with an optional action on the right (FIXES F-18a). */
public final class SectionHeader extends JPanel {
  private static final long serialVersionUID = 1L;

  public SectionHeader(String text) {
    this(text, null);
  }

  public SectionHeader(String text, JComponent action) {
    super(new MigLayout("insets 0, gap " + Ui.S8, "[grow,fill][]"));
    setOpaque(false);
    JLabel l = Ui.headingLabel(text);
    add(l);
    if (action != null) {
      add(action);
    }
  }
}
