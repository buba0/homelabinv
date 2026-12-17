package dev.homelabinv.desktop.actions;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.desktop.AppContext;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.util.List;
import javax.swing.JList;
import javax.swing.JTable;
import javax.swing.JTree;

/**
 * What the actions look at to decide whether they are enabled and what they act on (SPEC-MENUS
 * 8.1): the app context (user and role), the window in front, the focus owner, the selection and
 * the screen showing. A live view: every call reads the current state.
 */
public class UiContext {
  /** The main window's side of the context. */
  public interface Host {
    AppContext ctx();

    /** Id of the screen showing ("items", "item", "location", …). */
    String screen();

    Window window();
  }

  private final Host host;

  public UiContext(Host host) {
    this.host = host;
  }

  public Host host() {
    return host;
  }

  public AppContext ctx() {
    return host.ctx();
  }

  public boolean can(Action a) {
    return a == null || host.ctx().can(a);
  }

  public String screen() {
    return host.screen();
  }

  public Window window() {
    Window w = KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
    return w != null ? w : host.window();
  }

  /** The permanent focus owner, or {@code null}. */
  public Component focus() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
  }

  /** Focus is in a table, list or tree (Enter opens, Delete deletes). */
  public boolean focusInCollection() {
    Component c = focus();
    return c instanceof JTable || c instanceof JTree || c instanceof JList;
  }

  public Selection selection() {
    return SelectionBus.current();
  }

  public List<Item> items() {
    return selection().items();
  }

  /** The one selected or open item, or {@code null}. */
  public Item item() {
    return selection().one();
  }

  public Location location() {
    return selection().location();
  }
}
