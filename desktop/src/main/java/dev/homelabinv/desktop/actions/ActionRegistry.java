package dev.homelabinv.desktop.actions;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

/**
 * Turns each {@link AppAction} into one shared {@link javax.swing.Action} (SPEC-MENUS 8.1) with
 * NAME, ACCELERATOR_KEY, MNEMONIC_KEY (not on the Mac) and SHORT_DESCRIPTION, and keeps their
 * enabled state current. EDT only.
 */
public final class ActionRegistry {
  /** Client property on a Swing action: its {@link AppAction}. */
  public static final String APP_ACTION = "hlinv.appAction";

  private final UiContext ui;
  private final Map<String, AppAction> actions = new LinkedHashMap<>();
  private final Map<String, SwingAction> swing = new LinkedHashMap<>();
  private final Map<String, Function<UiContext, String>> names = new LinkedHashMap<>();
  private boolean refreshQueued;

  public ActionRegistry(UiContext ui) {
    this.ui = ui;
  }

  public UiContext ui() {
    return ui;
  }

  /** Registers {@code a}; its shortcut is looked up in {@link Shortcuts} under the same id. */
  public Action add(AppAction a) {
    if (actions.containsKey(a.id())) {
      throw new IllegalStateException("Duplicate action " + a.id());
    }
    actions.put(a.id(), a);
    SwingAction s = new SwingAction(a);
    swing.put(a.id(), s);
    s.update();
    return s;
  }

  /** A name that changes with the context ("Lend…" / "Return", "Undo Typing"). */
  public void dynamicName(String id, Function<UiContext, String> name) {
    names.put(id, name);
  }

  public Action get(String id) {
    SwingAction s = swing.get(id);
    if (s == null) {
      throw new IllegalArgumentException("No action " + id);
    }
    return s;
  }

  public AppAction app(String id) {
    return actions.get(id);
  }

  public Collection<AppAction> all() {
    return actions.values();
  }

  public boolean has(String id) {
    return actions.containsKey(id);
  }

  /** Runs action {@code id} now if it is enabled (for Desktop handlers and tests). */
  public void run(String id) {
    SwingAction s = swing.get(id);
    if (s != null) {
      s.actionPerformed(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, id));
    }
  }

  /** Recomputes enabled states and names, coalesced into one invokeLater per burst. */
  public void refresh() {
    if (refreshQueued) {
      return;
    }
    refreshQueued = true;
    SwingUtilities.invokeLater(
        () -> {
          refreshQueued = false;
          refreshNow();
        });
  }

  public void refreshNow() {
    for (SwingAction s : swing.values()) {
      s.update();
    }
  }

  /**
   * Binds the extra keys of every action (all but the primary, which the menu item's accelerator
   * handles) on {@code root}, and every key of actions that are in no menu.
   */
  public void bindKeys(JComponent root, java.util.Set<String> inMenus) {
    for (AppAction a : actions.values()) {
      if (Shortcuts.entry(a.id()) == null) {
        continue;
      }
      List<KeyStroke> keys = new ArrayList<>(Shortcuts.all(a.id()));
      if (inMenus.contains(a.id()) && !keys.isEmpty()) {
        keys.remove(0);
      }
      for (KeyStroke ks : keys) {
        if (scopedToCollections(ks)) {
          continue; // Enter/Delete without modifier only act in tables and trees
        }
        String name = "action:" + a.id() + "#" + ks;
        root.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(ks, name);
        root.getActionMap().put(name, get(a.id()));
      }
    }
  }

  static boolean scopedToCollections(KeyStroke ks) {
    return ks.getModifiers() == 0
        && (ks.getKeyCode() == KeyEvent.VK_ENTER || ks.getKeyCode() == KeyEvent.VK_DELETE);
  }

  /** "Needs the editor role" style tooltip for an action the user's role doesn't allow. */
  static String roleTip(dev.homelabinv.core.domain.Action needs) {
    return "Needs the "
        + dev.homelabinv.core.i18n.Labels.of(needs.minimumRole()).toLowerCase(java.util.Locale.ROOT)
        + " role";
  }

  /** The shared Swing action of one {@link AppAction}. */
  final class SwingAction extends AbstractAction {
    private static final long serialVersionUID = 1L;
    private final transient AppAction a;

    SwingAction(AppAction a) {
      super(a.name());
      this.a = a;
      putValue(APP_ACTION, a);
      putValue("hlinv.id", a.id());
      if (Shortcuts.entry(a.id()) != null) {
        putValue(ACCELERATOR_KEY, Shortcuts.key(a.id()));
      }
      if (a.mnemonic() != 0 && !Shortcuts.mac()) {
        putValue(MNEMONIC_KEY, (int) Character.toUpperCase(a.mnemonic()));
      }
    }

    boolean allowed() {
      return ui.can(a.needs());
    }

    boolean computeEnabled() {
      try {
        return allowed() && a.enabledWhen().test(ui);
      } catch (RuntimeException e) {
        return false;
      }
    }

    void update() {
      Function<UiContext, String> n = names.get(a.id());
      if (n != null) {
        putValue(NAME, n.apply(ui));
      }
      String keys = Shortcuts.entry(a.id()) == null ? "" : Shortcuts.text(Shortcuts.key(a.id()));
      String name = String.valueOf(getValue(NAME));
      putValue(
          SHORT_DESCRIPTION,
          !allowed() ? roleTip(a.needs()) : keys.isEmpty() ? name : name + " (" + keys + ")");
      setEnabled(computeEnabled());
    }

    @Override
    public void actionPerformed(ActionEvent e) {
      // accelerators can fire between refreshes: check again with the current state
      if (!computeEnabled()) {
        update();
        return;
      }
      a.run().accept(ui);
      refresh();
    }
  }
}
