package dev.homelabinv.desktop.scan;

import dev.homelabinv.desktop.actions.Shortcuts;
import java.awt.Component;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

/**
 * Catches scanner bursts anywhere in a window (SPEC 7.1): a global {@link KeyEventDispatcher}. Slow
 * typing passes through. When a burst turns out to be a scan, its Enter is consumed and the
 * characters it already typed into a text field are removed again. Keys with Cmd, Ctrl or Alt held
 * always pass through untouched (SPEC-MENUS 5.4). The Enter that ends a confirmed burst is the only
 * event consumed (SPEC-MENUS 5.4 note: it must not also submit the field or dialog).
 */
public final class ScanDispatcher implements KeyEventDispatcher {
  /**
   * Client property (FIXES B-02): a field that expects a code. When it has focus, a scan stays in
   * the field and its own Enter action runs, instead of being handled as a global scan.
   */
  public static final String SCAN_TARGET = "hlinv.scanTarget";

  private final BurstDetector burst;
  private final Predicate<Window> active;
  private final Predicate<Component> ignore;
  private final Consumer<String> onScan;
  private JTextComponent field;
  private int fieldStart = -1;
  private String fieldBefore;

  /**
   * @param active windows whose keys are watched (the main frame, the audit window)
   * @param ignore components that handle scans themselves (the scan field)
   */
  public ScanDispatcher(
      int minLength,
      long maxGapMs,
      Predicate<Window> active,
      Predicate<Component> ignore,
      Consumer<String> onScan) {
    this.burst = new BurstDetector(minLength, maxGapMs);
    this.active = active;
    this.ignore = ignore;
    this.onScan = onScan;
  }

  public void install() {
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(this);
  }

  public void uninstall() {
    KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(this);
  }

  /**
   * SPEC-MENUS 5.4: events with Cmd, Ctrl or Alt held are never buffered or consumed, so shortcuts
   * and paste always work. On Windows a typed character with Ctrl+Alt is AltGr (Polish letters):
   * normal typing, which ends any burst.
   */
  boolean passThrough(KeyEvent e) {
    int m = e.getModifiersEx();
    if (!Shortcuts.ctrlDown(m) && !Shortcuts.altDown(m) && !Shortcuts.metaDown(m)) {
      return false;
    }
    burst.reset();
    field = null;
    return true;
  }

  @Override
  public boolean dispatchKeyEvent(KeyEvent e) {
    Component c = e.getComponent();
    Window w =
        c == null ? null : (c instanceof Window cw ? cw : SwingUtilities.getWindowAncestor(c));
    if (w == null
        || !active.test(w)
        || (c != null && ignore.test(c))
        || (c instanceof javax.swing.JComponent jc
            && Boolean.TRUE.equals(jc.getClientProperty(SCAN_TARGET)))) {
      burst.reset();
      return false;
    }
    if (passThrough(e)) {
      return false;
    }
    if (e.getID() == KeyEvent.KEY_TYPED) {
      char ch = e.getKeyChar();
      if (ch >= 0x20 && ch != KeyEvent.CHAR_UNDEFINED && ch != 0x7f) {
        if (burst.typed(ch, e.getWhen())) {
          if (c instanceof JTextComponent tc && tc.isEditable()) {
            field = tc;
            fieldStart = tc.getSelectionStart();
            fieldBefore = tc.getText();
          } else {
            field = null;
          }
        }
      }
      return false;
    }
    if (e.getID() == KeyEvent.KEY_PRESSED
        && e.getKeyCode() == KeyEvent.VK_ENTER
        && burst.length() > 0) {
      var code = burst.enter(e.getWhen());
      if (code.isPresent()) {
        if (field != null && fieldBefore != null) {
          field.setText(fieldBefore); // undo what the scanner typed into the field
          field.setCaretPosition(Math.min(fieldStart, fieldBefore.length()));
        }
        field = null;
        e.consume();
        String s = code.get();
        SwingUtilities.invokeLater(() -> onScan.accept(s));
        return true;
      }
    }
    if (e.getID() == KeyEvent.KEY_RELEASED && e.getKeyCode() == KeyEvent.VK_ENTER) {
      return false;
    }
    return false;
  }
}
