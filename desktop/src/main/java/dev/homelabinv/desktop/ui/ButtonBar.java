package dev.homelabinv.desktop.ui;

import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JRootPane;

/** A dialog's button row in the platform's order (FIXES F-18a); see {@link Buttons#bar}. */
public final class ButtonBar {
  private ButtonBar() {}

  public static JPanel of(JRootPane root, JButton ok, JButton cancel, JButton... extra) {
    return Buttons.bar(root, ok, cancel, extra);
  }
}
