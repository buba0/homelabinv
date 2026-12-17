package dev.homelabinv.desktop.actions;

import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.swing.KeyStroke;

/**
 * Every keyboard shortcut of the app, written once with {@code Mod} (SPEC-MENUS 2.1, 8.1): Cmd on
 * macOS, Ctrl on Windows and Linux. Nothing else in the app defines a key (8.4 build rule).
 *
 * <p>The table mirrors SPEC-MENUS section 3. A value lists alternatives separated by {@code |}; the
 * first is the one menus show. Key names are {@code KeyEvent.VK_*} names without the prefix.
 */
public final class Shortcuts {
  /** The operating system the shortcuts are made for. */
  public enum Os {
    MAC,
    WINDOWS,
    LINUX
  }

  private static volatile Os simulated;

  private Shortcuts() {}

  /** Tests: pretend to run on {@code os} ({@code null} goes back to the real one). */
  public static void simulate(Os os) {
    simulated = os;
  }

  public static Os os() {
    Os s = simulated;
    if (s != null) {
      return s;
    }
    String n = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    return n.startsWith("mac") ? Os.MAC : n.startsWith("windows") ? Os.WINDOWS : Os.LINUX;
  }

  public static boolean mac() {
    return os() == Os.MAC;
  }

  /**
   * The Mod key: the toolkit's menu shortcut mask (META on macOS, CTRL elsewhere). Headless or
   * simulated runs derive it from {@link #os()}, because the toolkit isn't available there.
   */
  public static int mod() {
    if (simulated != null || GraphicsEnvironment.isHeadless()) {
      return mac() ? InputEvent.META_DOWN_MASK : InputEvent.CTRL_DOWN_MASK;
    }
    return Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
  }

  /** Is the physical Ctrl key held in these extended modifiers ({@code getModifiersEx()})? */
  public static boolean ctrlDown(int modifiersEx) {
    return (modifiersEx & InputEvent.CTRL_DOWN_MASK) != 0;
  }

  /** Is Cmd (Meta) held? */
  public static boolean metaDown(int modifiersEx) {
    return (modifiersEx & InputEvent.META_DOWN_MASK) != 0;
  }

  /** Is Alt (Option on the Mac) held? */
  public static boolean altDown(int modifiersEx) {
    return (modifiersEx & InputEvent.ALT_DOWN_MASK) != 0;
  }

  // ---------------------------------------------------------------- the table (section 3)

  /** A shortcut entry: Windows/Linux keys and macOS keys ({@code null} = none). */
  public record Entry(String win, String mac) {}

  private static final Map<String, Entry> TABLE = new LinkedHashMap<>();

  private static void both(String id, String keys) {
    TABLE.put(id, new Entry(keys, keys));
  }

  private static void split(String id, String win, String mac) {
    TABLE.put(id, new Entry(win, mac));
  }

