package dev.homelabinv.desktop.frame;

import static dev.homelabinv.desktop.menu.MenuBarFactory.SEP;
import static dev.homelabinv.desktop.menu.MenuBarFactory.item;
import static dev.homelabinv.desktop.menu.MenuBarFactory.sub;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.core.scan.ScanProcessor.Mode;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.desktop.ItemTabs;
import dev.homelabinv.desktop.actions.ActionRegistry;
import dev.homelabinv.desktop.actions.AppAction;
import dev.homelabinv.desktop.actions.AppUndoStack;
import dev.homelabinv.desktop.actions.FocusRoutedAction;
import dev.homelabinv.desktop.actions.FocusRoutedAction.Kind;
import dev.homelabinv.desktop.actions.Shortcuts;
import dev.homelabinv.desktop.actions.ShortcutsWindow;
import dev.homelabinv.desktop.actions.UiContext;
import dev.homelabinv.desktop.dialogs.CategoriesDialog;
import dev.homelabinv.desktop.dialogs.ItemFormDialog;
import dev.homelabinv.desktop.dialogs.LocationDialog;
import dev.homelabinv.desktop.dialogs.MenuDialogs;
import dev.homelabinv.desktop.dialogs.MoveDialog;
import dev.homelabinv.desktop.dialogs.PrintDialog;
import dev.homelabinv.desktop.dialogs.StatusDialog;
import dev.homelabinv.desktop.menu.MenuBarFactory;
import dev.homelabinv.desktop.menu.MenuBarFactory.Check;
import dev.homelabinv.desktop.menu.MenuBarFactory.Dynamic;
import dev.homelabinv.desktop.menu.MenuBarFactory.Entry;
import dev.homelabinv.desktop.menu.MenuBarFactory.Menu;
import dev.homelabinv.desktop.menu.MenuBarFactory.Radio;
import dev.homelabinv.desktop.scan.ScanController;
import dev.homelabinv.desktop.screens.LocationScreen;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import dev.homelabinv.desktop.util.UiState;
import java.awt.Component;
import java.awt.Frame;
import java.awt.GraphicsDevice;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

/**
 * Every command of the main window (SPEC-MENUS 3) as {@link AppAction}s, and the menu bar layout.
 * Menu bar, context menus, toolbar and the shortcut list all use these action objects.
 */
final class MainActions {
  private final MainFrame f;
  private final ActionRegistry r;
  private final AppUndoStack appUndo;

  MainActions(MainFrame f, ActionRegistry r, AppUndoStack appUndo) {
    this.f = f;
    this.r = r;
    this.appUndo = appUndo;
  }

  // ---------------------------------------------------------------- helpers

  private void add(
      String id,
      String name,
      char mn,
      Action needs,
      Predicate<UiContext> when,
      Consumer<UiContext> run) {
    r.add(new AppAction(id, name, mn, needs, when, run));
  }

  private void add(String id, String name, char mn, Action needs, Runnable run) {
    add(id, name, mn, needs, AppAction.always(), c -> run.run());
  }

  private boolean on(UiContext c, String screen) {
    return screen.equals(c.screen());
  }

  private static boolean hasItems(UiContext c) {
    return !c.items().isEmpty();
  }

  private static boolean oneItem(UiContext c) {
    return c.item() != null;
  }

  private Window win() {
    Window w = r.ui().window();
    return w != null ? w : f;
  }

  private void refresh() {
    f.nav().refresh();
    f.reloadLocations();
  }

  private static boolean textFocus(UiContext c) {
    return c.focus() instanceof JTextComponent;
  }

