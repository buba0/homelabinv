package dev.homelabinv.desktop.actions;

import dev.homelabinv.core.domain.Action;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * One command of the app (SPEC-MENUS 8.1). The menu bar, context menus, toolbar buttons and the
 * shortcut list all use the same {@link javax.swing.Action} made from it by {@link ActionRegistry}.
 * The shortcut comes from {@link Shortcuts} under the same id.
 *
 * @param id "item.move"
 * @param name "Move…"
 * @param mnemonic 'M' (ignored on the Mac), or 0
 * @param needs the permission it needs (SPEC 14.3), or {@code null} for everyone
 * @param enabledWhen selection, focus, screen; the role check is separate
 * @param run what it does
 */
public record AppAction(
    String id,
    String name,
    char mnemonic,
    Action needs,
    Predicate<UiContext> enabledWhen,
    Consumer<UiContext> run) {

  /** Always enabled (role permitting). */
  public static Predicate<UiContext> always() {
    return c -> true;
  }
}
