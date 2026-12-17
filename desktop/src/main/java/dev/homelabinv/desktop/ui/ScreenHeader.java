package dev.homelabinv.desktop.ui;

import java.awt.Component;
import java.util.List;
import javax.swing.Action;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import net.miginfocom.swing.MigLayout;

/**
 * The top of a screen (FIXES F-18a): title, an optional breadcrumb or subtitle under it, one
 * primary action, secondary actions and an overflow menu (⋯).
 */
public final class ScreenHeader extends JPanel {
  private static final long serialVersionUID = 1L;
  private final JLabel title = Ui.titleLabel("");
  private final JPanel sub = new JPanel(new MigLayout("insets 0, gap 4"));
  private final JPanel actions = new JPanel(new MigLayout("insets 0, gap " + Ui.S8));

  public ScreenHeader(String text) {
    super(new MigLayout("insets 0 0 " + Ui.S12 + " 0, gap 0", "[grow,fill][]", "[][]"));
    setOpaque(false);
    sub.setOpaque(false);
    actions.setOpaque(false);
    title.setText(text);
    title.setName("screenTitle");
    add(title, "cell 0 0");
    add(actions, "cell 1 0, spany 2, aligny top");
    add(sub, "cell 0 1, hidemode 3");
    sub.setVisible(false);
  }

  public void setTitle(String text) {
    title.setText(text);
  }

  /** A line under the title: a breadcrumb or one sentence. */
  public void setSubtitle(Component... parts) {
    sub.removeAll();
    for (Component c : parts) {
      sub.add(c);
    }
    sub.setVisible(parts.length > 0);
    revalidate();
  }

  public void setSubtitle(String text) {
    setSubtitle(Ui.secondaryLabel(text));
  }

  /** The one primary (filled accent) action of the screen. */
  public JButton primary(Action a) {
    JButton b = Buttons.primary(a);
    actions.add(b);
    return b;
  }

  public JButton secondary(Action a) {
    JButton b = new JButton(a);
    actions.add(b, 0);
    return b;
  }

  /** "⋯" with less common actions. */
  public void overflow(List<? extends Action> more) {
    JPopupMenu m = new JPopupMenu();
    more.forEach(m::add);
    JButton b = Ui.named(new JButton("⋯"), "More actions");
    b.addActionListener(e -> m.show(b, 0, b.getHeight()));
    actions.add(b);
  }

  public JComponent actionsPanel() {
    return actions;
  }
}
