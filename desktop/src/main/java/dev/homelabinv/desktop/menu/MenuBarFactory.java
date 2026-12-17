package dev.homelabinv.desktop.menu;

import dev.homelabinv.desktop.actions.ActionRegistry;
import dev.homelabinv.desktop.actions.Shortcuts;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.AbstractButton;
import javax.swing.Action;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;

/**
 * Builds menu bars and context menus from the shared actions (SPEC-MENUS 3, 4.2, 7). A layout is
 * plain data, so every frame can get its own {@link JMenuBar} built from the same action objects.
 * Items that don't apply are disabled, never hidden.
 */
public final class MenuBarFactory {
  /** One entry of a menu. */
  public sealed interface Entry permits Item, Separator, Sub, Check, Radio, Dynamic {}

  /** A menu item running action {@code id}. */
  public record Item(String id) implements Entry {}

  /** A separator. */
  public record Separator() implements Entry {}

  /** A submenu. */
  public record Sub(String title, char mnemonic, List<Entry> entries) implements Entry {}

  /** A checkbox item; {@code selected} is read each time the menu opens. */
  public record Check(String id, Supplier<Boolean> selected) implements Entry {}

  /** A group of radio items; {@code selected} names the id that is on. */
  public record Radio(List<String> ids, Supplier<String> selected) implements Entry {}

  /** Items rebuilt each time the menu opens (saved views, window list). */
  public record Dynamic(Supplier<List<JComponent>> items) implements Entry {}

  /** A top-level menu. */
  public record Menu(String title, char mnemonic, List<Entry> entries) {}

  public static final Separator SEP = new Separator();

  private MenuBarFactory() {}

  public static Item item(String id) {
    return new Item(id);
  }

  public static Sub sub(String title, char mnemonic, Entry... entries) {
    return new Sub(title, mnemonic, List.of(entries));
  }

  /** Builds a menu bar from {@code menus}; menus refresh the registry when they open. */
  public static JMenuBar create(ActionRegistry r, List<Menu> menus) {
    JMenuBar bar = new JMenuBar();
    bar.setName("menuBar");
    for (Menu m : menus) {
      JMenu menu = new JMenu(m.title());
      menu.setName("menu." + m.title());
      if (!Shortcuts.mac() && m.mnemonic() != 0) {
        menu.setMnemonic(m.mnemonic());
      }
      List<Runnable> onOpen = new ArrayList<>();
      fill(r, menu.getPopupMenu(), m.entries(), onOpen);
      menu.addMenuListener(
          new MenuListener() {
            @Override
            public void menuSelected(MenuEvent e) {
              r.refreshNow();
              onOpen.forEach(Runnable::run);
            }

            @Override
            public void menuDeselected(MenuEvent e) {}

            @Override
            public void menuCanceled(MenuEvent e) {}
          });
      bar.add(menu);
    }
    return bar;
  }

  /** A context menu (SPEC-MENUS 7) from the same actions; refreshed when it opens. */
  public static JPopupMenu popup(ActionRegistry r, List<Entry> entries) {
    JPopupMenu p = new JPopupMenu();
    p.setName("contextMenu");
    List<Runnable> onOpen = new ArrayList<>();
    fill(r, p, entries, onOpen);
    p.addPopupMenuListener(
        new javax.swing.event.PopupMenuListener() {
          @Override
          public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) {
            r.refreshNow();
            onOpen.forEach(Runnable::run);
          }

          @Override
          public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) {}

          @Override
          public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) {}
        });
    return p;
  }

  /** Every action id used by {@code menus} (their primary keys come from the accelerators). */
  public static Set<String> ids(List<Menu> menus) {
    Set<String> out = new HashSet<>();
    for (Menu m : menus) {
      collect(m.entries(), out);
    }
    return out;
  }

  private static void collect(List<Entry> entries, Set<String> out) {
    for (Entry e : entries) {
      switch (e) {
        case Item i -> out.add(i.id());
        case Check c -> out.add(c.id());
        case Radio ra -> out.addAll(ra.ids());
        case Sub s -> collect(s.entries(), out);
        default -> {}
      }
    }
  }

  private static void fill(
      ActionRegistry r, JPopupMenu menu, List<Entry> entries, List<Runnable> onOpen) {
    for (Entry e : entries) {
      switch (e) {
        case Item i -> menu.add(menuItem(r.get(i.id())));
        case Separator s -> menu.addSeparator();
        case Sub s -> {
          JMenu sub = new JMenu(s.title());
          if (!Shortcuts.mac() && s.mnemonic() != 0) {
            sub.setMnemonic(s.mnemonic());
          }
          List<Runnable> subOpen = new ArrayList<>();
          fill(r, sub.getPopupMenu(), s.entries(), subOpen);
          onOpen.addAll(subOpen);
          menu.add(sub);
        }
        case Check c -> {
          JCheckBoxMenuItem it = new JCheckBoxMenuItem(r.get(c.id()));
          it.setName("menuItem." + c.id());
          it.setToolTipText(null);
          onOpen.add(() -> it.setSelected(Boolean.TRUE.equals(c.selected().get())));
          menu.add(it);
        }
        case Radio ra -> {
          ButtonGroup g = new ButtonGroup();
          List<JRadioButtonMenuItem> items = new ArrayList<>();
          for (String id : ra.ids()) {
            JRadioButtonMenuItem it = new JRadioButtonMenuItem(r.get(id));
            it.setName("menuItem." + id);
            g.add(it);
            items.add(it);
            menu.add(it);
          }
          onOpen.add(
              () -> {
                String sel = ra.selected().get();
                for (int k = 0; k < items.size(); k++) {
                  items.get(k).setSelected(ra.ids().get(k).equals(sel));
                }
              });
        }
        case Dynamic d -> {
          int start = menu.getComponentCount();
          List<java.awt.Component> added = new ArrayList<>();
          onOpen.add(
              () -> {
                added.forEach(menu::remove);
                added.clear();
                int at = Math.min(start, menu.getComponentCount());
                for (JComponent c : d.items().get()) {
                  menu.insert(c, at++);
                  added.add(c);
                }
              });
        }
      }
    }
  }

  static JMenuItem menuItem(Action a) {
    JMenuItem it = new JMenuItem(a);
    it.setName("menuItem." + a.getValue("hlinv.id"));
    // the menu shows the shortcut on the right; the tooltip only explains a missing role
    roleTooltip(it, a);
    return it;
  }

  private static void roleTooltip(AbstractButton b, Action a) {
    Function<Action, String> tip =
        x -> {
          String d = (String) x.getValue(Action.SHORT_DESCRIPTION);
          return d != null && d.startsWith("Needs the ") ? d : null;
        };
    b.setToolTipText(tip.apply(a));
    a.addPropertyChangeListener(
        ev -> {
          if (Action.SHORT_DESCRIPTION.equals(ev.getPropertyName())) {
            b.setToolTipText(tip.apply(a));
          }
        });
  }
}
