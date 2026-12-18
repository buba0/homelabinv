package dev.homelabinv.desktop.frame;

import dev.homelabinv.core.db.DbStatus;
import dev.homelabinv.core.db.DbStatusService;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.core.search.GlobalSearch;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.GlobalSearchField;
import dev.homelabinv.desktop.dialogs.ItemFormDialog;
import dev.homelabinv.desktop.screens.ActivityScreen;
import dev.homelabinv.desktop.screens.ItemScreen;
import dev.homelabinv.desktop.screens.ItemsScreen;
import dev.homelabinv.desktop.screens.LocationScreen;
import dev.homelabinv.desktop.screens.PlaceholderScreen;
import dev.homelabinv.desktop.theme.NimbusTheme;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import dev.homelabinv.desktop.util.UiState;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JToolBar;
import javax.swing.KeyStroke;
import javax.swing.Timer;
import javax.swing.text.JTextComponent;
import net.miginfocom.swing.MigLayout;

/**
 * Main window (SPEC 12.3): menu bar, toolbar (back/forward, search, new item), sidebar tree, card
 * centre with history, status bar. Later phases plug in screens, menu items and toolbar buttons
 * through the static registries.
 */
public final class MainFrame extends JFrame {
  /** Sidebar entries in order (FIXES F-09; Mod+1…9 jump to the first nine). */
  public static final List<SidebarNav.Entry> ENTRIES =
      List.of(
          new SidebarNav.Entry("Dashboard", "dashboard", "dashboard", null),
          new SidebarNav.Entry("Items", "items", "item", "INVENTORY"),
          new SidebarNav.Entry("Pending labels", "pendingLabels", "tag", "INVENTORY"),
          new SidebarNav.Entry("Locations", "locations", "location", "INVENTORY"),
          // FILTERS.md 5.3: pinned views go in front of this entry
          new SidebarNav.Entry("Manage views…", "view.manage", "settings", "VIEWS"),
          new SidebarNav.Entry("Maintenance", "maintenance", "wrench", "WORK"),
          new SidebarNav.Entry("Loans", "loans", "loan", "WORK"),
          new SidebarNav.Entry("Stock", "stock", "stock", "WORK"),
          new SidebarNav.Entry("Purchases", "purchases", "tag", "WORK"),
          new SidebarNav.Entry("Labels and Printing", "labels", "print", "LABELS"),
          new SidebarNav.Entry("Activity", "activity", "activity", "INSIGHTS"),
          new SidebarNav.Entry("Reports", "reports", "chart", "INSIGHTS"));

  /** Screens from later phases, by id. */
  public static final Map<String, Function<MainFrame, Screen>> SCREENS = new LinkedHashMap<>();

  /** Menu items from later phases: menu name ("File", "Tools", "Admin", ...) → item factory. */
  public record MenuEntry(
      String menu, String label, Action needs, java.util.function.Consumer<MainFrame> action) {}

  public static final List<MenuEntry> MENU = new ArrayList<>();

  /** Toolbar components from later phases (scan field, print button). */
  public static final List<Function<MainFrame, JComponent>> TOOLBAR = new ArrayList<>();

  /** Status bar components from later phases (scan mode badge, printer status). */
  public static final List<Function<MainFrame, JComponent>> STATUS = new ArrayList<>();

  private final AppContext ctx;
  private final Runnable onLogout;
  private boolean loggingOut;
  private final Navigator nav = new Navigator();
  private final JLabel dbDot = new JLabel("●");
  private final JLabel dbText = new JLabel("Connecting…");
  private final JButton back = new JButton("◀");
  private final JButton forward = new JButton("▶");
  private final JButton up = new JButton("▲");

  /** FIXES F-10: where Up goes from the current place; null when disabled. */
  private UpTarget upTarget;

  private final GlobalSearchField search;
  private final Sidebar sidebar;
  private final JSplitPane split;
  private final ItemsScreen itemsScreen;
  private final ItemScreen itemScreen;
  private DbStatus lastStatus;
  private final dev.homelabinv.desktop.actions.AppUndoStack appUndo =
      dev.homelabinv.desktop.actions.AppUndoStack.SESSION;
  private dev.homelabinv.desktop.actions.ActionRegistry actions;
  private List<View> views = List.of();
  private List<View> pinnedViews = List.of();
  private final transient dev.homelabinv.desktop.views.ViewCounts viewCounts;
  private final transient Runnable viewsChanged = this::reloadViews;
  private int fontSize;
  private int sidebarDivider;

  private static MainFrame instance;

  /** The open main window, or null (for helpers called from dialogs). */
  public static MainFrame instance() {
    return instance;
  }

