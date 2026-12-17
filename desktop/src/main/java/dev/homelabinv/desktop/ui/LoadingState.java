package dev.homelabinv.desktop.ui;

import javax.swing.JPanel;
import javax.swing.JProgressBar;
import net.miginfocom.swing.MigLayout;

/** "Loading …" with an indeterminate bar, for anything slower than 300 ms (FIXES F-18a). */
public final class LoadingState extends JPanel {
  private static final long serialVersionUID = 1L;

  public LoadingState(String what) {
    super(new MigLayout("insets " + Ui.S32 + ", wrap 1, align center center", "[center]"));
    setOpaque(false);
    setName("loadingState");
    add(Ui.secondaryLabel(what == null ? "Loading…" : what));
    JProgressBar bar = new JProgressBar();
    bar.setIndeterminate(true);
    add(bar, Ui.w(200));
  }
}
