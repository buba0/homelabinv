package dev.homelabinv.desktop.views;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.filter.ViewService.Input;
import dev.homelabinv.core.filter.ViewService.Kind;
import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.filter.FilterHost;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Color;
import java.awt.Component;
import java.awt.Window;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/**
 * Entry points of the saved-views UI (FILTERS.md 5) that the filter bar, the sidebar, the menus and
 * Manage Views call. Every database call runs off the EDT; after a change the {@link #onChanged}
 * listeners (the main window's sidebar and menus) reload.
 */
public final class ViewsUi {
  private ViewsUi() {}

  private static final List<Runnable> CHANGED = new CopyOnWriteArrayList<>();
  private static volatile Consumer<View> opener = v -> {};

  /** Colours a view can have (5.2): stored key → dot colour, in rainbow order. */
  public static final Map<String, Color> COLOURS = colours();

  private static Map<String, Color> colours() {
    Map<String, Color> m = new java.util.LinkedHashMap<>();
    m.put("red", new Color(0xdc2626));
    m.put("orange", new Color(0xea580c));
    m.put("yellow", new Color(0xca8a04));
    m.put("green", new Color(0x16a34a));
    m.put("blue", new Color(0x2563eb));
    m.put("purple", new Color(0x9333ea));
    m.put("grey", new Color(0x6b7280));
    return java.util.Collections.unmodifiableMap(m);
  }

  /** The dot colour of a view, or null. */
  public static Color colour(String key) {
    return key == null ? null : COLOURS.get(key.toLowerCase(Locale.ROOT));
  }

  // ------------------------------------------------------------------ hooks

  /** Runs {@code r} on the EDT after any view was saved, deleted, pinned or reordered. */
  public static void onChanged(Runnable r) {
    CHANGED.add(r);
  }

  public static void removeOnChanged(Runnable r) {
    CHANGED.remove(r);
  }

  /** Tells the listeners that views changed. */
  public static void changed() {
    Runnable fire = () -> CHANGED.forEach(Runnable::run);
    if (SwingUtilities.isEventDispatchThread()) {
      fire.run();
    } else {
      SwingUtilities.invokeLater(fire);
    }
  }

  /**
   * How a view is opened from outside a list (sidebar, shortcuts, Manage Views): the main window.
   */
  public static void onOpen(Consumer<View> open) {
    opener = open;
  }

  /** Opens a view on its screen (sidebar click, Alt+1–9, the palette). */
  public static void open(View v) {
    opener.accept(v);
  }

  // ------------------------------------------------------- filter bar seams

  /** The Views ▾ popup under {@code anchor} (5.1). */
  public static void showMenu(AppContext ctx, FilterHost host, Component anchor) {
    ViewsMenu.show(ctx, host, anchor);
  }

  /** Save (overwrite the open view when allowed) or Save as View… (5.2). */
  public static void save(AppContext ctx, FilterHost host, Component owner, boolean asNew) {
    View open = host.openView();
    String sort = host.sort();
    List<String> columns = host.columns();
    SaveViewDialog.open(
        ctx,
        window(owner),
        new SaveViewDialog.Draft(host.screen(), host.spec(), sort, columns),
        open,
        asNew || open == null,
        v -> {
          host.openView(v);
          // 5.2: parts the view doesn't keep stay as the user has them
          if (v.sort() == null) {
            host.setSort(sort);
          }
          if (v.columns() == null) {
            host.setColumns(columns);
          }
        });
  }

  /** Reverts the open view's changes. */
  public static void revert(FilterHost host) {
    host.openView(host.openView());
  }

  /**
   * Has the list moved away from its open view (5.1 "● Modified")? Only what the view stores is
   * compared: a view without a sort or columns doesn't become modified when those change.
   */
  public static boolean modified(FilterHost host, FilterSpec openSpec) {
    View v = host.openView();
    if (v == null) {
      return false;
    }
    // compare after a JSON round trip, so number types and default options don't count
    if (openSpec != null
        && !Objects.equals(
            FilterSpec.parse(openSpec.json()).root(),
            FilterSpec.parse(host.spec().json()).root())) {
      return true;
    }
    if (v.sort() != null && !Objects.equals(v.sort(), host.sort())) {
      return true;
    }
    return v.columns() != null && !v.columns().isEmpty() && !v.columns().equals(host.columns());
  }

  // ------------------------------------------------------- view operations

  /** Save as New / Duplicate default name, and the input a view would be saved with. */
  public static Input input(View v, FilterSpec spec) {
    return new Input(
        v.id(),
        v.version(),
        v.screen(),
        v.name(),
        spec,
        v.sort(),
        v.columns(),
        v.grouping(),
        v.kind() == Kind.MINE ? v.shared() : v.kind() == Kind.SHARED,
        v.warnWhenNotEmpty(),
        v.notifyWhenFound(),
        v.colour(),
        v.defaultForAll());
  }

  static Input withName(Input in, String name) {
    return new Input(
        in.id(),
        in.version(),
        in.screen(),
        name,
        in.spec(),
        in.sort(),
        in.columns(),
        in.grouping(),
        in.shared(),
        in.warnWhenNotEmpty(),
        in.notifyWhenFound(),
        in.colour(),
        in.defaultForAll());
  }

