package dev.homelabinv.desktop.actions;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import javax.swing.Action;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** SPEC-MENUS 8.1: one Swing action per AppAction with name, accelerator and role tooltip. */
class ActionRegistryTest {
  @AfterEach
  void reset() {
    Shortcuts.simulate(null);
  }

  @Test
  void swingActionCarriesShortcutMnemonicAndEnabledState() {
    Shortcuts.simulate(Shortcuts.Os.WINDOWS);
    boolean[] enabled = {false};
    int[] runs = {0};
    ActionRegistry r =
        new ActionRegistry(
            new UiContext(null) {
              @Override
              public boolean can(dev.homelabinv.core.domain.Action a) {
                return a != dev.homelabinv.core.domain.Action.MANAGE_USERS;
              }
            });
    r.add(new AppAction("item.move", "Move…", 'M', null, c -> enabled[0], c -> runs[0]++));
    r.add(
        new AppAction(
            "admin.users",
            "Users and Roles",
            'U',
            dev.homelabinv.core.domain.Action.MANAGE_USERS,
            AppAction.always(),
            c -> runs[0]++));
    Action move = r.get("item.move");
    assertThat(move.getValue(Action.ACCELERATOR_KEY)).isEqualTo(Shortcuts.key("item.move"));
    assertThat(move.getValue(Action.MNEMONIC_KEY)).isEqualTo((int) 'M');
    assertThat(move.getValue(Action.SHORT_DESCRIPTION)).isEqualTo("Move… (Ctrl+Shift+M)");
    assertThat(move.isEnabled()).isFalse();
    r.run("item.move");
    assertThat(runs[0]).isZero();
    enabled[0] = true;
    r.refreshNow();
    assertThat(move.isEnabled()).isTrue();
    r.run("item.move");
    assertThat(runs[0]).isEqualTo(1);
    Action users = r.get("admin.users");
    assertThat(users.isEnabled()).isFalse();
    assertThat(users.getValue(Action.SHORT_DESCRIPTION)).isEqualTo("Needs the admin role");
  }

  @Test
  void macHasNoMnemonics() {
    Shortcuts.simulate(Shortcuts.Os.MAC);
    ActionRegistry r =
        new ActionRegistry(
            new UiContext(null) {
              @Override
              public boolean can(dev.homelabinv.core.domain.Action a) {
                return true;
              }
            });
    Action a = r.add(new AppAction("item.move", "Move…", 'M', null, AppAction.always(), c -> {}));
    assertThat(a.getValue(Action.MNEMONIC_KEY)).isNull();
    assertThat(a.getValue(Action.SHORT_DESCRIPTION)).isEqualTo("Move… (⇧⌘M)");
    assertThat(ShortcutsWindow.rows(r)).extracting(x -> x[0]).contains("Move…");
    assertThat(List.of(ShortcutsWindow.rows(r).get(0))).hasSize(3);
  }
}