  static {
    // 3.2 File
    both("file.newQuick", "Mod+N");
    both("file.newFull", "Mod+Shift+N");
    both("file.open", "Mod+O");
    both("file.fillLabel", "Mod+Shift+K"); // PENDING-LABELS 5.1
    both("file.save", "Mod+S");
    both("file.print", "Mod+P");
    both("file.importCsv", "Mod+Shift+I");
    both("file.exportCsv", "Mod+Shift+E");
    both("file.close", "Mod+W");
    split("file.exit", "Mod+Q", null); // the app menu's Quit on the Mac (3.1)
    // 3.3 Edit
    both("edit.undo", "Mod+Z");
    split("edit.redo", "Ctrl+Y | Mod+Shift+Z", "Mod+Shift+Z");
    both("edit.cut", "Mod+X");
    both("edit.copy", "Mod+C");
    both("edit.paste", "Mod+V");
    both("edit.copyTag", "Mod+Shift+C");
    split("edit.delete", "DELETE", "Mod+BACK_SPACE");
    both("edit.selectAll", "Mod+A");
    both("edit.find", "Mod+F");
    both("edit.filter", "Mod+Shift+F"); // View → Filter → Find in List (FILTERS 2.5)
    // FILTERS.md 2.5: View → Filter (Mod+Shift+L is item.lend; Ctrl+Alt is AltGr on Windows)
    both("filter.add", "Mod+Shift+J");
    split("view.filter.builder", "Mod+Shift+B", "Mod+Alt+F");
    both("filter.clear", "Mod+Shift+BACK_SPACE");
    both("filter.saveView", "Mod+Shift+S");
    // 3.4 View
    String[] screens = {
      "dashboard",
      "items",
      "locations",
      "maintenance",
      "loans",
      "stock",
      "purchases",
      "labels",
      "activity"
    };
    for (int i = 0; i < screens.length; i++) {
      both("view." + screens[i], "Mod+" + (i + 1));
    }
    split("view.back", "Alt+LEFT", "Mod+OPEN_BRACKET");
    split("view.forward", "Alt+RIGHT", "Mod+CLOSE_BRACKET");
    split("view.up", "Alt+UP", "Mod+UP"); // FIXES F-10: Explorer / Finder convention
    split("view.refresh", "F5 | Mod+R", "Mod+R");
    both("view.sidebar", "Mod+B");
    both("view.bigger", "Mod+EQUALS | Mod+Shift+EQUALS");
    both("view.smaller", "Mod+MINUS");
    both("view.actualSize", "Mod+0");
    split("view.fullScreen", "F11", null); // ⌃⌘F belongs to macOS
    // FILTERS.md 2.5: pinned views 1–9. Mod+1–9 are the screens and Ctrl+Alt is AltGr on
    // Windows/Linux, so Alt+1–9 there and ⌥⌘1–9 on the Mac (Option alone types characters).
    for (int i = 1; i <= 9; i++) {
      split("view.view" + i, "Alt+" + i, "Mod+Alt+" + i);
    }
    // 3.5 Item
    split("item.open", "ENTER", "ENTER | Mod+DOWN");
    both("item.edit", "Mod+E");
    both("item.duplicate", "Mod+D");
    both("item.move", "Mod+Shift+M");
    both("item.status", "Mod+T");
    both("item.lend", "Mod+Shift+L");
    both("item.stock", "Mod+Shift+U");
    both("item.note", "Mod+J");
    both("item.attach", "Mod+Shift+A");
    both("item.showLocation", "Mod+Shift+R");
    // 3.6 Scan
    split("scan.focus", "Mod+L | F2", "Mod+L");
    String[] modes = {
      "view", "move", "status", "checkout", "parent", "stock", "print", "audit", "link"
    };
    for (int i = 0; i < modes.length; i++) {
      both("scan.mode." + modes[i], "Mod+Shift+" + (i + 1));
    }
    both("scan.reassignMode", "Mod+Shift+0"); // LABEL-REASSIGN 5.3
    both("scan.mode.fill", "Mod+Shift+G"); // PENDING-LABELS 6.1
    both("scan.mode.tag_place", "Mod+Shift+T"); // PENDING-LABELS 6.2
    // 3.7 Tools
    both("tools.printQueue", "Mod+Shift+P");
    // 3.8 Window
    split("window.minimize", null, "Mod+M");
    // 3.9 Admin
    split("admin.settings", "Mod+COMMA", null); // ⌘, comes from the app menu (4.3)
    // 3.10 Help
    both("help.shortcuts", "Mod+SLASH | F1");
    both("help.search", "Mod+Shift+O"); // FIXES F-11
    both("item.link", "Mod+K"); // FIXES F-04
    // keys local to a form or dialog (8.1), not in the menu bar
    both("form.saveAnother", "Mod+Shift+ENTER");
    both("form.saveDuplicate", "Mod+D"); // FIXES F-08, in item windows only
    both("form.submit", "Mod+ENTER");
    both("form.saveAndPrint", "Mod+P"); // in item windows: save, then print the label
    both("form.cancel", "Mod+W | ESCAPE");
    both("form.builderDuplicate", "Mod+D"); // FILTERS 4.2, in the filter builder only
    both("form.builderMoveUp", "Mod+UP"); // FILTERS 4.2: move a row or group, builder only
    both("form.builderMoveDown", "Mod+DOWN");
  }

  /** All shortcut ids, in table order. */
  public static List<String> ids() {
    return List.copyOf(TABLE.keySet());
  }

  /** The raw entry for {@code id}, or {@code null}. */
  public static Entry entry(String id) {
    return TABLE.get(id);
  }

  /** Every key stroke of {@code id} on the current OS, primary first (empty if none). */
  public static List<KeyStroke> all(String id) {
    Entry e = TABLE.get(id);
    if (e == null) {
      throw new IllegalArgumentException("No shortcut entry " + id);
    }
    String spec = mac() ? e.mac() : e.win();
    if (spec == null) {
      return List.of();
    }
    List<KeyStroke> out = new ArrayList<>();
    for (String s : spec.split("\\|")) {
      out.add(parse(s.trim()));
    }
    return Collections.unmodifiableList(out);
  }

  /** The primary key stroke of {@code id} on the current OS, or {@code null}. */
  public static KeyStroke key(String id) {
    List<KeyStroke> all = all(id);
    return all.isEmpty() ? null : all.get(0);
  }

