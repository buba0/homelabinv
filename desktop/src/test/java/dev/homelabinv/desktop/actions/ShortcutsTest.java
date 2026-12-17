package dev.homelabinv.desktop.actions;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import javax.swing.KeyStroke;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** SPEC-MENUS 8.4 "Shortcut table" and "Build rule". */
class ShortcutsTest {
  private static final int CMD = InputEvent.META_DOWN_MASK;
  private static final int CTRL = InputEvent.CTRL_DOWN_MASK;
  private static final int ALT = InputEvent.ALT_DOWN_MASK;
  private static final int SHIFT = InputEvent.SHIFT_DOWN_MASK;

  /** Ids that may use a reserved Mac key, because they are that very command. */
  private static final Map<String, Set<KeyStroke>> OWN =
      Map.of(
          "window.minimize", Set.of(KeyStroke.getKeyStroke(KeyEvent.VK_M, CMD)),
          "file.close", Set.of(KeyStroke.getKeyStroke(KeyEvent.VK_W, CMD)),
          "form.cancel", Set.of(KeyStroke.getKeyStroke(KeyEvent.VK_W, CMD)));

  @AfterEach
  void reset() {
    Shortcuts.simulate(null);
  }

  @ParameterizedTest
  @EnumSource(Shortcuts.Os.class)
  void noTwoActionsShareAKey(Shortcuts.Os os) {
    Shortcuts.simulate(os);
    // menu-bar keys must be unique; form.* keys live in dialogs, which have no menu bar
    Map<KeyStroke, String> seen = new HashMap<>();
    List<String> clashes = new ArrayList<>();
    for (String id : Shortcuts.ids()) {
      if (id.startsWith("form.")) {
        continue;
      }
      for (KeyStroke ks : Shortcuts.all(id)) {
        String before = seen.put(ks, id);
        if (before != null) {
          clashes.add(before + " / " + id + " on " + ks);
        }
      }
    }
    assertThat(clashes).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(Shortcuts.Os.class)
  void noReservedKeys(Shortcuts.Os os) {
    Shortcuts.simulate(os);
    List<String> bad = new ArrayList<>();
    for (String id : Shortcuts.ids()) {
      for (KeyStroke ks : Shortcuts.all(id)) {
        int m = ks.getModifiers() & (CMD | CTRL | ALT | SHIFT);
        int k = ks.getKeyCode();
        boolean plain = (m & ~SHIFT) == 0;
        boolean letterOrDigit =
            k >= KeyEvent.VK_A && k <= KeyEvent.VK_Z || k >= KeyEvent.VK_0 && k <= KeyEvent.VK_9;
        if (plain && letterOrDigit) {
          bad.add(id + ": plain letter or digit " + ks);
        }
        if (plain
            && !(k >= KeyEvent.VK_F1 && k <= KeyEvent.VK_F12)
            && k != KeyEvent.VK_ESCAPE
            && k != KeyEvent.VK_DELETE
            && k != KeyEvent.VK_ENTER) {
          bad.add(id + ": no modifier " + ks);
        }
        if (os == Shortcuts.Os.MAC) {
          if (OWN.getOrDefault(id, Set.of()).contains(ks)) {
            continue;
          }
          boolean cmdOnly = m == CMD || m == (CMD | ALT) && k == KeyEvent.VK_H;
          if (cmdOnly
              && (k == KeyEvent.VK_H
                  || k == KeyEvent.VK_M
                  || k == KeyEvent.VK_Q
                  || k == KeyEvent.VK_W
                  || k == KeyEvent.VK_COMMA)) {
            bad.add(id + ": macOS system key " + ks);
          }
          if ((m & CMD) != 0
              && (k == KeyEvent.VK_TAB || k == KeyEvent.VK_SPACE || k == KeyEvent.VK_BACK_QUOTE)) {
            bad.add(id + ": macOS system key " + ks);
          }
          if ((m & CMD) != 0 && (m & CTRL) != 0 && (k == KeyEvent.VK_F || k == KeyEvent.VK_Q)) {
            bad.add(id + ": macOS system key " + ks);
          }
          if ((m & CMD) != 0 && (m & ALT) != 0 && k == KeyEvent.VK_ESCAPE) {
            bad.add(id + ": force quit " + ks);
          }
          if ((m & ALT) != 0 && (m & CMD) == 0 && letterOrDigit) {
            bad.add(id + ": Option+letter types Polish letters " + ks);
          }
        } else {
          if ((m & CTRL) != 0 && (m & ALT) != 0) {
            bad.add(id + ": Ctrl+Alt is AltGr " + ks);
          }
          if ((m & ALT) != 0 && k == KeyEvent.VK_F4 || (m & CTRL) != 0 && k == KeyEvent.VK_ESCAPE) {
            bad.add(id + ": Windows system key " + ks);
          }
          if ((m & CMD) != 0) {
            bad.add(id + ": Meta/Win key " + ks);
          }
        }
      }
    }
    assertThat(bad).isEmpty();
  }

  @Test
  void modIsCmdOnTheMacAndCtrlElsewhere() {
    Shortcuts.simulate(Shortcuts.Os.MAC);
    assertThat(Shortcuts.key("item.move"))
        .isEqualTo(KeyStroke.getKeyStroke(KeyEvent.VK_M, CMD | SHIFT));
    assertThat(Shortcuts.text("item.move")).isEqualTo("⇧⌘M");
    assertThat(Shortcuts.tip("Print label", "file.print")).isEqualTo("Print label (⌘P)");
    assertThat(Shortcuts.key("file.exit")).isNull();
    Shortcuts.simulate(Shortcuts.Os.WINDOWS);
    assertThat(Shortcuts.key("item.move"))
        .isEqualTo(KeyStroke.getKeyStroke(KeyEvent.VK_M, CTRL | SHIFT));
    assertThat(Shortcuts.text("item.move")).isEqualTo("Ctrl+Shift+M");
    assertThat(Shortcuts.text("edit.redo")).isEqualTo("Ctrl+Y or Ctrl+Shift+Z");
    assertThat(Shortcuts.all("view.refresh"))
        .containsExactly(
            KeyStroke.getKeyStroke(KeyEvent.VK_F5, 0), KeyStroke.getKeyStroke(KeyEvent.VK_R, CTRL));
    assertThat(Shortcuts.key("scan.mode.move"))
        .isEqualTo(KeyStroke.getKeyStroke(KeyEvent.VK_2, CTRL | SHIFT));
  }

  /** The 8.4 build rule. CTRL_DOWN_MASK is a compile-time constant, so it is checked in sources. */
  @Test
  void onlyShortcutsAndMacKeyBindingsMentionCtrl() throws IOException {
    Path src = Path.of("src/main/java");
    List<String> offenders = new ArrayList<>();
    try (Stream<Path> files = Files.walk(src)) {
      for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
        String name = f.getFileName().toString();
        if (name.equals("Shortcuts.java") || name.equals("MacKeyBindings.java")) {
          continue;
        }
        String s = Files.readString(f);
        if (s.contains("CTRL_DOWN_MASK")
            || s.contains("CTRL_MASK")
            || s.matches("(?s).*\"(shift )?ctrl .*")) {
          offenders.add(src.relativize(f).toString());
        }
      }
    }
    assertThat(offenders).isEmpty();
  }
}