  public MainFrame(AppContext ctx, Runnable onLogout) {
    super("HomelabInv – " + ctx.user().shownName() + " @ " + ctx.db().host());
    instance = this;
    this.ctx = ctx;
    this.onLogout = onLogout;
    setName("mainFrame");
    setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
    viewCounts = dev.homelabinv.desktop.views.ViewCounts.shared(ctx);
    itemsScreen = new ItemsScreen(ctx, this::openItem, this::reloadViews);
    itemScreen = new ItemScreen(ctx, this::openItem, this::openLocation);
    nav.register(itemsScreen);
    nav.register(itemScreen);
    nav.register(
        new LocationScreen(ctx, this::openItem, this::openLocation, this::reloadLocations));
    nav.register(new ActivityScreen(ctx));
    nav.register(
        new dev.homelabinv.desktop.screens.LocationsScreen(
            ctx, this::openLocation, this::reloadLocations));
    for (SidebarNav.Entry e : ENTRIES) {
      if (nav.screen(e.screen()) == null && !e.screen().equals("view.manage")) {
        Function<MainFrame, Screen> f = SCREENS.get(e.screen());
        nav.register(
            f != null
                ? f.apply(this)
                : new PlaceholderScreen(
                    e.screen(), e.label() + " — coming in a later build phase"));
      }
    }
    SCREENS.forEach(
        (id, f) -> {
          if (nav.screen(id) == null) {
            nav.register(f.apply(this));
          }
        });
    // FILTERS.md 7.3: filter changes on a list are Back / Forward steps
    FilterHistory filterHistory = new FilterHistory(nav);
    for (Screen s : nav.screens().values()) {
      if (s instanceof dev.homelabinv.desktop.filter.HasFilterBar h && h.filterBar() != null) {
        filterHistory.watch(s.id(), h.filterBar());
      }
    }
    search = new GlobalSearchField(new GlobalSearch(ctx.db()));
    search.onOpenItem(this::openItem);
    search.onOpenItemById(id -> nav.go("item", id));
    search.onOpenLabel(code -> dev.homelabinv.desktop.labels.FillWindow.open(this, code));
    search.onOpenLocation(this::openLocation);
    search.onShowAll(q -> nav.go("items", q));
    sidebar =
        new Sidebar(
            ENTRIES,
            (screen, arg) -> {
              if (screen.equals("view.manage")) {
                actions.run("view.manageViews");
              } else {
                nav.go(screen, arg);
              }
            },
            this::dropItems,
            this::dropLocation,
            this::locationPopup,
            () -> actions.run("file.newLocation"));
    installViews();
    JScrollPane sideScroll = new JScrollPane(sidebar);
    sideScroll.setBorder(BorderFactory.createEmptyBorder());
    sideScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, sideScroll, nav.centre());
    // FIXES F-18b pass 2: the sidebar width and its limits follow the text size
    sidebarDivider =
        Math.max(Ui.px(180), Math.min(Ui.px(400), UiState.getInt("main.split", Ui.px(240))));
    split.setDividerLocation(sidebarDivider);
    split.addPropertyChangeListener(
        JSplitPane.DIVIDER_LOCATION_PROPERTY,
        e -> {
          if (sidebar.rail()) {
            return;
          }
          int d = split.getDividerLocation();
          int clamped = Math.max(Ui.px(180), Math.min(Ui.px(400), d));
          if (clamped != d) {
            javax.swing.SwingUtilities.invokeLater(() -> split.setDividerLocation(clamped));
          } else {
            sidebarDivider = d;
          }
        });
    if (UiState.getBool("sidebar.rail", false)) {
      javax.swing.SwingUtilities.invokeLater(this::toggleSidebar);
    }
    timers.add(new Timer(60_000, e -> refreshBadges()));
    // your own icons live in the database: load them now, then pick up other devices' changes
    dev.homelabinv.desktop.util.Background.run(
        () -> {
          dev.homelabinv.desktop.ui.CustomIcons.load(ctx.db());
          dev.homelabinv.desktop.ui.DisplayZone.load(ctx.db());
          return null;
        },
        x -> nav.refresh(),
        e -> {});
    timers.add(
        new Timer(
            60_000,
            e ->
                dev.homelabinv.desktop.util.Background.run(
                    () -> {
                      dev.homelabinv.desktop.ui.CustomIcons.refreshIfChanged(ctx.db());
                      dev.homelabinv.desktop.ui.DisplayZone.load(ctx.db()); // set elsewhere
                      return null;
                    },
                    x -> {},
                    err -> {})));
    nav.onChange(this::navChanged);
    fontSize = ctx.cfg().getInt("ui.font_size", 13);
    dev.homelabinv.desktop.scan.Beeper.enabled = UiState.getBool("scan.sounds", true);
    installActions();
    // bars under the toolbar: Reassign scan mode, scan info bars (LABEL-REASSIGN 5.3, 6.4)
    JPanel north = new JPanel(new BorderLayout());
    north.add(buildToolbar(), BorderLayout.NORTH);
    underToolbar.setLayout(new javax.swing.BoxLayout(underToolbar, javax.swing.BoxLayout.Y_AXIS));
    north.add(underToolbar, BorderLayout.CENTER);
    getContentPane().add(north, BorderLayout.NORTH);
    getContentPane().add(split, BorderLayout.CENTER);
    getContentPane().add(buildStatusBar(), BorderLayout.SOUTH);
    installSlashSearch();
    restoreBounds();
    addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowOpened(WindowEvent e) {
            connect();
            reloadViews();
            reloadLocations();
            nav.go(
                nav.screen("dashboard") instanceof PlaceholderScreen ? "items" : "dashboard", null);
            // LABEL-REASSIGN.md 7.2: once, for admins, after the upgrade
            dev.homelabinv.desktop.tags.LabelPrompt.check(MainFrame.this);
          }

          @Override
          public void windowClosing(WindowEvent e) {
            if (confirmQuit()) { // FIXES F-08: unsaved item windows ask first
              dispose();
            }
          }