  /**
   * {@code "Mod+Shift+M"} → key stroke. Modifiers: Mod, Shift, Alt, Ctrl (the physical key) and
   * Meta. Keys: a letter, a digit or a {@code VK_} name without the prefix.
   */
  public static KeyStroke parse(String spec) {
    String[] parts = spec.split("\\+");
    int mods = 0;
    for (int i = 0; i < parts.length - 1; i++) {
      mods |=
          switch (parts[i].trim()) {
            case "Mod" -> mod();
            case "Shift" -> InputEvent.SHIFT_DOWN_MASK;
            case "Alt" -> InputEvent.ALT_DOWN_MASK;
            case "Ctrl" -> InputEvent.CTRL_DOWN_MASK;
            case "Meta" -> InputEvent.META_DOWN_MASK;
            default -> throw new IllegalArgumentException("Unknown modifier in " + spec);
          };
    }
    return KeyStroke.getKeyStroke(keyCode(parts[parts.length - 1].trim()), mods);
  }

  static int keyCode(String name) {
    try {
      Field f = KeyEvent.class.getField("VK_" + name.toUpperCase(Locale.ROOT));
      return f.getInt(null);
    } catch (ReflectiveOperationException e) {
      throw new IllegalArgumentException("Unknown key " + name, e);
    }
  }

  // ---------------------------------------------------------------- display (2.4)

  /** "⇧⌘M" on the Mac, "Ctrl+Shift+M" elsewhere; empty for {@code null}. */
  public static String text(KeyStroke ks) {
    if (ks == null) {
      return "";
    }
    int m = ks.getModifiers();
    StringBuilder b = new StringBuilder();
    if (mac()) {
      if ((m & InputEvent.CTRL_DOWN_MASK) != 0) {
        b.append('⌃');
      }
      if ((m & InputEvent.ALT_DOWN_MASK) != 0) {
        b.append('⌥');
      }
      if ((m & InputEvent.SHIFT_DOWN_MASK) != 0) {
        b.append('⇧');
      }
      if ((m & InputEvent.META_DOWN_MASK) != 0) {
        b.append('⌘');
      }
      return b.append(keyName(ks.getKeyCode(), true)).toString();
    }
    if ((m & InputEvent.CTRL_DOWN_MASK) != 0) {
      b.append("Ctrl+");
    }
    if ((m & InputEvent.ALT_DOWN_MASK) != 0) {
      b.append("Alt+");
    }
    if ((m & InputEvent.SHIFT_DOWN_MASK) != 0) {
      b.append("Shift+");
    }
    if ((m & InputEvent.META_DOWN_MASK) != 0) {
      b.append("Meta+");
    }
    return b.append(keyName(ks.getKeyCode(), false)).toString();
  }

  /** Every shortcut of {@code id} as text, joined with " or "; empty when it has none. */
  public static String text(String id) {
    List<String> parts = new ArrayList<>();
    for (KeyStroke ks : all(id)) {
      parts.add(text(ks));
    }
    return String.join(" or ", parts);
  }

  /** "Print label (⌘P)": a name with the primary shortcut, for tooltips and buttons. */
  public static String tip(String name, String id) {
    KeyStroke ks = key(id);
    return ks == null ? name : name + " (" + text(ks) + ")";
  }

  static String keyName(int code, boolean mac) {
    if (code >= KeyEvent.VK_A && code <= KeyEvent.VK_Z || code >= KeyEvent.VK_0 && code <= '9') {
      return String.valueOf((char) code);
    }
    if (code >= KeyEvent.VK_F1 && code <= KeyEvent.VK_F12) {
      return "F" + (code - KeyEvent.VK_F1 + 1);
    }
    return switch (code) {
      case KeyEvent.VK_OPEN_BRACKET -> "[";
      case KeyEvent.VK_CLOSE_BRACKET -> "]";
      case KeyEvent.VK_EQUALS -> "=";
      case KeyEvent.VK_MINUS -> "-";
      case KeyEvent.VK_SLASH -> "/";
      case KeyEvent.VK_COMMA -> ",";
      case KeyEvent.VK_LEFT -> mac ? "←" : "Left";
      case KeyEvent.VK_RIGHT -> mac ? "→" : "Right";
      case KeyEvent.VK_UP -> mac ? "↑" : "Up";
      case KeyEvent.VK_DOWN -> mac ? "↓" : "Down";
      case KeyEvent.VK_ENTER -> mac ? "↩" : "Enter";
      case KeyEvent.VK_BACK_SPACE -> mac ? "⌫" : "Backspace";
      case KeyEvent.VK_DELETE -> mac ? "⌦" : "Delete";
      case KeyEvent.VK_ESCAPE -> mac ? "⎋" : "Esc";
      default -> KeyEvent.getKeyText(code);
    };
  }
}
