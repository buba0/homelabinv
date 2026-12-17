package dev.homelabinv.desktop.text;

import dev.homelabinv.desktop.actions.Shortcuts;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import javax.swing.InputMap;
import javax.swing.KeyStroke;
import javax.swing.UIDefaults;
import javax.swing.UIManager;
import javax.swing.text.DefaultEditorKit;

/**
 * SPEC-MENUS 5.1: Nimbus binds text, table, list and tree keys to Ctrl on every OS. On the Mac
 * every Ctrl binding moves to Cmd, and text maps get the Mac's line and word navigation. Run right
 * after the look and feel is set, before any component exists. Windows and Linux keep Nimbus's
 * keys.
 */
public final class MacKeyBindings {
  static final String[] MAPS = {
    "TextField.focusInputMap",
    "PasswordField.focusInputMap",
    "FormattedTextField.focusInputMap",
    "TextArea.focusInputMap",
    "TextPane.focusInputMap",
    "EditorPane.focusInputMap",
    "Table.ancestorInputMap",
    "List.focusInputMap",
    "Tree.focusInputMap",
    "ComboBox.ancestorInputMap",
    "Spinner.ancestorInputMap"
  };

  /** Custom action: delete from the line start to the caret (⌘⌫). */
  public static final String DELETE_TO_LINE_START = "delete-to-line-start";

  private MacKeyBindings() {}

  /** Does nothing unless running on (or simulating) a Mac. Returns how many maps changed. */
  public static int install() {
    if (!Shortcuts.mac()) {
      return 0;
    }
    UIDefaults defaults = UIManager.getLookAndFeelDefaults();
    // Nimbus may share one map between several keys; touch each map once, or the ⌃A/⌃E added
    // to it would be moved to ⌘A/⌘E on the second visit.
    Set<InputMap> done = Collections.newSetFromMap(new IdentityHashMap<>());
    int changed = 0;
    for (String name : MAPS) {
      if (!(defaults.get(name) instanceof InputMap map) || !done.add(map)) {
        continue; // get() resolves lazy maps
      }
      remap(map);
      if (isText(name)) {
        addMacTextNavigation(map);
      }
      changed++;
    }
    return changed;
  }

  static boolean isText(String name) {
    return name.startsWith("Text")
        || name.startsWith("EditorPane")
        || name.startsWith("PasswordField")
        || name.startsWith("FormattedTextField");
  }

  /** Every Ctrl binding (without Cmd) gets the same binding on Cmd; the Ctrl one is removed. */
  static void remap(InputMap map) {
    KeyStroke[] keys = map.keys(); // this map only, not a parent's
    if (keys == null) {
      return;
    }
    for (KeyStroke ks : keys) {
      int mods = ks.getModifiers();
      if ((mods & InputEvent.CTRL_DOWN_MASK) == 0 || (mods & InputEvent.META_DOWN_MASK) != 0) {
        continue;
      }
      // Rebuilt from the extended masks: getModifiers() also carries the old CTRL_MASK bit,
      // which KeyStroke.getKeyStroke would turn back into Ctrl (SPEC-MENUS 5.1 note).
      int macMods =
          (mods & (InputEvent.SHIFT_DOWN_MASK | InputEvent.ALT_DOWN_MASK))
              | InputEvent.META_DOWN_MASK;
      Object action = map.get(ks);
      map.remove(ks);
      map.put(KeyStroke.getKeyStroke(ks.getKeyCode(), macMods, ks.isOnKeyRelease()), action);
    }
  }

  /** The Mac's text navigation (SPEC-MENUS 5.1 table), overriding what the remap produced. */
  static void addMacTextNavigation(InputMap map) {
    int cmd = InputEvent.META_DOWN_MASK;
    int opt = InputEvent.ALT_DOWN_MASK;
    int sh = InputEvent.SHIFT_DOWN_MASK;
    put(map, KeyEvent.VK_LEFT, cmd, DefaultEditorKit.beginLineAction);
    put(map, KeyEvent.VK_RIGHT, cmd, DefaultEditorKit.endLineAction);
    put(map, KeyEvent.VK_LEFT, cmd | sh, DefaultEditorKit.selectionBeginLineAction);
    put(map, KeyEvent.VK_RIGHT, cmd | sh, DefaultEditorKit.selectionEndLineAction);
    put(map, KeyEvent.VK_UP, cmd, DefaultEditorKit.beginAction);
    put(map, KeyEvent.VK_DOWN, cmd, DefaultEditorKit.endAction);
    put(map, KeyEvent.VK_UP, cmd | sh, DefaultEditorKit.selectionBeginAction);
    put(map, KeyEvent.VK_DOWN, cmd | sh, DefaultEditorKit.selectionEndAction);
    put(map, KeyEvent.VK_LEFT, opt, DefaultEditorKit.previousWordAction);
    put(map, KeyEvent.VK_RIGHT, opt, DefaultEditorKit.nextWordAction);
    put(map, KeyEvent.VK_LEFT, opt | sh, DefaultEditorKit.selectionPreviousWordAction);
    put(map, KeyEvent.VK_RIGHT, opt | sh, DefaultEditorKit.selectionNextWordAction);
    put(map, KeyEvent.VK_BACK_SPACE, opt, DefaultEditorKit.deletePrevWordAction);
    put(map, KeyEvent.VK_DELETE, opt, DefaultEditorKit.deleteNextWordAction);
    put(map, KeyEvent.VK_BACK_SPACE, cmd, DELETE_TO_LINE_START);
    put(map, KeyEvent.VK_A, InputEvent.CTRL_DOWN_MASK, DefaultEditorKit.beginLineAction);
    put(map, KeyEvent.VK_E, InputEvent.CTRL_DOWN_MASK, DefaultEditorKit.endLineAction);
  }

  private static void put(InputMap map, int key, int mods, String action) {
    map.put(KeyStroke.getKeyStroke(key, mods), action);
  }
}