  private static String copy(String s) {
    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null);
    return s;
  }

  // ---------------------------------------------------------------- the actions

  void register() {
    file();
    edit();
    view();
    itemActions();
    scan();
    tools();
    window();
    admin();
    help();
  }

  private void file() {
    add(
        "file.newQuick",
        "New Item…",
        'N',
        Action.EDIT_ITEMS,
        () -> f.newItem(ItemFormDialog.Mode.QUICK));
    add(
        "file.newFull",
        "New Item, Full Form…",
        'F',
        Action.EDIT_ITEMS,
        () -> f.newItem(ItemFormDialog.Mode.FULL));
    add(
        "file.newLocation",
        "New Location…",
        'L',
        Action.EDIT_LOCATIONS,
        AppAction.always(),
        c ->
            LocationDialog.open(
                f,
                f.ctx(),
                null,
                c.location(),
                l -> {
                  f.reloadLocations();
                  f.openLocation(l);
                }));
    add(
        "file.newPurchase",
        "New Purchase…",
        'U',
        Action.EDIT_PURCHASES,
        () -> {
          if (dev.homelabinv.desktop.dialogs.PurchaseDialog.create(f, f.ctx())) {
            refresh();
          }
        });
    add(
        "file.newCategory",
        "New Category…",
        'C',
        Action.EDIT_CATEGORIES,
        () -> dev.homelabinv.desktop.dialogs.NewCategoryDialog.open(f, f.ctx(), m -> refresh()));
    add(
        "file.open",
        "Open by Tag or Code…",
        'O',
        Action.VIEW,
        () -> MenuDialogs.openByCode(f, f.ctx(), f::openItem, f::openLocation));
    add(
        "file.fillLabel",
        "Fill Label…",
        'A',
        Action.EDIT_ITEMS,
        () -> dev.homelabinv.desktop.labels.FillLabelBox.open(f)); // PENDING-LABELS 5.1
    add(
        "file.save",
        "Save",
        'S',
        null,
        c -> saveTarget(c) != null,
        c -> {
          JComponent rp = saveTarget(c);
          if (rp != null && rp.getClientProperty("hlinv.save") instanceof Runnable run) {
            run.run();
          }
        });
    add(
        "file.print",
        "Print Label…",
        'P',
        Action.PRINT_LABELS,
        c -> hasItems(c) || c.location() != null,
        c -> {
          if (!c.items().isEmpty()) {
            PrintDialog.forItems(win(), f.ctx(), c.items());
          } else if (c.location() != null) {
            PrintDialog.forLocation(win(), f.ctx(), c.location());
          }
        });
    // FILTERS 7.2: labels for the current Items filter or a saved view, with the count first
    add(
        "file.printLabelsFor",
        "Print Labels For…",
        'T',
        Action.PRINT_LABELS,
        () -> dev.homelabinv.desktop.views.FilterUses.printLabelsFor(f));
    add(
        "file.importCsv",
        "Import CSV…",
        'I',
        Action.IMPORT_CSV,
        () -> {
          if (dev.homelabinv.desktop.dialogs.CsvImportDialog.open(f, f.ctx())) {
            refresh();
          }
        });
    add(
        "file.exportCsv",
        "Export CSV…",
        'E',
        Action.EXPORT_CSV,
        AppAction.always(),
        c -> {
          // FILTERS 7.2: on Items without a selection (or with "all matching" selected), every
          // filtered row in the list's sort, with the visible columns
          if (on(c, "items") && (c.items().isEmpty() || f.itemsScreen().allMatchingSelected())) {
            f.itemsScreen().exportList();
            return;
          }
          dev.homelabinv.desktop.dialogs.ExtrasDialogs.exportCsv(f, f.ctx(), c.items());
        });
    add(
        "file.backup",
        "Backup Now…",
        'B',
        Action.MANAGE_SETTINGS,
        () -> MenuDialogs.backupNow(f, f.ctx()));
    add(
        "file.close",
        "Close Window",
        'W',
        null,
        c -> c.window() != null && c.window() != f && c.window().isShowing(),
        c -> c.window().dispatchEvent(new WindowEvent(c.window(), WindowEvent.WINDOW_CLOSING)));
    add("file.logout", "Log Out", 'G', null, f::logout);
    add("file.exit", "Exit", 'X', null, f::exit);
  }

  /** The window whose form can be saved: a dialog that put a "hlinv.save" Runnable on its root. */
  private static JComponent saveTarget(UiContext c) {
    Window w = c.window();
    if (w instanceof JDialog d && d.getRootPane().getClientProperty("hlinv.save") != null) {
      return d.getRootPane();
    }
    return null;
  }

  private void edit() {
    add(
        "edit.undo",
        "Undo",
        'U',
        null,
        c -> FocusRoutedAction.enabled(Kind.UNDO).test(c) || !textFocus(c) && appUndo.canUndo(),
        c -> {
          if (FocusRoutedAction.enabled(Kind.UNDO).test(c)) {
            FocusRoutedAction.run(Kind.UNDO).accept(c);
          } else {
            appUndo(true);
          }
        });
    r.dynamicName("edit.undo", c -> undoName(c, true));
    add(
        "edit.redo",
        "Redo",
        'R',
        null,
        c -> FocusRoutedAction.enabled(Kind.REDO).test(c) || !textFocus(c) && appUndo.canRedo(),
        c -> {
          if (FocusRoutedAction.enabled(Kind.REDO).test(c)) {
            FocusRoutedAction.run(Kind.REDO).accept(c);
          } else {
            appUndo(false);
          }
        });
    r.dynamicName("edit.redo", c -> undoName(c, false));
    add(
        "edit.cut",
        "Cut",
        'T',
        null,
        FocusRoutedAction.enabled(Kind.CUT),
        FocusRoutedAction.run(Kind.CUT));
    add(
        "edit.copy",
        "Copy",
        'C',
        null,
        FocusRoutedAction.enabled(Kind.COPY),
        FocusRoutedAction.run(Kind.COPY));
    add(
        "edit.paste",
        "Paste",
        'P',
        null,
        FocusRoutedAction.enabled(Kind.PASTE),
        FocusRoutedAction.run(Kind.PASTE));
    add(
        "edit.copyTag",
        "Asset Tag",
        'A',
        null,
        MainActions::oneItem,
        c -> copy(c.item().assetTag()));
    copyField("edit.copySerial", "Serial Number", 'S', Item::serialNumber);
    copyField("edit.copyHostname", "Hostname", 'H', Item::hostname);
    copyField("edit.copyIp", "IP", 'I', Item::primaryIp);
    add(
        "edit.copyLocation",
        "Location Code",
        'L',
        null,
        c -> oneItem(c) && c.item().locationId() != null || c.location() != null,
        c -> {
          if (c.item() == null && c.location() != null) {
            copy(c.location().code());
            return;
          }
          Item i = c.item();
          Background.run(
              () -> new LocationService(f.ctx().db()).get(i.locationId()).code(),
              MainActions::copy,
              e -> ErrorDialog.show(f, e));
        });
    add(
        "edit.copyRows",
        "Rows as Table",
        'R',
        null,
        c -> c.focus() instanceof JTable t && t.getSelectedRowCount() > 0,
        c -> dev.homelabinv.desktop.transfer.RowTransferHandler.copyRows((JTable) c.focus()));
    add(
        "edit.delete",
        "Delete…",
        'D',
        Action.SOFT_DELETE,
        c ->
            !textFocus(c)
                && (Shortcuts.mac() || c.focusInCollection() || on(c, "item") || on(c, "location"))
                && (hasItems(c) || c.location() != null),
        c -> delete(c));
    add(
        "edit.selectAll",
        "Select All",
        'A',
        null,
        FocusRoutedAction.enabled(Kind.SELECT_ALL),
        FocusRoutedAction.run(Kind.SELECT_ALL));
    add("edit.find", "Find…", 'F', Action.VIEW, f::focusSearch);
    add(
        "edit.filter",
        "Find in List",
        'I',
        Action.VIEW,
        c -> listBar(c) != null,
        c -> {
          if (on(c, "items")) {
            f.itemsScreen().focusFilter();
          } else {
            listBar(c).focusText();
          }
        });
    // FILTERS.md 2.5: View → Filter
    add(
        "filter.add",
        "Add Filter…",
        'A',
        Action.VIEW,
        c -> listBar(c) != null,
        c -> listBar(c).addFilter(null));
    add(
        "view.filter.builder",
        "Edit Custom Filter…",
        'E',
        Action.VIEW,
        c -> listBar(c) != null,
        c -> listBar(c).openBuilder());
    add(
        "filter.clear",
        "Clear Filters",
        'C',
        Action.VIEW,
        c -> listBar(c) != null,
        c -> listBar(c).clearAll());
    add(
        "filter.saveView",
        "Save as View…",
        'S',
        Action.VIEW,
        c -> on(c, "items") || (listBar(c) != null && listBar(c).viewsShown()),
        c -> {
          if (on(c, "items")) {
            dev.homelabinv.desktop.views.ViewsUi.save(
                f.ctx(), f.itemsScreen(), f.itemsScreen().panel(), true);
          } else {
            dev.homelabinv.desktop.views.ViewsUi.save(f.ctx(), listBar(c).host(), listBar(c), true);
          }
        });
  }

  /** The filter bar of the list in front (Items or any FILTERS 7.1 screen), or null. */
  private dev.homelabinv.desktop.filter.FilterBar listBar(UiContext c) {
    if (on(c, "items")) {
      return f.itemsScreen().filterBar();
    }
    dev.homelabinv.desktop.frame.Screen s = c.screen() == null ? null : f.nav().screen(c.screen());
    return s instanceof dev.homelabinv.desktop.filter.HasFilterBar h ? h.filterBar() : null;
  }

  private void copyField(String id, String name, char mn, Function<Item, String> field) {
    add(
        id,
        name,
        mn,
        null,
        c -> oneItem(c) && field.apply(c.item()) != null && !field.apply(c.item()).isBlank(),
        c -> copy(field.apply(c.item())));
  }

  private String undoName(UiContext c, boolean undo) {
    String text = FocusRoutedAction.undoName(c, undo);
    if (text != null) {
      return text;
    }
    if (!textFocus(c)) {
      String app = undo ? appUndo.undoName() : appUndo.redoName();
      if (app != null) {
        return app;
      }
    }
    return undo ? "Undo" : "Redo";
  }

  private void appUndo(boolean undo) {
    AppUndoStack.Entry e = undo ? appUndo.popUndo() : appUndo.popRedo();
    if (e == null) {
      return;
    }
    Background.run(
        () -> {
          (undo ? e.undo() : e.redo()).run();
          return null;
        },
        x -> {
          if (undo) {
            appUndo.undone(e);
          } else {
            appUndo.redone(e);
          }
          refresh();
          r.refresh();
        },
        ex -> {
          ErrorDialog.show(f, ex);
          r.refresh();
        });
  }

  private void delete(UiContext c) {
    if (on(c, "item")) {
      f.itemScreen().deleteItem();
    } else if (on(c, "items")) {
      f.itemsScreen().deleteSelected();
    } else if (on(c, "location")
        && f.nav().screen("location") instanceof LocationScreen ls
        && c.items().isEmpty()) {
      ls.deleteLocation();
    } else if (!c.items().isEmpty()) {
      List<Item> sel = c.items();
      if (JOptionPane.showConfirmDialog(
              f,
              "Delete " + sel.size() + " item(s)? Admins can restore them for 30 days.",
              "Delete",
              JOptionPane.YES_NO_OPTION,
              JOptionPane.WARNING_MESSAGE)
          != JOptionPane.YES_OPTION) {
        return;
      }
      var s = new dev.homelabinv.core.service.ItemService(f.ctx().db());
      Background.run(
          () -> {
            for (Item i : sel) {
              s.delete(f.ctx().actor(), i.id(), i.version());
            }
            return null;
          },
          x -> {
            dev.homelabinv.desktop.actions.ItemUndo.deleted(f.ctx(), sel); // SPEC-MENUS 6.4
            refresh();
          },
          e -> ErrorDialog.show(f, e));
    }
  }

  static final String[][] SCREENS = {
    {"dashboard", "Dashboard"},
    {"items", "Items"},
    {"pendingLabels", "Pending Labels"},
    {"locations", "Locations"},
    {"maintenance", "Maintenance"},
    {"loans", "Loans"},
    {"stock", "Stock"},
    {"purchases", "Purchases"},
    {"labels", "Labels and Printing"},
    {"activity", "Activity"},
    {"reports", "Reports"}
  };

  private void view() {
    for (String[] s : SCREENS) {
      add("view." + s[0], s[1], s[1].charAt(0), Action.VIEW, () -> f.nav().go(s[0], null));
    }
    add("view.back", "Back", 'B', null, c -> f.nav().canBack(), c -> f.nav().back());
    add("view.forward", "Forward", 'F', null, c -> f.nav().canForward(), c -> f.nav().forward());
    add("view.up", "Up", 'P', null, c -> f.canUp(), c -> f.up()); // FIXES F-10
    r.dynamicName("view.up", c -> f.upTarget() == null ? "Up" : "Up to " + f.upTarget().name());
    add("view.refresh", "Refresh", 'R', null, f.nav()::refresh);
    for (String mode : new String[] {"Table", "Tree", "Cards"}) {
      add(
          "view.itemsAs" + mode,
          mode,
          mode.charAt(0),
          null,
          c -> on(c, "items"),
          c -> f.itemsScreen().setViewMode(mode));
    }
    add("view.sidebar", "Show Sidebar", 'S', null, f::toggleSidebar);
    add(
        "view.bigger",
        "Bigger Text",
        'G',
        null,
        c -> f.fontSize() < 20,
        c -> f.setFontSize(f.fontSize() + 1));
    add(
        "view.smaller",
        "Smaller Text",
        'M',
        null,
        c -> f.fontSize() > 11,
        c -> f.setFontSize(f.fontSize() - 1));
    add(
        "view.actualSize",
        "Actual Size",
        'A',
        null,
        c -> f.fontSize() != 13,
        c -> f.setFontSize(13));
    add(
        "view.themeLight",
        "Nimbus Light",
        'L',
        null,
        () -> f.saveSetting("ui.theme", "light", "Theme"));
    add(
        "view.themeDark",
        "Nimbus Dark",
        'D',
        null,
        () -> f.saveSetting("ui.theme", "dark", "Theme"));
    for (String s : new String[] {"1.0", "1.25", "1.5", "2.0"}) {
      add("view.scale" + s, s, (char) 0, null, () -> f.saveSetting("ui.scale", s, "UI scale"));
    }
    add(
        "view.manageViews",
        "Manage Views…",
        'M',
        Action.VIEW,
        () -> dev.homelabinv.desktop.views.ViewsUi.manage(f.ctx(), f));
    // FILTERS.md 2.5: the pinned view with shortcut n (Alt+n, ⌥⌘n)
    for (int i = 1; i <= 9; i++) {
      int n = i;
      add(
          "view.view" + n,
          "View " + n,
          (char) 0,
          Action.VIEW,
          c -> viewWithShortcut(n) != null,
          c -> f.openView(viewWithShortcut(n)));
      r.dynamicName(
          "view.view" + n,
          c -> {
            View v = viewWithShortcut(n);
            return v == null
                ? "View " + n + " (no view has this shortcut)"
                : "Open View " + v.name();
          });
    }
    add("view.fullScreen", "Enter Full Screen", 'U', null, this::toggleFullScreen);
    r.dynamicName("view.fullScreen", c -> fullScreen() ? "Exit Full Screen" : "Enter Full Screen");
  }

  private boolean fullScreen() {
    GraphicsDevice d = f.getGraphicsConfiguration().getDevice();
    return d.getFullScreenWindow() == f;
  }

  private void toggleFullScreen() {
    GraphicsDevice d = f.getGraphicsConfiguration().getDevice();
    if (d.isFullScreenSupported()) {
      d.setFullScreenWindow(fullScreen() ? null : f);
    } else {
      f.setExtendedState(f.getExtendedState() ^ Frame.MAXIMIZED_BOTH);
    }
  }

  private void itemActions() {
    add(
        "item.open",
        "Open",
        'O',
        Action.VIEW,
        c -> hasItems(c) && !c.selection().open() && c.focusInCollection(),
        c -> f.openItem(c.items().get(0)));
    add(
        "item.edit",
        "Edit…",
        'E',
        Action.EDIT_ITEMS,
        MainActions::oneItem,
        c -> ItemFormDialog.open(win(), f.ctx(), c.item(), null, i -> refresh()));
    add(
        "item.duplicate",
        "Duplicate…",
        'D',
        Action.EDIT_ITEMS,
        MainActions::oneItem,
        c -> duplicate(c.item()));
    add(
        "item.move",
        "Move…",
        'M',
        Action.EDIT_ITEMS,
        MainActions::hasItems,
        c -> MoveDialog.open(win(), f.ctx(), c.items(), this::refresh));
    add(
        "item.status",
        "Change Status…",
        'S',
        Action.CHANGE_STATUS,
        MainActions::hasItems,
        c -> StatusDialog.open(win(), f.ctx(), c.items(), this::refresh));
    add(
        "item.putInto",
        "Put Into…",
        'I',
        Action.EDIT_ITEMS,
        MainActions::hasItems,
        c -> MenuDialogs.putInto(win(), f.ctx(), c.items(), this::refresh));
    add(
        "item.takeOut",
        "Take Out of Parent",
        'K',
        Action.EDIT_ITEMS,
        c -> hasItems(c) && c.items().stream().anyMatch(i -> i.parentId() != null),
        c -> MenuDialogs.takeOut(win(), f.ctx(), c.items(), this::refresh));
    add(
        "item.lend",
        "Lend…",
        'L',
        Action.EDIT_LOANS,
        MainActions::oneItem,
        c ->
            StatusDialog.open(
                win(),
                f.ctx(),
                List.of(c.item()),
                c.item().status() == Status.LENT_OUT ? null : Status.LENT_OUT,
                this::refresh));
    r.dynamicName(
        "item.lend",
        c -> c.item() != null && c.item().status() == Status.LENT_OUT ? "Return" : "Lend…");
    add(
        "item.stock",
        "Use or Add Stock…",
        'U',
        Action.EDIT_STOCK,
        c -> oneItem(c) && c.item().consumable(),
        c -> MenuDialogs.stock(win(), f.ctx(), c.item(), this::refresh));
    add(
        "item.note",
        "Add Note…",
        'N',
        Action.EDIT_NOTES,
        MainActions::oneItem,
        c -> ItemTabs.editNote(win(), f.ctx(), c.item(), null, f.nav()::refresh));
    add(
        "item.attach",
        "Attach File…",
        'A',
        Action.EDIT_FILES,
        MainActions::oneItem,
        c -> ItemTabs.attachFiles(win(), f.ctx(), c.item(), f.nav()::refresh));
    add(
        "item.addTag",
        "Add Tag…",
        'A',
        Action.EDIT_ITEMS,
        MainActions::hasItems,
        c -> tags(c.items(), true));
    add(
        "item.removeTag",
        "Remove Tag…",
        'R',
        Action.EDIT_ITEMS,
        MainActions::hasItems,
        c -> tags(c.items(), false));
    add(
        "item.showLocation",
        "Show in Location",
        'W',
        Action.VIEW,
        c -> oneItem(c) && c.item().locationId() != null,
        c -> f.showInLocation(c.item()));
    add(
        "item.link",
        "Link to…",
        'K',
        Action.EDIT_ITEMS,
        MainActions::oneItem,
        c ->
            dev.homelabinv.desktop.dialogs.LinkDialog.open(
                win(), f.ctx(), c.item(), this::refresh));
    add(
        "item.history",
        "Show History",
        'H',
        Action.VIEW,
        MainActions::oneItem,
        c -> {
          f.openItem(c.item());
          SwingUtilities.invokeLater(() -> f.itemScreen().showTab("History"));
        });
  }

  /** LABEL-REASSIGN 4.1 / 2.3 / 9.3: the Label ▸ submenu of the Item menu and context menu. */
  private void labelActions() {
    add(
        "item.label.give",
        "Give This Label to Another Item…",
        'G',
        Action.REASSIGN_LABELS,
        MainActions::oneItem,
        c -> dev.homelabinv.desktop.tags.ReassignLabelWindow.giveAway(f, c.item()));
    add(
        "item.label.put",
        "Put an Existing Label on This Item…",
        'E',
        Action.REASSIGN_LABELS,
        MainActions::oneItem,
        c -> dev.homelabinv.desktop.tags.ReassignLabelWindow.putOn(f, c.item()));
    add(
        "item.label.print",
        "Print Label…",
        'P',
        Action.PRINT_LABELS,
        MainActions::hasItems,
        c -> PrintDialog.forItems(win(), f.ctx(), c.items()));
    add(
        "item.label.markPrinted",
        "Mark as Printed",
        'M',
        Action.REASSIGN_LABELS,
        MainActions::hasItems,
        c -> markLabels(c.items(), dev.homelabinv.core.service.TagService.LabelState.PRINTED));
    add(
        "item.label.markMissing",
        "Mark as Missing",
        'I',
        Action.REASSIGN_LABELS,
        MainActions::hasItems,
        c -> markLabels(c.items(), dev.homelabinv.core.service.TagService.LabelState.NONE));
    add(
        "item.label.undoFill",
        "Undo Fill",
        'U',
        Action.EDIT_ITEMS,
        MainActions::oneItem,
        c -> dev.homelabinv.desktop.labels.PendingLabelActions.undoFillOf(f, c.item()));
    add(
        "item.label.history",
        "Code History",
        'H',
        Action.VIEW,
        MainActions::oneItem,
        c -> dev.homelabinv.desktop.tags.CodeHistoryWindow.open(f, c.item().assetTag()));
  }

  private void markLabels(
      List<Item> items, dev.homelabinv.core.service.TagService.LabelState state) {
    List<java.util.UUID> ids = items.stream().map(Item::id).toList();
    dev.homelabinv.desktop.util.Background.run(
        () -> {
          new dev.homelabinv.core.service.TagService(f.ctx().db())
              .markLabel(f.ctx().actor(), ids, state);
          return null;
        },
        x -> refresh(),
        e -> dev.homelabinv.desktop.util.ErrorDialog.show(f, e));
  }

  private void tags(List<Item> items, boolean add) {
    String t =
        JOptionPane.showInputDialog(
            f,
            (add ? "Add" : "Remove") + " tags (comma-separated) on " + items.size() + " item(s)");
    if (t == null || t.isBlank()) {
      return;
    }
    List<String> names = List.of(t.trim().split("\\s*,\\s*"));
    var s = new dev.homelabinv.core.service.ItemService(f.ctx().db());
    Background.run(
        () -> {
          for (Item i : items) {
            if (add) {
              s.addTags(f.ctx().actor(), i.id(), names);
            } else {
              s.removeTags(f.ctx().actor(), i.id(), names);
            }
          }
          return null;
        },
        x -> {
          appUndo.push(
              new AppUndoStack.Entry(
                  add ? "Add Tag" : "Remove Tag",
                  true,
                  () -> {
                    for (Item i : items) {
                      if (add) {
                        s.removeTags(f.ctx().actor(), i.id(), names);
                      } else {
                        s.addTags(f.ctx().actor(), i.id(), names);
                      }
                    }
                  },
                  () -> {
                    for (Item i : items) {
                      if (add) {
                        s.addTags(f.ctx().actor(), i.id(), names);
                      } else {
                        s.removeTags(f.ctx().actor(), i.id(), names);
                      }
                    }
                  }));
          refresh();
        },
        e -> ErrorDialog.show(f, e));
  }

  private void duplicate(Item template) {
    Background.run(
        () ->
            template.locationId() == null
                ? null
                : new LocationService(f.ctx().db()).get(template.locationId()),
        loc ->
            ItemFormDialog.open(
                win(), f.ctx(), null, loc, i -> refresh(), ItemFormDialog.Mode.FULL, template),
        e -> ErrorDialog.show(f, e));
  }

  static final Mode[] SCAN_MODES = {
    Mode.VIEW,
    Mode.MOVE,
    Mode.STATUS,
    Mode.CHECKOUT,
    Mode.PARENT,
    Mode.STOCK,
    Mode.PRINT,
    Mode.AUDIT,
    Mode.LINK,
    Mode.FILL,
    Mode.TAG_PLACE
  };

  static String modeId(Mode m) {
    return "scan.mode." + m.name().toLowerCase(java.util.Locale.ROOT);
  }

  private void scan() {
    add("scan.focus", "Go to Scan Field", 'G', null, f::focusScanField);
    for (Mode m : SCAN_MODES) {
      if (m == Mode.AUDIT) {
        add(
            modeId(m),
            "Audit Mode",
            'A',
            Action.RUN_AUDITS,
            c -> auditWindow() != null,
            c -> auditWindow().toFront());
      } else if (m == Mode.LINK) {
        add(modeId(m), "Link Mode", 'K', Action.EDIT_ITEMS, () -> f.setScanMode(m));
      } else if (m == Mode.FILL) {
        // PENDING-LABELS 6.1
        add(modeId(m), "Fill Mode", 'F', Action.EDIT_ITEMS, () -> f.setScanMode(m));
      } else if (m == Mode.TAG_PLACE) {
        // PENDING-LABELS 6.2
        add(modeId(m), "Tag & Place Mode", 'T', Action.EDIT_ITEMS, () -> f.setScanMode(m));

      } else {
        add(modeId(m), m.label() + " Mode", m.label().charAt(0), null, () -> f.setScanMode(m));
      }
    }
    add(
        "scan.reassignMode",
        "Reassign Mode",
        'R',
        Action.REASSIGN_LABELS,
        () -> dev.homelabinv.desktop.tags.ReassignScanMode.toggle(f));
    add(
        "scan.startAudit",
        "Start Audit Here…",
        'S',
        Action.RUN_AUDITS,
        c -> c.location() != null,
        c -> dev.homelabinv.desktop.scan.AuditDialog.start(f, c.location()));
    // FILTERS 7.2: expected items = a filter's result instead of a location
    add(
        "scan.auditFromFilter",
        "New Audit from Filter…",
        'N',
        Action.RUN_AUDITS,
        () -> dev.homelabinv.desktop.views.FilterUses.auditFromFilter(f));
    add(
        "scan.undo",
        "Undo Last Scan",
        'U',
        Action.EDIT_ITEMS,
        c -> ScanController.of(f).processor().mode() == Mode.MOVE,
        c -> ScanController.of(f).undo());
    add(
        "scan.sounds",
        "Scan Sounds",
        'O',
        null,
        () -> {
          dev.homelabinv.desktop.scan.Beeper.enabled = !dev.homelabinv.desktop.scan.Beeper.enabled;
          UiState.putBool("scan.sounds", dev.homelabinv.desktop.scan.Beeper.enabled);
          UiState.save();
        });
  }

  private static Window auditWindow() {
    for (Window w : Window.getWindows()) {
      if (w instanceof dev.homelabinv.desktop.scan.AuditDialog && w.isShowing()) {
        return w;
      }
    }
    return null;
  }

  private void tools() {
    labelActions();
    add(
        "tools.reassignLabel",
        "Reassign Label…",
        'R',
        Action.REASSIGN_LABELS,
        () -> dev.homelabinv.desktop.tags.ReassignLabelWindow.open(f));
    add(
        "tools.swapLabels",
        "Swap Labels…",
        'W',
        Action.REASSIGN_LABELS,
        () -> dev.homelabinv.desktop.tags.SwapLabelsDialog.open(f));
    add("tools.printQueue", "Print Queue", 'Q', Action.VIEW, () -> f.showLabelsTab("Queue"));
    add(
        "tools.printNewLabels",
        "Print New Labels…",
        'N',
        Action.EDIT_ITEMS,
        () -> dev.homelabinv.desktop.labels.PrintNewLabelsDialog.open(f, f.ctx())); // PENDING 3.1
    add(
        "tools.categories",
        "Categories and Fields…",
        'C',
        Action.EDIT_ITEMS,
        () -> CategoriesDialog.open(f, f.ctx()));
    add(
        "tools.templates",
        "Label Templates",
        'T',
        Action.MANAGE_LABEL_TEMPLATES,
        () -> f.showLabelsTab("Templates"));
    add(
        "tools.printers",
        "Printers",
        'P',
        Action.MANAGE_PRINTERS,
        () -> f.showLabelsTab("Printers"));
    add("tools.agents", "Agents", 'A', Action.VIEW, () -> f.showLabelsTab("Agents"));
    add(
        "tools.testPrint",
        "Test Print…",
        'E',
        Action.PRINT_LABELS,
        () -> MenuDialogs.testPrint(f, f.ctx()));
    add(
        "tools.smart",
        "Import SMART Data…",
        'S',
        Action.EDIT_ITEMS,
        () -> dev.homelabinv.desktop.dialogs.ExtrasDialogs.smartImport(f, f.ctx()));
    add(
        "help.checkUpdates",
        "Check for Updates…",
        'U',
        Action.VIEW,
        () ->
            dev.homelabinv.desktop.update.UpdateDialog.checkNow(
                f, dev.homelabinv.desktop.update.DesktopUpdates.get(f.ctx().db())));
  }

  private void window() {
    add(
        "window.minimize",
        "Minimize",
        'M',
        null,
        c -> c.window() instanceof Frame,
        c -> ((Frame) c.window()).setExtendedState(Frame.ICONIFIED));
    add(
        "window.zoom",
        "Zoom",
        'Z',
        null,
        c -> c.window() instanceof Frame,
        c -> {
          Frame fr = (Frame) c.window();
          fr.setExtendedState(fr.getExtendedState() ^ Frame.MAXIMIZED_BOTH);
        });
    add(
        "window.front",
        "Bring All to Front",
        'B',
        null,
        () -> {
          for (Window w : Window.getWindows()) {
            if (w.isShowing()) {
              w.toFront();
            }
          }
        });
  }

  private List<JComponent> windowList() {
    List<JComponent> out = new ArrayList<>();
    Window active = javax.swing.FocusManager.getCurrentManager().getActiveWindow();
    for (Window w : Window.getWindows()) {
      if (!w.isShowing() || w instanceof javax.swing.JWindow) {
        continue;
      }
      if (w instanceof JDialog d && d.isModal()) {
        continue;
      }
      String title = w instanceof Frame fr ? fr.getTitle() : ((JDialog) w).getTitle();
      JRadioButtonMenuItem it = new JRadioButtonMenuItem(title, w == active);
      it.addActionListener(
          e -> {
            if (w instanceof Frame fr && (fr.getExtendedState() & Frame.ICONIFIED) != 0) {
              fr.setExtendedState(fr.getExtendedState() & ~Frame.ICONIFIED);
            }
            w.toFront();
            w.requestFocus();
          });
      out.add(it);
    }
    return out;
  }

  private void admin() {
    add(
        "admin.users",
        "Users and Roles",
        'U',
        Action.MANAGE_USERS,
        () -> dev.homelabinv.desktop.screens.UsersDialog.open(f, f.ctx()));
    add(
        "admin.settings",
        "Settings…",
        'S',
        Action.VIEW,
        () -> dev.homelabinv.desktop.dialogs.SettingsWindow.open(f, f.ctx(), null));
    add(
        "admin.deleted",
        "Deleted Items",
        'D',
        Action.RESTORE_OR_PURGE,
        () -> MenuDialogs.deletedItems(f, f.ctx(), this::refresh));
    add(
        "admin.dbStatus",
        "Database Status",
        'B',
        Action.MANAGE_SETTINGS,
        () -> MenuDialogs.databaseStatus(f, f.ctx()));
    add(
        "admin.migrate",
        "Migrate Database…",
        'M',
        Action.MANAGE_SETTINGS,
        () ->
            dev.homelabinv.desktop.dialogs.MigrateDialog.show(f, f.ctx().cfg(), f.ctx().schema()));
    add(
        "admin.webhooks",
        "Webhooks…",
        'W',
        Action.MANAGE_WEBHOOKS,
        () -> dev.homelabinv.desktop.dialogs.ExtrasDialogs.webhooks(f, f.ctx()));
    add(
        "admin.notifications",
        "Notifications…",
        'N',
        Action.MANAGE_NOTIFICATIONS,
        () -> dev.homelabinv.desktop.dialogs.NotificationSettingsDialog.open(f, f.ctx()));
  }

  private void help() {
    add("help.shortcuts", "Keyboard Shortcuts", 'K', null, () -> ShortcutsWindow.open(f, r));
    add("help.search", "Search Commands…", 'S', null, () -> CommandPalette.open(f, "")); // F-11
    add(
        "help.whatsNew",
        "What's New in " + dev.homelabinv.core.update.AppVersion.current().version(),
        'W',
        null,
        () -> MenuDialogs.whatsNew(f));
    add("help.logFolder", "Open Log Folder", 'L', null, () -> MenuDialogs.openLogFolder(f));
    add(
        "help.diagnostics",
        "Copy Diagnostics",
        'D',
        null,
        () -> MenuDialogs.copyDiagnostics(f, f.lastStatus()));
    add("help.about", "About HomelabInv", 'A', null, f::showAbout);
  }

  // ---------------------------------------------------------------- the menu bar (section 3)

  List<Menu> menus() {
    boolean mac = Shortcuts.mac();
    List<Menu> menus = new ArrayList<>();
    List<Entry> file =
        new ArrayList<>(
            List.of(
                item("file.newQuick"),
                item("file.newFull"),
                item("file.newLocation"),
                item("file.newPurchase"),
                item("file.newCategory"),
                SEP,
                item("file.open"),
                item("file.fillLabel"),
                item("file.save"),
                item("file.print"),
                item("file.printLabelsFor"),
                SEP,
                item("file.importCsv"),
                item("file.exportCsv"),
                item("file.backup"),
                SEP,
                item("file.close"),
                item("file.logout")));
    if (!mac) {
      file.add(item("file.exit"));
    }
    file.addAll(extensions("File"));
    menus.add(new Menu("File", 'F', file));
    menus.add(
        new Menu(
            "Edit",
            'E',
            List.of(
                item("edit.undo"),
                item("edit.redo"),
                SEP,
                item("edit.cut"),
                item("edit.copy"),
                item("edit.paste"),
                sub(
                    "Copy Special",
                    'S',
                    item("edit.copyTag"),
                    item("edit.copySerial"),
                    item("edit.copyHostname"),
                    item("edit.copyIp"),
                    item("edit.copyLocation"),
                    SEP,
                    item("edit.copyRows")),
                item("edit.delete"),
                SEP,
                item("edit.selectAll"),
                SEP,
                item("edit.find"))));
    List<Entry> view = new ArrayList<>();
    for (String[] s : SCREENS) {
      view.add(item("view." + s[0]));
    }
    view.add(SEP);
    view.add(
        new MenuBarFactory.Sub(
            "Views", 'V', List.of(new Dynamic(this::pinnedViews), SEP, item("view.manageViews"))));
    view.add(
        new MenuBarFactory.Sub(
            "Filter",
            'E',
            List.of(
                item("edit.filter"),
                item("filter.add"),
                item("view.filter.builder"),
                item("filter.clear"),
                SEP,
                item("filter.saveView"))));
    view.add(SEP);
    view.add(item("view.back"));
    view.add(item("view.forward"));
    view.add(item("view.up"));
    view.add(item("view.refresh"));
    view.add(SEP);
    view.add(
        new MenuBarFactory.Sub(
            "Items As",
            'I',
            List.of(
                new Radio(
                    List.of("view.itemsAsTable", "view.itemsAsTree", "view.itemsAsCards"),
                    () -> "view.itemsAs" + f.itemsScreen().viewMode()))));
    view.add(new Check("view.sidebar", f::sidebarShown));
    view.add(SEP);
    view.add(item("view.bigger"));
    view.add(item("view.smaller"));
    view.add(item("view.actualSize"));
    view.add(
        new MenuBarFactory.Sub(
            "Theme",
            'T',
            List.of(
                new Radio(
                    List.of("view.themeLight", "view.themeDark"),
                    () ->
                        "dark".equalsIgnoreCase(f.ctx().cfg().get("ui.theme", "light"))
                            ? "view.themeDark"
                            : "view.themeLight"))));
    if (Shortcuts.os() == Shortcuts.Os.LINUX) {
      view.add(
          new MenuBarFactory.Sub(
              "UI Scale",
              'C',
              List.of(
                  new Radio(
                      List.of("view.scale1.0", "view.scale1.25", "view.scale1.5", "view.scale2.0"),
                      () -> "view.scale" + f.ctx().cfg().get("ui.scale", "1.0")))));
    }
    view.add(SEP);
    view.add(item("view.fullScreen"));
    view.addAll(extensions("View"));
    menus.add(new Menu("View", 'V', view));
    menus.add(
        new Menu(
            "Item",
            'I',
            List.of(
                item("item.open"),
                item("item.edit"),
                item("item.duplicate"),
                item("item.move"),
                item("item.status"),
                item("item.putInto"),
                item("item.takeOut"),
                item("item.lend"),
                item("item.stock"),
                SEP,
                item("item.note"),
                item("item.attach"),
                sub("Tags", 'G', item("item.addTag"), item("item.removeTag")),
                item("item.link"),
                SEP,
                item("item.showLocation"),
                item("item.history"),
                SEP,
                item("file.print"),
                sub(
                    "Label",
                    'B',
                    item("item.label.give"),
                    item("item.label.put"),
                    SEP,
                    item("item.label.print"),
                    item("item.label.markPrinted"),
                    item("item.label.markMissing"),
                    SEP,
                    item("item.label.undoFill"),
                    item("item.label.history")))));
    List<String> modeIds = new ArrayList<>();
    for (Mode m : SCAN_MODES) {
      modeIds.add(modeId(m));
    }
    menus.add(
        new Menu(
            "Scan",
            'S',
            List.of(
                item("scan.focus"),
                SEP,
                new Radio(modeIds, () -> modeId(ScanController.of(f).processor().mode())),
                SEP,
                new Check(
                    "scan.reassignMode",
                    () -> dev.homelabinv.desktop.tags.ReassignScanMode.active(f)),
                SEP,
                item("scan.startAudit"),
                item("scan.auditFromFilter"),
                item("scan.undo"),
                new Check("scan.sounds", () -> dev.homelabinv.desktop.scan.Beeper.enabled))));
    List<Entry> tools =
        new ArrayList<>(
            List.of(
                item("tools.reassignLabel"),
                item("tools.swapLabels"),
                SEP,
                item("tools.printQueue"),
                item("tools.printNewLabels"),
                item("tools.categories"),
                item("tools.templates"),
                item("tools.printers"),
                item("tools.agents"),
                item("tools.testPrint"),
                item("tools.smart")));
    if (!mac) {
      tools.add(SEP);
      tools.add(item("help.checkUpdates"));
    }
    tools.addAll(extensions("Tools"));
    menus.add(new Menu("Tools", 'T', tools));
    List<Entry> window = new ArrayList<>();
    if (mac) {
      window.add(item("window.minimize"));
      window.add(item("window.zoom"));
      window.add(SEP);
      window.add(item("window.front"));
      window.add(SEP);
    }
    window.add(new Dynamic(this::windowList));
    menus.add(new Menu("Window", 'W', window));
    // Categories and Fields moved to Tools (SPEC-MENUS 9.3)
    List<Entry> admin = new ArrayList<>(List.of(item("admin.users")));
    if (!mac) {
      admin.add(item("admin.settings"));
    }
    admin.addAll(
        List.of(
            item("admin.deleted"),
            item("admin.dbStatus"),
            item("admin.migrate"),
            SEP,
            item("admin.webhooks"),
            item("admin.notifications")));
    admin.addAll(extensions("Admin"));
    menus.add(new Menu("Admin", 'A', admin));
    List<Entry> help = new ArrayList<>();
    if (!mac) { // FIXES F-11: an embedded search field; typing opens the palette
      help.add(new Dynamic(this::helpSearchField));
    }
    help.addAll(
        List.of(
            item("help.search"),
            SEP,
            item("help.shortcuts"),
            item("help.whatsNew"),
            SEP,
            item("help.logFolder"),
            item("help.diagnostics")));
    // macOS can't put custom items into the app menu, so Check for Updates stays in Help there
    help.add(SEP);
    help.add(item("help.checkUpdates"));
    if (!mac) {
      help.add(item("help.about"));
    }
    menus.add(new Menu("Help", 'H', help));
    return menus;
  }

  private List<JComponent> helpSearchField() {
    javax.swing.JTextField t = new javax.swing.JTextField(16);
    t.setName("helpSearchField");
    t.setToolTipText("Search commands");
    t.addKeyListener(
        new java.awt.event.KeyAdapter() {
          @Override
          public void keyTyped(java.awt.event.KeyEvent e) {
            char ch = e.getKeyChar();
            if (Character.isISOControl(ch)) {
              return;
            }
            e.consume();
            javax.swing.MenuSelectionManager.defaultManager().clearSelectedPath();
            String text = t.getText() + ch;
            javax.swing.SwingUtilities.invokeLater(() -> CommandPalette.open(f, text));
          }
        });
    return List.of(t);
  }

  /** Menu entries added by later phases through {@link MainFrame#MENU}. */
  private List<Entry> extensions(String menu) {
    List<Entry> out = new ArrayList<>();
    for (MainFrame.MenuEntry m : MainFrame.MENU) {
      if (!m.menu().equals(menu)) {
        continue;
      }
      String id = "ext." + menu + "." + m.label();
      if (!r.has(id)) {
        add(id, m.label(), (char) 0, m.needs(), () -> m.action().accept(f));
      }
      if (out.isEmpty()) {
        out.add(SEP);
      }
      out.add(item(id));
    }
    return out;
  }

  private View viewWithShortcut(int n) {
    for (View v : f.pinnedViews()) {
      if (v.shortcut() != null && v.shortcut() == n) {
        return v;
      }
    }
    return null;
  }

  /** View → Views: pinned views in sidebar order with their Alt+1–9 keys (FILTERS.md 5.3). */
  private List<JComponent> pinnedViews() {
    List<JComponent> out = new ArrayList<>();
    for (View v : f.pinnedViews()) {
      JMenuItem it = new JMenuItem(v.name());
      it.setName("viewsMenu." + v.name());
      if (v.shortcut() != null) {
        // shown only: the key itself is bound once, by the view.view<n> action
        it.setAccelerator(Shortcuts.key("view.view" + v.shortcut()));
      }
      it.addActionListener(e -> f.openView(v));
      out.add(it);
    }
    if (out.isEmpty()) {
      JMenuItem none = new JMenuItem("No pinned views");
      none.setEnabled(false);
      out.add(none);
    }
    return out;
  }

  /** Selects the tab titled {@code title} in the first tabbed pane under {@code c}. */
  static boolean selectTab(Component c, String title) {
    if (c instanceof JTabbedPane t) {
      for (int i = 0; i < t.getTabCount(); i++) {
        if (t.getTitleAt(i).equals(title)) {
          t.setSelectedIndex(i);
          return true;
        }
      }
    }
    if (c instanceof java.awt.Container k) {
      for (Component child : k.getComponents()) {
        if (selectTab(child, title)) {
          return true;
        }
      }
    }
    return false;
  }
}
