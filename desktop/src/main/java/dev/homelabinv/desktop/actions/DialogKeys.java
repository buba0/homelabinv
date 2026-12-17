package dev.homelabinv.desktop.actions;

import java.awt.AWTEvent;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.WindowEvent;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JRootPane;
import javax.swing.KeyStroke;

/**
 * SPEC-MENUS 8.1: dialogs have no menu bar; each maps Mod+W and Esc to Cancel (closing it as the
 * window's close button would) and Mod+Enter to its default button. Mod+S is left to the dialogs
 * that save (the item form binds it itself). Installed once for every dialog that opens.
 */
public final class DialogKeys {
  private static boolean installed;

  private DialogKeys() {}

  public static synchronized void install() {
    if (installed) {
      return;
    }
    installed = true;
    Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            e -> {
              if (e.getID() == WindowEvent.WINDOW_OPENED && e.getSource() instanceof JDialog d) {
                bind(d);
                dev.homelabinv.desktop.ui.Ui.keepOnScreen(d); // FIXES F-18a
                // FIXES B-02: after the dialog's own focus request has settled
                javax.swing.SwingUtilities.invokeLater(
                    () -> javax.swing.SwingUtilities.invokeLater(() -> focusFirstField(d)));
              }
            },
            AWTEvent.WINDOW_EVENT_MASK);
  }

  /**
   * FIXES B-02: the first field that needs input is focused when a dialog opens, unless the dialog
   * already put focus in a text field.
   */
  static void focusFirstField(JDialog d) {
    if (!d.isShowing()) {
      return;
    }
    java.awt.Component owner =
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (owner instanceof javax.swing.text.JTextComponent
        && javax.swing.SwingUtilities.getWindowAncestor(owner) == d) {
      return;
    }
    java.awt.FocusTraversalPolicy policy = d.getFocusTraversalPolicy();
    if (policy == null) {
      return;
    }
    java.awt.Component c = policy.getFirstComponent(d);
    for (int i = 0; c != null && i < 300; i++) {
      if (c instanceof javax.swing.text.JTextComponent t
          && t.isEditable()
          && t.isEnabled()
          && t.isShowing()) {
        t.requestFocusInWindow();
        return;
      }
      java.awt.Component next = policy.getComponentAfter(d, c);
      if (next == null || next == policy.getFirstComponent(d)) {
        return;
      }
      c = next;
    }
  }

  static void bind(JDialog d) {
    JRootPane rp = d.getRootPane();
    var im = rp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
    for (KeyStroke ks : Shortcuts.all("form.cancel")) {
      if (im.get(ks) == null) { // the dialog's own Esc binding wins
        im.put(ks, "hlinv.cancel");
      }
    }
    rp.getActionMap()
        .put(
            "hlinv.cancel",
            new AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(ActionEvent e) {
                d.dispatchEvent(new WindowEvent(d, WindowEvent.WINDOW_CLOSING));
              }
            });
    for (KeyStroke ks : Shortcuts.all("form.submit")) {
      if (im.get(ks) == null) {
        im.put(ks, "hlinv.submit");
      }
    }
    rp.getActionMap()
        .put(
            "hlinv.submit",
            new AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(ActionEvent e) {
                JButton b = d.getRootPane().getDefaultButton();
                if (b != null && b.isEnabled()) {
                  b.doClick();
                }
              }
            });
  }
}
