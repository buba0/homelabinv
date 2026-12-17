package dev.homelabinv.desktop.components;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.event.KeyEvent;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/** FIXES F-07: autocomplete while typing. */
class CompletionFieldTest {
  static final List<String> MFRS = List.of("Dell", "HPE", "Western Digital", "Seagate", "Delock");

  static CompletionField field() throws Exception {
    AtomicReference<CompletionField> out = new AtomicReference<>();
    SwingUtilities.invokeAndWait(
        () -> {
          CompletionField f = new CompletionField(null, () -> MFRS);
          f.load();
          out.set(f);
        });
    return out.get();
  }

  static KeyEvent key(CompletionField f, int code) {
    return new KeyEvent(f, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED);
  }

  @Test
  void startsWithFirstThenContainsInSourceOrder() {
    assertThat(CompletionField.matches(MFRS, "del", 8)).containsExactly("Dell", "Delock");
    assertThat(CompletionField.matches(MFRS, "ga", 8)).containsExactly("Seagate");
    assertThat(CompletionField.matches(MFRS, "d", 8))
        .containsExactly("Dell", "Delock", "Western Digital");
    assertThat(CompletionField.matches(MFRS, "", 8)).isEmpty();
  }

  @Test
  void typingCompletesInlineAndTabAcceptsTheStoredSpelling() throws Exception {
    CompletionField f = field();
    SwingUtilities.invokeAndWait(() -> f.typeForTest("del"));
    SwingUtilities.invokeAndWait(() -> {}); // the inline completion runs after the edit
    SwingUtilities.invokeAndWait(
        () -> {
          assertThat(f.getText()).isEqualTo("dell");
          assertThat(f.getSelectedText()).isEqualTo("l");
          KeyEvent tab = key(f, KeyEvent.VK_TAB);
          f.key(tab);
          assertThat(tab.isConsumed()).isTrue();
          assertThat(f.getText()).isEqualTo("Dell"); // stored spelling
          assertThat(f.isNewValue()).isFalse();
        });
  }

  @Test
  void escKeepsOnlyWhatWasTypedAndNewValuesAreMarked() throws Exception {
    CompletionField f = field();
    SwingUtilities.invokeAndWait(() -> f.typeForTest("sea"));
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(
        () -> {
          assertThat(f.getText()).isEqualTo("seagate");
          f.key(key(f, KeyEvent.VK_ESCAPE));
          assertThat(f.getText()).isEqualTo("sea");
          assertThat(f.isNewValue()).isTrue();
          f.setText("Supermicro");
          assertThat(f.isNewValue()).isTrue();
          f.setText("hpe");
          assertThat(f.known("hpe")).isEqualTo("HPE");
        });
  }

  @Test
  void filledInValuesAreNotCompleted() throws Exception {
    CompletionField f = field();
    SwingUtilities.invokeAndWait(() -> f.setText("Del"));
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> assertThat(f.getText()).isEqualTo("Del"));
  }

  @Test
  void tokenModeCompletesTheLastTag() throws Exception {
    AtomicReference<CompletionField> out = new AtomicReference<>();
    SwingUtilities.invokeAndWait(
        () -> {
          CompletionField f = new CompletionField(null, () -> List.of("10gbe", "spare"), true);
          f.load();
          out.set(f);
        });
    CompletionField f = out.get();
    SwingUtilities.invokeAndWait(
        () -> {
          f.setText("10gbe, ");
          f.setCaretPosition(f.getText().length());
          f.typeForTest("sp");
        });
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(
        () -> {
          f.key(key(f, KeyEvent.VK_RIGHT));
          assertThat(f.getText()).isEqualTo("10gbe, spare");
        });
  }
}
