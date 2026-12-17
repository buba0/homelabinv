package dev.homelabinv.desktop.text;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.desktop.actions.Shortcuts;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import javax.swing.InputMap;
import javax.swing.KeyStroke;
import javax.swing.LookAndFeel;
import javax.swing.UIManager;
import javax.swing.plaf.nimbus.NimbusLookAndFeel;
import javax.swing.text.DefaultEditorKit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** SPEC-MENUS 8.4 "Key maps": runs on any OS with a simulated Mac. */
class MacKeyBindingsTest {
  private static final int CMD = InputEvent.META_DOWN_MASK;
  private LookAndFeel before;

  @BeforeEach
  void nimbus() throws Exception {
    before = UIManager.getLookAndFeel();
    UIManager.setLookAndFeel(new NimbusLookAndFeel()); // fresh defaults
  }

  @AfterEach
  void restore() throws Exception {
    Shortcuts.simulate(null);
    UIManager.setLookAndFeel(new NimbusLookAndFeel());
    if (before != null) {
      UIManager.setLookAndFeel(before);
    }
  }

  private static KeyStroke ks(int key, int mods) {
    return KeyStroke.getKeyStroke(key, mods);
  }

  @Test
  void macMovesCtrlBindingsToCmd() {
    Shortcuts.simulate(Shortcuts.Os.MAC);
    assertThat(MacKeyBindings.install()).isPositive();
    InputMap field = (InputMap) UIManager.get("TextField.focusInputMap");
    assertThat(field.get(ks(KeyEvent.VK_C, CMD))).isEqualTo(DefaultEditorKit.copyAction);
    assertThat(field.get(ks(KeyEvent.VK_V, CMD))).isEqualTo(DefaultEditorKit.pasteAction);
    assertThat(field.get(ks(KeyEvent.VK_X, CMD))).isEqualTo(DefaultEditorKit.cutAction);
    assertThat(field.get(ks(KeyEvent.VK_A, CMD))).isEqualTo(DefaultEditorKit.selectAllAction);
    assertThat(field.get(ks(KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK))).isNull();
    // Mac navigation
    assertThat(field.get(ks(KeyEvent.VK_LEFT, InputEvent.ALT_DOWN_MASK)))
        .isEqualTo(DefaultEditorKit.previousWordAction);
    assertThat(field.get(ks(KeyEvent.VK_LEFT, CMD))).isEqualTo(DefaultEditorKit.beginLineAction);
    assertThat(field.get(ks(KeyEvent.VK_A, InputEvent.CTRL_DOWN_MASK)))
        .isEqualTo(DefaultEditorKit.beginLineAction);
    assertThat(field.get(ks(KeyEvent.VK_BACK_SPACE, CMD)))
        .isEqualTo(MacKeyBindings.DELETE_TO_LINE_START);
    InputMap area = (InputMap) UIManager.get("TextArea.focusInputMap");
    assertThat(area.get(ks(KeyEvent.VK_V, CMD))).isEqualTo(DefaultEditorKit.pasteAction);
    InputMap table = (InputMap) UIManager.get("Table.ancestorInputMap");
    assertThat(table.get(ks(KeyEvent.VK_C, CMD))).isEqualTo("copy");
    assertThat(table.get(ks(KeyEvent.VK_A, CMD))).isEqualTo("selectAll");
    assertThat(table.get(ks(KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK))).isNull();
  }

  @Test
  void otherSystemsKeepNimbusKeys() {
    Shortcuts.simulate(Shortcuts.Os.WINDOWS);
    assertThat(MacKeyBindings.install()).isZero();
    InputMap field = (InputMap) UIManager.get("TextField.focusInputMap");
    assertThat(field.get(ks(KeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK)))
        .isEqualTo(DefaultEditorKit.copyAction);
    assertThat(field.get(ks(KeyEvent.VK_C, CMD))).isNull();
  }
}
