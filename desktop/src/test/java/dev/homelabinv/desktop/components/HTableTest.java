package dev.homelabinv.desktop.components;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.desktop.actions.Shortcuts;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** SPEC-MENUS 5.6: Ctrl+click on the Mac opens the menu and keeps the selection. */
class HTableTest {
  @AfterEach
  void reset() {
    Shortcuts.simulate(null);
  }

  private static void ctrlPress(HTable t, int row) {
    int y = row * t.getRowHeight() + t.getRowHeight() / 2;
    for (int id : new int[] {MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED}) {
      t.dispatchEvent(
          new MouseEvent(
              t,
              id,
              System.currentTimeMillis(),
              InputEvent.CTRL_DOWN_MASK | InputEvent.BUTTON1_DOWN_MASK,
              10,
              y,
              1,
              id == MouseEvent.MOUSE_PRESSED,
              MouseEvent.BUTTON1));
    }
  }

  @Test
  void macCtrlClickKeepsTheSelection() throws Exception {
    Shortcuts.simulate(Shortcuts.Os.MAC);
    SwingUtilities.invokeAndWait(
        () -> {
          HTable t =
              new HTable(new Object[][] {{"a"}, {"b"}, {"c"}, {"d"}, {"e"}}, new Object[] {"x"});
          t.setSize(200, t.getRowHeight() * 5);
          t.setRowSelectionInterval(1, 2);
          ctrlPress(t, 2);
          assertThat(t.getSelectedRows()).containsExactly(1, 2);
          ctrlPress(t, 4);
          assertThat(t.getSelectedRows()).containsExactly(4);
        });
  }

  @Test
  void rightClickOutsideTheSelectionSelectsTheClickedRow() throws Exception {
    SwingUtilities.invokeAndWait(
        () -> {
          HTable t = new HTable(new Object[][] {{"a"}, {"b"}, {"c"}}, new Object[] {"x"});
          t.setSize(200, 200);
          t.setRowSelectionInterval(2, 2);
          int y = t.getRowHeight() / 2;
          t.dispatchEvent(
              new MouseEvent(
                  t,
                  MouseEvent.MOUSE_PRESSED,
                  System.currentTimeMillis(),
                  InputEvent.BUTTON3_DOWN_MASK,
                  10,
                  y,
                  1,
                  true,
                  MouseEvent.BUTTON3));
          assertThat(t.getSelectedRow()).isEqualTo(0);
        });
  }
}