          @Override
          public void windowClosed(WindowEvent e) {
            dev.homelabinv.desktop.views.ViewsUi.removeOnChanged(viewsChanged);
            if (loggingOut) {
              return;
            }
            ctx.db().close();
            // the test tasks set hlinv.noExit: a test closing a main window must not end the
            // test JVM (Gradle then reports the shortened run as a success)
            if (!Boolean.getBoolean("hlinv.noExit")) {
              System.exit(0);
            }
          }
        });
    timers.add(new Timer(30_000, e -> connect()));
    timers.forEach(Timer::start);
  }

  private final transient java.util.List<Timer> timers = new java.util.ArrayList<>();

  /**
   * Stops the periodic refreshes (badges, icons, reconnect); tests call it before their DB goes.
   */
  public void stopBackgroundWork() {
    timers.forEach(Timer::stop);
  }

  public AppContext ctx() {
    return ctx;
  }

  public Navigator nav() {
    return nav;
  }

  public void openItem(Item i) {
    nav.go("item", i.id());
  }

  public void openLocation(Location l) {
    nav.go("location", l.id());
  }

  public ItemsScreen itemsScreen() {
    return itemsScreen;
  }

  public ItemScreen itemScreen() {
    return itemScreen;
  }

  /** The item the user is looking at, or the items selected in a table. */
  public List<Item> currentItems() {
    if (nav.current() != null
        && nav.current().screen().equals("item")
        && itemScreen.item() != null) {
      return List.of(itemScreen.item());
    }
    return List.of();
  }

  private void navChanged() {
    back.setEnabled(nav.canBack());
    forward.setEnabled(nav.canForward());
    Screen s = nav.screen(nav.current().screen());
    setTitle("HomelabInv – " + ctx.user().shownName() + " @ " + ctx.db().host());
    s.component().setName("screen." + s.id());
    sidebar.follow(nav.current()); // FIXES B-03
    revealItemLocation();
    computeUp();
    publishSelection();
  }

  /** FILTERS.md 5: views open on their screen; the sidebar's VIEWS group follows changes. */
  private void installViews() {
    dev.homelabinv.desktop.views.ViewsUi.onChanged(viewsChanged);
    dev.homelabinv.desktop.views.ViewsUi.onOpen(this::openView);
    SidebarNav n = sidebar.nav();
    n.onViewPopup(this::viewPopup);
    n.onViewsReordered(
        order ->
            Background.run(
                () -> {
                  new ViewService(ctx.db())
                      .reorder(ctx.actor(), order.stream().map(View::id).toList());
                  return null;
                },
                x -> reloadViews(),
                e -> ErrorDialog.show(this, e)));
  }

  /**
   * Opens a saved view on its screen; a list inside another screen (Batches, the print queue) opens
   * on that screen (FILTERS.md 7.1). Views of lists without a screen open Items.
   */
  public void openView(View v) {
    String id =
        dev.homelabinv.core.filter.Screens.list(v.screen())
            .map(dev.homelabinv.core.filter.ListScreen::nav)
            .orElse(v.screen());
    nav.go(id != null && nav.screen(id) != null ? id : "items", v);
  }

  /** Sidebar right-click on a pinned view (5.3). */
  private void viewPopup(View v, java.awt.event.MouseEvent e) {
    javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
    m.setName("viewPopup");
    boolean editable = v.editableBy(ctx.actor());
    popupItem(m, "Open", true, () -> openView(v));
    popupItem(m, "Edit Filter…", true, () -> editFilter(v));
    popupItem(
        m,
        editable ? "Edit View…" : "Save as New…",
        true,
        () -> dev.homelabinv.desktop.views.ViewsUi.edit(ctx, this, v));
    popupItem(
        m, "Rename…", editable, () -> dev.homelabinv.desktop.views.ViewsUi.rename(ctx, this, v));
    popupItem(
        m, "Duplicate", true, () -> dev.homelabinv.desktop.views.ViewsUi.duplicate(ctx, this, v));
    popupItem(
        m,
        v.shared() ? "Unshare" : "Share",
        editable && ctx.can(Action.EDIT_ITEMS) && v.kind() != ViewService.Kind.BUILTIN,
        () -> dev.homelabinv.desktop.views.ViewsUi.toggleShare(ctx, this, v));
    popupItem(m, "Refresh Count", true, () -> refreshViewCount(v));
    m.addSeparator();
    popupItem(
        m, "Unpin", true, () -> dev.homelabinv.desktop.views.ViewsUi.pin(ctx, this, v, false));
    popupItem(
        m, "Delete…", editable, () -> dev.homelabinv.desktop.views.ViewsUi.delete(ctx, this, v));
    m.show(e.getComponent(), e.getX(), e.getY());
  }

  private static void popupItem(javax.swing.JPopupMenu m, String text, boolean on, Runnable r) {
    javax.swing.JMenuItem it = new javax.swing.JMenuItem(text);
    it.setName("viewPopup." + text);
    it.setEnabled(on);
    it.addActionListener(e -> r.run());
    m.add(it);
  }

  /**
   * "Edit Filter…": opens the view, then the list's filter builder if the filter bar registered one
   * (FILTERS.md 4.1).
   */
  private void editFilter(View v) {
    openView(v);
    javax.swing.SwingUtilities.invokeLater(
        () -> {
          for (String id :
              List.of("view.filter.builder", "view.filter.edit", "edit.customFilter")) {
            if (actions.has(id)) {
              actions.run(id);
              return;
            }
          }
        });
  }

  public void reloadViews() {
    Background.run(
        () -> {
          ViewService vs = new ViewService(ctx.db());
          return List.of(vs.list(ctx.actor(), null), vs.pinned(ctx.actor()));
        },
        lists -> {
          views = List.copyOf(lists.get(0));
          pinnedViews = List.copyOf(lists.get(1));
          for (View v : pinnedViews) {
            // a saved view counts again at once (its filter may have changed)
            View before =
                sidebar.nav().views().stream()
                    .filter(o -> o.id().equals(v.id()))
                    .findFirst()
                    .orElse(null);
            if (before == null || before.version() != v.version()) {
              viewCounts.forget(v.id());
            }
          }
          sidebar.setViews(pinnedViews);
          sidebar.follow(nav.current());
          refreshViewCounts();
          if (actions != null) {
            actions.refresh();
          }
        },
        e -> {});
  }

  /**
   * Sidebar right-click → Refresh Count: counts the view now, even a slow one ("…" is not counted
   * again by itself, 8.6), and shows the number.
   */
  public void refreshViewCount(View v) {
    sidebar
        .nav()
        .setViewCount(v.id(), new dev.homelabinv.desktop.views.ViewCounts.Count(null, false));
    viewCounts.refresh(List.of(v), true, (x, c) -> sidebar.nav().setViewCount(x.id(), c));
  }

  /** Sidebar view badges (5.3): on the refresh event, at most every 10 s per view. */
  public void refreshViewCounts() {
    viewCounts.refresh(pinnedViews, false, (v, c) -> sidebar.nav().setViewCount(v.id(), c));
  }

  public void reloadLocations() {
    Background.run(
        () -> new LocationService(ctx.db()).tree(),
        nodes -> {
          sidebar.setLocations(nodes);
          sidebar.follow(nav.current());
          revealItemLocation();
          refreshBadges();
        },
        e -> {});
  }

  private void dropItems(List<UUID> ids, Location target) {
    ItemMoves.moveTo(this, ids, target, false);
  }

  private void dropLocation(Location moved, Location target) {
    if (!ctx.can(Action.EDIT_LOCATIONS)) {
      return;
    }
    if (JOptionPane.showConfirmDialog(
            this,
            "Move " + moved.code() + " (and everything in it) into " + target.code() + "?",
            "Move location",
            JOptionPane.YES_NO_OPTION)
        != JOptionPane.YES_OPTION) {
      return;
    }
    Background.run(
        () -> new LocationService(ctx.db()).move(ctx.actor(), moved.id(), target.id()),
        l -> {
          reloadLocations();
          nav.refresh();
        },
        e -> ErrorDialog.show(this, e));
  }

  static java.awt.Component findByName(java.awt.Container c, String name) {
    for (java.awt.Component k : c.getComponents()) {
      if (name.equals(k.getName())) {
        return k;
      }
      if (k instanceof java.awt.Container cc) {
        java.awt.Component f = findByName(cc, name);
        if (f != null) {
          return f;
        }
      }
    }
    return null;
  }

  private JToolBar buildToolbar() {
    JToolBar tb = new JToolBar();
    tb.setFloatable(false);
    back.setToolTipText(dev.homelabinv.desktop.actions.Shortcuts.tip("Back", "view.back"));
    forward.setToolTipText(dev.homelabinv.desktop.actions.Shortcuts.tip("Forward", "view.forward"));
    back.addActionListener(e -> nav.back());
    forward.addActionListener(e -> nav.forward());
    back.setEnabled(false);
    forward.setEnabled(false);
    up.setName("upButton");
    up.setEnabled(false);
    up.setToolTipText(dev.homelabinv.desktop.actions.Shortcuts.tip("Up", "view.up"));
    up.addActionListener(e -> up());
    tb.add(back);
    tb.add(forward);
    tb.add(up);
    tb.addSeparator();
    for (Function<MainFrame, JComponent> f : TOOLBAR) {
      tb.add(f.apply(this));
    }
    tb.add(javax.swing.Box.createHorizontalGlue());
    JButton newItem = new JButton("New item");
    newItem.setName("newItemButton");
    newItem.setToolTipText(
        dev.homelabinv.desktop.actions.Shortcuts.tip("New item", "file.newQuick"));
    newItem.setEnabled(ctx.can(Action.EDIT_ITEMS));
    newItem.addActionListener(e -> newItem(ItemFormDialog.Mode.QUICK));
    // FIXES F-18b: BoxLayout stretched both text fields and pushed New item off the edge
    search.setMaximumSize(new java.awt.Dimension(320, search.getPreferredSize().height + 4));
    search.setPreferredSize(new java.awt.Dimension(280, search.getPreferredSize().height));
    tb.add(search);
    tb.addSeparator();
    tb.add(newItem);
    return tb;
  }

  public void newItem() {
    newItem(ItemFormDialog.Mode.QUICK);
  }

  /** File → New Item (quick add) or New Item, Full Form (SPEC-MENUS 3.2). */
  public void newItem(ItemFormDialog.Mode mode) {
    if (!ctx.can(Action.EDIT_ITEMS)) {
      return;
    }
    Location preset = null;
    if (nav.current() != null && nav.current().screen().equals("location")) {
      preset = ((LocationScreen) nav.screen("location")).location();
    }
    ItemFormDialog.open(
        this,
        ctx,
        null,
        preset,
        i -> {
          nav.refresh();
          reloadLocations();
        },
        mode,
        null);
  }

  void saveSetting(String key, String value, String what) {
    Map<String, String> m = new java.util.HashMap<>();
    m.put(key, value);
    if (ctx.cfg().fileExists()) {
      ctx.cfg().save(m);
    }
    applyAppearance(); // theme and scale apply at once
  }

  // ---------------------------------------------------------------- SPEC-MENUS 3, 4, 8

  private void installActions() {
    dev.homelabinv.desktop.actions.UiContext ui =
        new dev.homelabinv.desktop.actions.UiContext(
            new dev.homelabinv.desktop.actions.UiContext.Host() {
              @Override
              public AppContext ctx() {
                return ctx;
              }

              @Override
              public String screen() {
                return nav.current() == null ? "" : nav.current().screen();
              }

              @Override
              public java.awt.Window window() {
                return MainFrame.this;
              }
            });
    actions = new dev.homelabinv.desktop.actions.ActionRegistry(ui);
    MainActions ma = new MainActions(this, actions, appUndo);
    ma.register();
    List<dev.homelabinv.desktop.menu.MenuBarFactory.Menu> menus = ma.menus();
    setJMenuBar(dev.homelabinv.desktop.menu.MenuBarFactory.create(actions, menus));
    actions.bindKeys(getRootPane(), dev.homelabinv.desktop.menu.MenuBarFactory.ids(menus));
    java.beans.PropertyChangeListener focus = e -> actions.refresh();
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .addPropertyChangeListener("permanentFocusOwner", focus);
    java.util.function.Consumer<dev.homelabinv.desktop.actions.Selection> sel =
        x -> actions.refresh();
    dev.homelabinv.desktop.actions.SelectionBus.listen(sel);
    addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosed(WindowEvent e) {
            KeyboardFocusManager.getCurrentKeyboardFocusManager()
                .removePropertyChangeListener("permanentFocusOwner", focus);
            dev.homelabinv.desktop.actions.SelectionBus.unlisten(sel);
          }
        });
    dev.homelabinv.desktop.menu.MacIntegration.install(this, actions);
    watchSelections();
    // FIXES F-12 check: right-click → Edit on a location's items acts on the clicked item
    if (nav.screen("location") instanceof LocationScreen ls) {
      ls.itemsTable()
          .setComponentPopupMenu(
              dev.homelabinv.desktop.menu.MenuBarFactory.popup(
                  actions,
                  List.of(
                      dev.homelabinv.desktop.menu.MenuBarFactory.item("item.open"),
                      dev.homelabinv.desktop.menu.MenuBarFactory.item("item.edit"),
                      dev.homelabinv.desktop.menu.MenuBarFactory.item("item.move"),
                      dev.homelabinv.desktop.menu.MenuBarFactory.item("item.status"),
                      dev.homelabinv.desktop.menu.MenuBarFactory.SEP,
                      dev.homelabinv.desktop.menu.MenuBarFactory.item("file.print"))));
    }
  }

  /** The shared actions of this window (menus, context menus, toolbar). */
  public dev.homelabinv.desktop.actions.ActionRegistry actions() {
    return actions;
  }

  /** App-level undo (SPEC-MENUS 6.4). */
  public dev.homelabinv.desktop.actions.AppUndoStack appUndo() {
    return appUndo;
  }

  /** Screens tell the bus what is selected (SPEC-MENUS 8.1). */
  private void watchSelections() {
    java.awt.Component items = findByName(itemsScreen.component(), "itemsTable");
    if (items != null) {
      JTable t = (JTable) ((JScrollPane) items.getParent().getParent()).getViewport().getView();
      t.getSelectionModel()
          .addListSelectionListener(
              e -> {
                if (!e.getValueIsAdjusting()) {
                  publishSelection();
                }
              });
    }
    itemScreen.onShown(this::publishSelection);
    itemsScreen.onBulkChange(this::publishSelection);
    if (nav.screen("location") instanceof LocationScreen ls) {
      ls.onShown(this::publishSelection);
      // FIXES F-12: selecting another item in a location's list updates the actions' selection
      ls.itemsTable()
          .getSelectionModel()
          .addListSelectionListener(
              e -> {
                if (!e.getValueIsAdjusting()) {
                  publishSelection();
                }
              });
    }
  }

  /** Publishes the current screen's selection. */
  public void publishSelection() {
    String scr = nav.current() == null ? "" : nav.current().screen();
    dev.homelabinv.desktop.actions.Selection s =
        switch (scr) {
          case "item" -> dev.homelabinv.desktop.actions.Selection.openItem(itemScreen.item());
          // FILTERS 7.2: after "Select all N matching" the menus act on every matching item
          case "items" -> dev.homelabinv.desktop.actions.Selection.items(itemsScreen.bulkItems());
          case "location" ->
              nav.screen("location") instanceof LocationScreen ls
                  ? dev.homelabinv.desktop.actions.Selection.location(
                      ls.location(), ls.selectedItems())
                  : dev.homelabinv.desktop.actions.Selection.NONE;
          default -> dev.homelabinv.desktop.actions.Selection.NONE;
        };
    dev.homelabinv.desktop.actions.SelectionBus.publish(s);
  }

  void logout() {
    saveState();
    loggingOut = true;
    dispose();
    onLogout.run();
  }

  void exit() {
    if (confirmQuit()) {
      dispose();
    }
  }

  /** Quit checks (SPEC-MENUS 4.3): scans still waiting for a decision. */
  public boolean confirmQuit() {
    int waiting = dev.homelabinv.desktop.scan.ScanController.of(this).waiting();
    if (waiting > 0
        && JOptionPane.showConfirmDialog(
                this,
                waiting + " scan(s) are still waiting. Quit anyway?",
                "Quit HomelabInv",
                JOptionPane.OK_CANCEL_OPTION)
            != JOptionPane.OK_OPTION) {
      return false;
    }
    // FIXES F-08: one question for every item window with unsaved changes
    List<String> open = dev.homelabinv.desktop.dialogs.ItemFormDialog.unsaved();
    if (!open.isEmpty()
        && JOptionPane.showConfirmDialog(
                this,
                open.size() == 1
                    ? "\"" + open.get(0) + "\" has unsaved changes. Quit anyway?"
                    : open.size() + " item windows have unsaved changes. Quit anyway?",
                "Quit HomelabInv",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE)
            != JOptionPane.OK_OPTION) {
      return false;
    }
    dev.homelabinv.desktop.dialogs.ItemFormDialog.closeAll();
    saveState();
    return true;
  }

  DbStatus lastStatus() {
    return lastStatus;
  }

  /** Every view the user can open, on every screen (command palette). */
  List<View> views() {
    return views;
  }

  /** Pinned views in sidebar order (View → Views, Alt+1–9). */
  public List<View> pinnedViews() {
    return pinnedViews;
  }

  boolean sidebarShown() {
    return !sidebar.rail();
  }

  public Sidebar sidebar() {
    return sidebar;
  }

  /** FIXES F-09: Mod+B switches between the full sidebar and a 48 px icon rail. */
  void toggleSidebar() {
    boolean rail = !sidebar.rail();
    if (rail) {
      sidebarDivider = split.getDividerLocation();
    }
    sidebar.setRail(rail);
    split.setDividerLocation(rail ? SidebarNav.RAIL + split.getInsets().left : sidebarDivider);
    split.setEnabled(!rail);
    UiState.putBool("sidebar.rail", rail);
    split.revalidate();
  }

  /** FIXES F-09: badge counts (overdue maintenance and loans, low stock, failed print jobs). */
  public void refreshBadges() {
    refreshViewCounts();
    Background.run(
        () ->
            new Object[] {
              new dev.homelabinv.core.service.DashboardService(ctx.db()).load(), pendingWaiting()
            },
        r -> {
          var d = (dev.homelabinv.core.service.DashboardService.Data) r[0];
          var a = d.attention();
          SidebarNav n = sidebar.nav();
          n.setBadge("items", d.owned(), false);
          n.setBadge("pendingLabels", (Integer) r[1], false); // PENDING-LABELS 4.1: grey
          n.setBadge("maintenance", a.maintenanceOverdue(), true);
          n.setBadge("loans", a.loansOverdue(), true);
          n.setBadge("stock", a.lowStock(), false);
          n.setBadge("labels", a.printFailed(), true);
        },
        e -> {});
  }

  /** Labels waiting to be filled (the sidebar badge); 0 when the count can't be read. */
  private int pendingWaiting() {
    try {
      return new dev.homelabinv.core.service.LabelPoolService(ctx.db()).counts().waiting();
    } catch (RuntimeException e) {
      return 0;
    }
  }

  /** FIXES F-10: the place Up goes to, its name for the tooltip, an item to highlight there. */
  public record UpTarget(String screen, UUID arg, String name, UUID highlight) {}

  public boolean canUp() {
    return upTarget != null;
  }

  public UpTarget upTarget() {
    return upTarget;
  }

  /** FIXES F-10: goes up one level (item → parent item or location, location → parent). */
  public void up() {
    UpTarget t = upTarget;
    if (t == null) {
      return;
    }
    if (t.highlight() != null && nav.screen("location") instanceof LocationScreen ls) {
      ls.highlight(t.highlight());
    }
    nav.go(t.screen(), t.arg());
  }

  private void computeUp() {
    Navigator.Place p = nav.current();
    setUp(null);
    if (p == null || !(p.arg() instanceof UUID || p.arg() instanceof Location)) {
      return;
    }
    UUID id = p.arg() instanceof Location l ? l.id() : (UUID) p.arg();
    String screen = p.screen();
    if (!screen.equals("item") && !screen.equals("location")) {
      return;
    }
    Background.run(
        () -> {
          LocationService locs = new LocationService(ctx.db());
          if (screen.equals("item")) {
            ItemService items = new ItemService(ctx.db());
            Item i = items.get(id);
            if (i.parentId() != null) {
              return new UpTarget("item", i.parentId(), items.get(i.parentId()).name(), null);
            }
            return i.locationId() == null
                ? null
                : new UpTarget("location", i.locationId(), locs.get(i.locationId()).name(), i.id());
          }
          Location l = locs.get(id);
          return l.parentId() == null
              ? new UpTarget("locations", null, "Locations", null)
              : new UpTarget("location", l.parentId(), locs.get(l.parentId()).name(), null);
        },
        t -> {
          if (nav.current() == p) {
            setUp(t);
          }
        },
        e -> {});
  }

  private void setUp(UpTarget t) {
    upTarget = t;
    up.setEnabled(t != null);
    up.setToolTipText(
        dev.homelabinv.desktop.actions.Shortcuts.tip(
            t == null ? "Up" : "Up to " + t.name(), "view.up"));
    if (actions != null) {
      actions.refresh();
    }
  }

  /** FIXES F-09: an item screen reveals the item's location in the tree, without taking focus. */
  private void revealItemLocation() {
    Navigator.Place p = nav.current();
    if (p == null || !p.screen().equals("item") || !(p.arg() instanceof UUID id)) {
      return;
    }
    Background.run(
        () -> new ItemService(ctx.db()).get(id).locationId(),
        loc -> {
          if (nav.current() == p) {
            sidebar.reveal(loc);
          }
        },
        e -> {});
  }

  /** Right-click on the location tree (SPEC-MENUS 7.4). */
  private void locationPopup(Location l, java.awt.event.MouseEvent e) {
    javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
    m.setName("locationPopup");
    java.util.function.BiFunction<String, Runnable, javax.swing.JMenuItem> item =
        (text, r) -> {
          javax.swing.JMenuItem mi = new javax.swing.JMenuItem(text);
          mi.addActionListener(x -> r.run());
          m.add(mi);
          return mi;
        };
    boolean edit = ctx.can(Action.EDIT_LOCATIONS);
    if (l == null) {
      item.apply("New Location…", () -> actions.run("file.newLocation")).setEnabled(edit);
      m.show(e.getComponent(), e.getX(), e.getY());
      return;
    }
    dev.homelabinv.desktop.actions.SelectionBus.publish(
        dev.homelabinv.desktop.actions.Selection.location(l, List.of()));
    actions.refreshNow();
    item.apply("Open", () -> openLocation(l));
    item.apply("Show Items Here", () -> nav.go("items", "loc:" + l.code()));
    m.addSeparator();
    item.apply(
            "New Sub-location…",
            () ->
                dev.homelabinv.desktop.dialogs.LocationDialog.open(
                    this,
                    ctx,
                    null,
                    l,
                    saved -> {
                      reloadLocations();
                      openLocation(saved);
                    }))
        .setEnabled(edit);
    item.apply(
            "New Item Here…",
            () ->
                ItemFormDialog.open(
                    this,
                    ctx,
                    null,
                    l,
                    i -> {
                      nav.refresh();
                      reloadLocations();
                    }))
        .setEnabled(ctx.can(Action.EDIT_ITEMS));
    m.addSeparator();
    item.apply("Rename…", () -> renameLocation(l)).setEnabled(edit);
    item.apply(
            "Edit…",
            () ->
                dev.homelabinv.desktop.dialogs.LocationDialog.open(
                    this,
                    ctx,
                    l,
                    null,
                    saved -> {
                      reloadLocations();
                      nav.refresh();
                    }))
        .setEnabled(edit);
    item.apply("Move…", () -> moveLocation(l)).setEnabled(edit);
    m.addSeparator();
    m.add(new javax.swing.JMenuItem(actions.get("edit.copy")));
    m.add(new javax.swing.JMenuItem(actions.get("edit.paste")));
    item.apply(
        "Copy Code",
        () ->
            java.awt.Toolkit.getDefaultToolkit()
                .getSystemClipboard()
                .setContents(new java.awt.datatransfer.StringSelection(l.code()), null));
    m.addSeparator();
    m.add(new javax.swing.JMenuItem(actions.get("file.print")));
    m.add(new javax.swing.JMenuItem(actions.get("scan.startAudit")));
    m.addSeparator();
    item.apply(
            "Delete…",
            () -> {
              if (nav.screen("location") instanceof LocationScreen ls) {
                ls.deleteLocation(l);
              }
            })
        .setEnabled(ctx.can(Action.SOFT_DELETE));
    m.show(e.getComponent(), e.getX(), e.getY());
  }

  private void renameLocation(Location l) {
    String name =
        (String)
            JOptionPane.showInputDialog(
                this,
                "New name for " + l.code() + ":",
                "Rename",
                JOptionPane.PLAIN_MESSAGE,
                null,
                null,
                l.name());
    if (name == null || name.isBlank() || name.strip().equals(l.name())) {
      return;
    }
    Background.run(
        () ->
            new LocationService(ctx.db())
                .update(
                    ctx.actor(),
                    l.id(),
                    l.version(),
                    new LocationService.LocationInput(
                        name.strip(),
                        l.shortCode(),
                        l.type(),
                        l.parentId(),
                        l.rackUnits(),
                        l.rackNumbering(),
                        l.address(),
                        l.offsite(),
                        l.notes())),
        x -> {
          reloadLocations();
          nav.refresh();
        },
        ex -> ErrorDialog.show(this, ex));
  }

  /** Move… (re-parent): pick the new parent; the same rules as a drag in the tree. */
  private void moveLocation(Location l) {
    Background.run(
        () -> new LocationService(ctx.db()).tree(),
        nodes -> {
          var pick =
              dev.homelabinv.desktop.components.Pickers.location(
                  ctx,
                  "moveLocationTarget",
                  nodes,
                  x -> !x.id().equals(l.id()) && !x.path().startsWith(l.path()),
                  "Not itself or anything inside it");
          if (JOptionPane.showConfirmDialog(
                  this,
                  new Object[] {"Move " + l.code() + " (and everything in it) into:", pick},
                  "Move location",
                  JOptionPane.OK_CANCEL_OPTION)
              != JOptionPane.OK_OPTION) {
            return;
          }
          if (!pick.resolveTyped() || pick.value() == null) {
            return;
          }
          Location target = pick.value();
          Background.run(
              () -> new LocationService(ctx.db()).move(ctx.actor(), l.id(), target.id()),
              x -> {
                reloadLocations();
                nav.refresh();
              },
              ex -> ErrorDialog.show(this, ex));
        },
        ex -> ErrorDialog.show(this, ex));
  }

  int fontSize() {
    return fontSize;
  }

  /** View → Bigger / Smaller Text / Actual Size: applied at once and remembered. */
  public void setFontSize(int size) {
    fontSize = Math.max(11, Math.min(20, size));
    if (ctx.cfg().fileExists()) {
      ctx.cfg().save(Map.of("ui.font_size", String.valueOf(fontSize)));
    }
    applyAppearance();
  }

  /**
   * Shared settings were saved here: pick up the ones the desktop keeps in memory (time zone,
   * scanner timing) and redraw the current screen, so nothing waits for a restart.
   */
  public void sharedSettingsChanged(java.util.Set<String> keys) {
    dev.homelabinv.desktop.util.Background.run(
        () -> {
          dev.homelabinv.desktop.ui.DisplayZone.load(ctx.db());
          return null;
        },
        x -> {
          if (keys.stream().anyMatch(k -> k.startsWith("scan."))) {
            dev.homelabinv.desktop.scan.ScanController.of(this).reloadSettings();
          }
          refreshBadges();
          nav.refresh();
        },
        e -> {});
  }

  /** Theme, text size and UI scale from the config, applied now to every window (no restart). */
  public void applyAppearance() {
    dev.homelabinv.desktop.theme.LiveTheme.apply(
        NimbusTheme.Theme.parse(ctx.cfg().get("ui.theme", "light")),
        dev.homelabinv.desktop.theme.LiveTheme.effectiveSize(
            fontSize, ctx.cfg().get("ui.scale", "1.0")));
  }

  void focusScanField() {
    java.awt.Component c = findByName(getContentPane(), "scanField");
    if (c instanceof JTextComponent t) {
      t.requestFocusInWindow();
      t.selectAll();
    }
  }

  void setScanMode(dev.homelabinv.core.scan.ScanProcessor.Mode m) {
    java.awt.Component c = findByName(getContentPane(), "scanMode");
    if (c instanceof javax.swing.JComboBox<?> box) {
      box.setSelectedItem(m);
    } else {
      dev.homelabinv.desktop.scan.ScanController.of(this).mode(m);
    }
  }

  public void showLabelsTab(String title) {
    nav.go("labels", null);
    javax.swing.SwingUtilities.invokeLater(
        () -> MainActions.selectTab(nav.screen("labels").component(), title));
  }

  /** Item → Show in Location: its location with the item selected (SPEC-MENUS 3.5). */
  void showInLocation(Item i) {
    nav.go("location", i.locationId());
    if (nav.screen("location") instanceof LocationScreen ls) {
      ls.highlight(i.id());
    }
  }

  /** "/" focuses the search when no text field has focus. */
  private void installSlashSearch() {
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .addKeyEventDispatcher(
            e -> {
              if (e.getID() == KeyEvent.KEY_TYPED
                  && e.getKeyChar() == '/'
                  && e.getModifiersEx() == 0
                  && isActive()
                  && !(KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner()
                      instanceof JTextComponent)) {
                focusSearch();
                return true;
              }
              return false;
            });
  }

  /** Binds every key of shortcut {@code id} (SPEC-MENUS 8.1) to {@code r}. */
  public static void bindAll(JComponent c, String id, Runnable r) {
    for (KeyStroke ks : dev.homelabinv.desktop.actions.Shortcuts.all(id)) {
      bind(c, ks, id + "#" + ks, r);
    }
  }

  public static void bind(JComponent c, KeyStroke ks, String name, Runnable r) {
    c.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(ks, name);
    c.getActionMap()
        .put(
            name,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent e) {
                r.run();
              }
            });
  }

  private final JPanel underToolbar = new JPanel();

  /** Shows {@code c} in the strip under the toolbar (once; later calls keep its place). */
  public void showUnderToolbar(JComponent c) {
    if (c.getParent() != underToolbar) {
      underToolbar.add(c);
    }
    underToolbar.revalidate();
    underToolbar.repaint();
  }

  /** Removes {@code c} from the strip under the toolbar. */
  public void hideUnderToolbar(JComponent c) {
    underToolbar.remove(c);
    underToolbar.revalidate();
    underToolbar.repaint();
  }

  public void focusSearch() {
    search.requestFocusInWindow();
    search.selectAll();
  }

  private JPanel buildStatusBar() {
    JPanel p = new JPanel(new MigLayout("insets 2 8 2 8", "[][grow][][]"));
    p.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Color.GRAY));
    dbDot.setForeground(Color.GRAY);
    dbText.setName("dbStatus");
    p.add(dbDot);
    p.add(dbText);
    // SPEC-MENUS 6.3: "3 items cut – select a location or item and paste (Esc to cancel)"
    JLabel cutInfo = new JLabel();
    cutInfo.setName("cutInfo");
    cutInfo.setForeground(dev.homelabinv.desktop.ui.Tokens.ACCENT.color());
    dev.homelabinv.desktop.transfer.ItemClipboard.onChange(
        () -> {
          int n = dev.homelabinv.desktop.transfer.ItemClipboard.ids().size();
          cutInfo.setText(
              dev.homelabinv.desktop.transfer.ItemClipboard.cut()
                  ? "   ✂ "
                      + n
                      + (n == 1 ? " item" : " items")
                      + " cut – select a location or item and paste (Esc to cancel)"
                  : "");
          repaint();
        });
    p.add(cutInfo);
    for (Function<MainFrame, JComponent> f : STATUS) {
      p.add(f.apply(this));
    }
    String ro =
        ctx.schema().kind() == SchemaState.Kind.NEWER ? "  ·  READ-ONLY (update HomelabInv)" : "";
    JLabel who =
        new JLabel(
            ctx.user().shownName()
                + " ("
                + dev.homelabinv.core.i18n.Labels.of(ctx.user().role())
                + ")"
                + ro);
    p.add(who);
    return p;
  }

  private void connect() {
    Background.run(
        () -> new DbStatusService(ctx.db()).status(),
        st -> {
          lastStatus = st;
          double ms = st.latencyMs();
          Color c = ms < 50 ? new Color(0x16a34a) : ms < 300 ? new Color(0xd97706) : Color.RED;
          setDb(
              c,
              String.format(
                  "%s · MySQL %s · schema %d · %.1f ms%s",
                  st.database(),
                  st.mysqlVersion(),
                  st.schema().current(),
                  ms,
                  st.tlsCipher() == null ? " · no TLS" : " · TLS"));
        },
        e -> setDb(Color.RED, "Database down: " + e.getMessage()));
  }

  private void setDb(Color c, String text) {
    dbDot.setForeground(c);
    dbText.setText(text);
  }

  private void restoreBounds() {
    int w = UiState.getInt("main.w", 1280);
    int h = UiState.getInt("main.h", 820);
    setSize(w, h);
    int x = UiState.getInt("main.x", -1);
    int y = UiState.getInt("main.y", -1);
    if (x >= 0 && y >= 0) {
      setLocation(x, y);
    } else {
      setLocationRelativeTo(null);
    }
    setMinimumSize(new java.awt.Dimension(900, 600)); // FIXES F-18a
    dev.homelabinv.desktop.ui.Ui.keepOnScreen(this);
    if (UiState.getBool("main.maximised", false)) {
      setExtendedState(MAXIMIZED_BOTH);
    }
  }

  void saveState() {
    boolean max = (getExtendedState() & MAXIMIZED_BOTH) == MAXIMIZED_BOTH;
    UiState.putBool("main.maximised", max);
    if (!max) {
      UiState.putInt("main.w", getWidth());
      UiState.putInt("main.h", getHeight());
      UiState.putInt("main.x", getX());
      UiState.putInt("main.y", getY());
    }
    UiState.putInt("main.split", sidebar.rail() ? sidebarDivider : split.getDividerLocation());
    itemsScreen.saveState();
    UiState.save();
  }

  void showAbout() {
    var updates = dev.homelabinv.desktop.update.DesktopUpdates.get(ctx.db());
    var av = dev.homelabinv.core.update.AppVersion.current();
    var layout = updates.layout();
    String previous = null;
    if (layout.managed() && java.nio.file.Files.isDirectory(layout.appOld())) {
      try {
        previous =
            dev.homelabinv.core.update.DesktopInstaller.appVersion(
                    layout.appOld(), dev.homelabinv.core.update.Platform.current().os())
                .orElse(null);
      } catch (java.io.IOException e) {
        previous = null;
      }
    }
    String msg =
        "HomelabInv "
            + av.version()
            + (previous == null ? "" : "\nPrevious version: " + previous)
            + "\nInstall: "
            + layout.kind().name().toLowerCase(java.util.Locale.ROOT)
            + "\nJava "
            + System.getProperty("java.version")
            + "\nLook and feel: "
            + NimbusTheme.activeLookAndFeel()
            + (lastStatus == null
                ? "\nMySQL: not connected"
                : "\nMySQL "
                    + lastStatus.mysqlVersion()
                    + "\nSchema version "
                    + lastStatus.schema().current());
    if (previous == null) {
      JOptionPane.showMessageDialog(
          this,
          msg,
          "About HomelabInv",
          JOptionPane.INFORMATION_MESSAGE,
          dev.homelabinv.desktop.ui.AppIcon.icon(128));
      return;
    }
    String back = "Roll back to " + previous;
    Object[] options = {back, "OK"};
    int c =
        JOptionPane.showOptionDialog(
            this,
            msg,
            "About HomelabInv",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.INFORMATION_MESSAGE,
            dev.homelabinv.desktop.ui.AppIcon.icon(128),
            options,
            options[1]);
    if (c != 0) {
      return;
    }
    // SPEC-UPDATE 6.4: warn when the old version can only read this database
    String warn = "";
    if (lastStatus != null && lastStatus.schema().current() > av.minSchemaVersion()) {
      warn =
          "\n\nThe database may have been upgraded for "
              + av.version()
              + "; "
              + previous
              + " might only open it read-only. To fully go back, restore the pre-migrate backup.";
    }
    if (JOptionPane.showConfirmDialog(
            this,
            back + " and restart? " + av.version() + " won't be offered again." + warn,
            "Roll back",
            JOptionPane.OK_CANCEL_OPTION)
        == JOptionPane.OK_OPTION) {
      try {
        updates.rollback();
      } catch (RuntimeException e) {
        dev.homelabinv.desktop.util.ErrorDialog.show(this, e);
      }
    }
  }
}
