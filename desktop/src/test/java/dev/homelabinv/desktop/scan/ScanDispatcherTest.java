package dev.homelabinv.desktop.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JFrame;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/** SPEC-MENUS 8.4 "Scanner listener". */
class ScanDispatcherTest {

  @Test
  void modifiedKeysPassAndBurstsAreScans() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    SwingUtilities.invokeAndWait(
        () -> {
          JFrame frame = new JFrame();
          JTextField field = new JTextField();
          frame.add(field);
          List<String> scans = new ArrayList<>();
          ScanDispatcher d = new ScanDispatcher(6, 35, w -> true, c -> false, scans::add);
          long t = 1_000_000;
          // ⌘V and Ctrl+V pass through unconsumed
          for (int mod : new int[] {InputEvent.META_DOWN_MASK, InputEvent.CTRL_DOWN_MASK}) {
            KeyEvent v = new KeyEvent(field, KeyEvent.KEY_PRESSED, t, mod, KeyEvent.VK_V, 'v');
            assertThat(d.dispatchKeyEvent(v)).isFalse();
            assertThat(v.isConsumed()).isFalse();
          }
          // AltGr ą (Ctrl+Alt on Windows) passes and ends any burst
          KeyEvent altGr =
              new KeyEvent(
                  field,
                  KeyEvent.KEY_TYPED,
                  t,
                  InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK,
                  KeyEvent.VK_UNDEFINED,
                  'ą');
          assertThat(d.dispatchKeyEvent(altGr)).isFalse();
          assertThat(altGr.isConsumed()).isFalse();
          // a 9-character burst within 35 ms + Enter is a scan
          for (char c : "HL-000123".toCharArray()) {
            t += 5;
            d.dispatchKeyEvent(
                new KeyEvent(field, KeyEvent.KEY_TYPED, t, 0, KeyEvent.VK_UNDEFINED, c));
          }
          KeyEvent enter =
              new KeyEvent(field, KeyEvent.KEY_PRESSED, t + 5, 0, KeyEvent.VK_ENTER, '\n');
          assertThat(d.dispatchKeyEvent(enter)).isTrue();
          frame.dispose();
        });
    SwingUtilities.invokeAndWait(() -> {});
  }
}
