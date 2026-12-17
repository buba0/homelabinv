package dev.homelabinv.desktop.text;

import static org.assertj.core.api.Assertions.assertThat;

import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/** SPEC-MENUS 5.3: undo merges typing into words; resetUndo forgets a loaded value. */
class TextEditSupportTest {

  private static void type(JTextField f, String s) throws Exception {
    for (char c : s.toCharArray()) {
      f.getDocument().insertString(f.getCaretPosition(), String.valueOf(c), null);
    }
  }

  @Test
  void undoRemovesAWordAtATime() throws Exception {
    SwingUtilities.invokeAndWait(
        () -> {
          try {
            JTextField f = new JTextField();
            TextEditSupport.attach(f);
            type(f, "hello world");
            assertThat(f.getText()).isEqualTo("hello world");
            var undo = f.getActionMap().get(TextEditSupport.UNDO_ACTION);
            assertThat(undo.isEnabled()).isTrue();
            undo.actionPerformed(null);
            assertThat(f.getText()).isEqualTo("hello ");
            undo.actionPerformed(null);
            assertThat(f.getText()).isEqualTo("hello");
            undo.actionPerformed(null);
            assertThat(f.getText()).isEmpty();
            f.getActionMap().get(TextEditSupport.REDO_ACTION).actionPerformed(null);
            assertThat(f.getText()).isEqualTo("hello");
            assertThat(f.getComponentPopupMenu()).isNotNull();
          } catch (Exception e) {
            throw new IllegalStateException(e);
          }
        });
  }

  @Test
  void resetUndoForgetsTheLoadedValue() throws Exception {
    SwingUtilities.invokeAndWait(
        () -> {
          JTextField f = new JTextField();
          TextEditSupport.attach(f);
          f.setText("SN-123");
          TextEditSupport.resetUndo(f);
          assertThat(f.getActionMap().get(TextEditSupport.UNDO_ACTION).isEnabled()).isFalse();
        });
  }
}