  /** A copy of {@code in} as a new, private, non-default view called {@code name}. */
  static Input asNew(Input in, String name) {
    return new Input(
        null,
        0,
        in.screen(),
        name,
        in.spec(),
        in.sort(),
        in.columns(),
        in.grouping(),
        false,
        in.warnWhenNotEmpty(),
        in.notifyWhenFound(),
        in.colour(),
        false);
  }

  /** "Name copy", "Name copy 2", … not used by the actor's own views on that screen. */
  static String freeName(ViewService vs, AppContext ctx, String screen, String base) {
    List<String> taken =
        vs.list(ctx.actor(), screen).stream()
            .filter(v -> v.kind() == Kind.MINE)
            .map(v -> v.name().toLowerCase(Locale.ROOT))
            .toList();
    String b = base.length() > 72 ? base.substring(0, 72).trim() : base;
    if (!taken.contains(b.toLowerCase(Locale.ROOT))) {
      return b;
    }
    for (int i = 2; ; i++) {
      String n = b + " " + i;
      if (!taken.contains(n.toLowerCase(Locale.ROOT))) {
        return n;
      }
    }
  }

  /** The Save dialog for a stored view (Manage Views → Edit, sidebar Edit…). */
  public static void edit(AppContext ctx, Component owner, View v) {
    run(
        owner,
        () -> new ViewService(ctx.db()).spec(v),
        spec ->
            SaveViewDialog.open(
                ctx,
                window(owner),
                new SaveViewDialog.Draft(v.screen(), spec, v.sort(), v.columns()),
                v,
                !v.editableBy(ctx.actor()),
                saved -> {}));
  }

  public static void rename(AppContext ctx, Component owner, View v) {
    if (!v.editableBy(ctx.actor())) {
      return;
    }
    Object name =
        JOptionPane.showInputDialog(
            owner, "New name:", "Rename View", JOptionPane.PLAIN_MESSAGE, null, null, v.name());
    if (name == null || name.toString().isBlank() || name.toString().trim().equals(v.name())) {
      return;
    }
    run(
        owner,
        () -> {
          ViewService vs = new ViewService(ctx.db());
          return vs.save(ctx.actor(), withName(input(v, vs.spec(v)), name.toString().trim()));
        },
        saved -> changed());
  }

  public static void duplicate(AppContext ctx, Component owner, View v) {
    run(
        owner,
        () -> {
          ViewService vs = new ViewService(ctx.db());
          String name = freeName(vs, ctx, v.screen(), v.name() + " copy");
          View copy = vs.save(ctx.actor(), asNew(input(v, vs.spec(v)), name));
          if (v.pinned()) {
            vs.pin(ctx.actor(), copy.id(), true);
          }
          return copy;
        },
        copy -> changed());
  }

  /** Share with everyone, or make private again (5.4: editors and admins). */
  public static void toggleShare(AppContext ctx, Component owner, View v) {
    if (!v.editableBy(ctx.actor()) || !ctx.can(Action.EDIT_ITEMS)) {
      return;
    }
    boolean share = !v.shared();
    run(
        owner,
        () -> {
          ViewService vs = new ViewService(ctx.db());
          Input in = input(v, vs.spec(v));
          return vs.save(
              ctx.actor(),
              new Input(
                  in.id(),
                  in.version(),
                  in.screen(),
                  in.name(),
                  in.spec(),
                  in.sort(),
                  in.columns(),
                  in.grouping(),
                  share,
                  in.warnWhenNotEmpty(),
                  in.notifyWhenFound(),
                  in.colour(),
                  in.defaultForAll()));
        },
        saved -> changed());
  }

  public static void pin(AppContext ctx, Component owner, View v, boolean pinned) {
    run(
        owner,
        () -> {
          new ViewService(ctx.db()).pin(ctx.actor(), v.id(), pinned);
          return null;
        },
        x -> changed());
  }

  /** Deletes after asking; a shared view others pinned says how many (5.4). */
  public static void delete(AppContext ctx, Component owner, View v) {
    if (!v.editableBy(ctx.actor())) {
      return;
    }
    run(
        owner,
        () -> v.shared() ? new ViewService(ctx.db()).pinnedByOthers(ctx.actor(), v.id()) : 0,
        others -> {
          String q =
              others > 0
                  ? "\""
                      + v.name()
                      + "\" is shared and "
                      + others
                      + (others == 1 ? " other user has" : " other users have")
                      + " it in the sidebar. Delete it for everyone?"
                  : "Delete the view \"" + v.name() + "\"?";
          if (JOptionPane.showConfirmDialog(
                  owner,
                  q,
                  "Delete View",
                  JOptionPane.OK_CANCEL_OPTION,
                  JOptionPane.WARNING_MESSAGE)
              != JOptionPane.OK_OPTION) {
            return;
          }
          run(
              owner,
              () -> {
                new ViewService(ctx.db()).delete(ctx.actor(), v.id());
                return null;
              },
              x -> changed());
        });
  }

  /** The Manage Views window (5.6). */
  public static void manage(AppContext ctx, Component owner) {
    ManageViewsWindow.open(ctx, window(owner));
  }

  // ------------------------------------------------------------------ helpers

  static <T> void run(Component owner, Callable<T> task, Consumer<T> ok) {
    Background.run(task, ok, e -> ErrorDialog.show(owner, e));
  }

  static Window window(Component c) {
    if (c == null) {
      return null;
    }
    return c instanceof Window w ? w : SwingUtilities.getWindowAncestor(c);
  }
}
