package dev.homelabinv.desktop.components;

import dev.homelabinv.desktop.actions.Shortcuts;
import java.awt.event.MouseEvent;

/**
 * SPEC-MENUS 5.6: on the Mac Ctrl+click is the right-click. It opens the context menu and doesn't
 * change the selection, except that an unselected row under the mouse becomes the selection first
 * (like Finder). Cmd+click already toggles rows in JDK 21's Basic UIs (they ask the toolkit for the
 * menu shortcut key), so it needs no fix.
 */
final class MacMouse {
  private MacMouse() {}

  /** True for a press/release/click on the Mac with Ctrl held and Cmd not held. */
  static boolean isMacCtrlClick(MouseEvent e) {
    if (!Shortcuts.mac()) {
      return false;
    }
    int id = e.getID();
    if (id != MouseEvent.MOUSE_PRESSED
        && id != MouseEvent.MOUSE_RELEASED
        && id != MouseEvent.MOUSE_CLICKED) {
      return false;
    }
    int m = e.getModifiersEx();
    return Shortcuts.ctrlDown(m) && !Shortcuts.metaDown(m);
  }

  /**
   * Runs {@code superCall} (so mouse listeners and popup menus still see the event), then puts the
   * selection back as the rule above wants. {@code index} is the row under the mouse or -1.
   */
  static void handle(
      int index, int[] before, Runnable superCall, java.util.function.Consumer<int[]> restore) {
    superCall.run();
    boolean inside = false;
    for (int r : before) {
      if (r == index) {
        inside = true;
        break;
      }
    }
    restore.accept(inside || index < 0 ? before : new int[] {index});
  }
}
