package dev.homelabinv.desktop.frame;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.desktop.frame.CommandPalette.Command;
import org.junit.jupiter.api.Test;

/** FIXES F-11: forgiving matching in the command palette. */
class CommandPaletteTest {
  private static Command c(String name, String where) {
    return new Command(name, name, where, "", null, () -> {});
  }

  @Test
  void wordStartsLettersInOrderAndSynonyms() {
    Command status = c("Change Status…", "Item");
    Command delete = c("Delete", "Edit");
    Command prefs = c("Printers", "Settings");
    Command move = c("Move…", "Item");
    assertThat(CommandPalette.score("chst", status)).isPositive();
    assertThat(CommandPalette.score("status", status)).isPositive();
    assertThat(CommandPalette.score("remove", delete)).isPositive();
    assertThat(CommandPalette.score("preferences", prefs)).isPositive();
    assertThat(CommandPalette.score("printer", prefs)).isPositive();
    assertThat(CommandPalette.score("move", move))
        .isGreaterThan(CommandPalette.score("move", status));
    assertThat(CommandPalette.score("zzq", move)).isZero();
    assertThat(CommandPalette.score("item move", move)).isPositive();
  }
}
