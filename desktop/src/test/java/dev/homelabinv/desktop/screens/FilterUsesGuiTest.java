package dev.homelabinv.desktop.screens;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.frame.Navigator;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.util.UiState;
import dev.homelabinv.desktop.views.FilterPick;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * FILTERS.md 7.2 UI: Select all N matching beyond the loaded page, CSV of the list as shown, the
 * "which items?" dialog with its count, dashboard view cards, Reports' Limit to.
 */
class FilterUsesGuiTest {
  static TestDb t;
  static SearchService search;
  static Location shelf;

  /** More than one page (PagedItemTableModel.PAGE = 200) of "Bulk" items. */
  static final int BULK = 230;

  final java.util.Set<Window> before =
      java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
  ItemsScreen screen;
  JFrame frame;

  @BeforeAll
  static void start() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    UiState.useFile(Files.createTempDirectory("filterusesgui").resolve("ui-state.json"));
    t = TestDb.fresh("filterusesgui");
    search = new SearchService(t.db);
    LocationService ls = new LocationService(t.db);
    Location site =
        ls.create(
            t.editor,
            new LocationInput(
                "Store", "STORE", LocationType.SITE, null, null, null, null, false, null));
    shelf =
        ls.create(
            t.editor,
            new LocationInput(
                "Back room", "BACK", LocationType.ROOM, site.id(), null, null, null, false, null));
    ItemService items = new ItemService(t.db);
    for (int i = 0; i < BULK; i++) {
      Map<String, Object> f = new HashMap<>();
      f.put("name", String.format("Qxcable %03d", i));
      f.put("category", "Tool");
      f.put("location_id", shelf.id());
      items.create(t.editor, f, Map.of(), List.of());
    }
    Map<String, Object> f = new HashMap<>();
    f.put("name", "Lonely lamp");
    f.put("category", "Tool");
    f.put("location_id", site.id());
    items.create(t.editor, f, Map.of(), List.of());
  }

  @AfterAll
  static void stop() {
    if (t != null) {
      t.close();
    }
  }

  static AppContext ctx(Actor a) {
    return new AppContext(
        t.cfg,
        t.db,
        null,
        null,
        new AppUser(a.userId(), 0, a.username(), a.username(), a.role(), true, null, 0),
        new SchemaState(1, 1));
  }

  @BeforeEach
  void open() throws Exception {
    before.addAll(java.util.Arrays.asList(edt(Window::getWindows)));
    new ViewService(t.db).saveLastState(t.editor, "items", "{}");
    screen = edt(() -> new ItemsScreen(ctx(t.editor), i -> {}, () -> {}));
    frame =
        edt(
            () -> {
              JFrame fr = new JFrame("items");
              fr.setContentPane(screen.component());
              fr.setSize(1200, 800);
              fr.setVisible(true);
              screen.open(null);
              return fr;
            });
    eventually(() -> edt(() -> screen.filterBar().countText()), s -> s.contains("items"));
  }

  @AfterEach
  void close() {
    GuiActionRunner.execute(
        () -> {
          for (Window w : Window.getWindows()) {
            if (!before.contains(w) && !(w instanceof dev.homelabinv.desktop.frame.MainFrame)) {
              w.dispose();
            }
          }
          return null;
        });
  }

  static <T> T eventually(Supplier<T> s, Predicate<T> ok) throws InterruptedException {
    long end = System.currentTimeMillis() + 20_000;
    T v = s.get();
    while (!ok.test(v) && System.currentTimeMillis() < end) {
      Thread.sleep(150);
      v = s.get();
    }
    return v;
  }

  static <T> T edt(Supplier<T> s) {
    return GuiActionRunner.execute(s::get);
  }

  static void onEdt(Runnable r) {
    GuiActionRunner.execute(
        () -> {
          r.run();
          return null;
        });
  }

  static <T extends Component> T find(Container c, String name, Class<T> type) {
    for (Component k : c.getComponents()) {
      // Ui.named sets the accessible name (SaveViewDialog's fields)
      boolean named =
          name.equals(k.getName())
              || (k instanceof JComponent jc
                  && jc.getAccessibleContext() != null
                  && name.equals(jc.getAccessibleContext().getAccessibleName()));
      if (named && type.isInstance(k)) {
        return type.cast(k);
      }
      if (k instanceof Container cc) {
        T x = find(cc, name, type);
        if (x != null) {
          return x;
        }
      }
    }
    return null;
  }

  static <T extends Component> T findAnywhere(String name, Class<T> type)
      throws InterruptedException {
    return eventually(
        () ->
            edt(
                () -> {
                  for (Window w : Window.getWindows()) {
                    if (w.isShowing()) {
                      T x = find(w, name, type);
                      if (x != null && x.isShowing()) {
                        return x;
                      }
                    }
                  }
                  return null;
                }),
        java.util.Objects::nonNull);
  }

  void filterTo(String text) throws InterruptedException {
    int want = search.count(search.parse(text));
    // the last filter of another test may have been restored (saved off the EDT): start clean
    onEdt(
        () -> {
          screen.filterBar().clearAll();
          screen.filterBar().typeAndCommit(text);
        });
    eventually(() -> edt(screen::count), n -> n == want);
    eventually(() -> edt(() -> find(frame, "itemsTable", JTable.class).getRowCount()), n -> n > 0);
  }

  // ------------------------------------------------------------------ bulk (7.2)

  @Test
  void selectAllMeansEveryFilteredRowNotJustTheLoadedPage() throws Exception {
    filterTo("name:qxcable");
    JTable table = find(frame, "itemsTable", JTable.class);
    assertThat(eventually(() -> edt(table::getRowCount), n -> n == 200)).isEqualTo(200);
    JLabel banner = find(frame, "selectAllBanner", JLabel.class);
    assertThat(edt(banner::isVisible)).isFalse();
    onEdt(table::selectAll);
    assertThat(eventually(() -> edt(banner::isVisible), v -> v)).isTrue();
    assertThat(edt(banner::getText)).contains("Select all " + BULK + " matching items");
    assertThat(edt(() -> screen.bulkItems().size())).isEqualTo(200);
    onEdt(screen::selectAllMatching);
    assertThat(eventually(() -> edt(() -> screen.bulkItems().size()), n -> n == BULK))
        .isEqualTo(BULK);
    assertThat(edt(screen::allMatchingSelected)).isTrue();
    assertThat(edt(banner::getText)).contains("All <b>" + BULK + "</b> matching items");
    assertThat(edt(screen::bulkItems))
        .extracting(Item::name)
        .allMatch(n -> n.startsWith("Qxcable"));
    // scrolling loads the next page: still all matching, the new rows selected too
    var model = (dev.homelabinv.desktop.components.PagedItemTableModel) edt(table::getModel);
    onEdt(model::loadMore);
    assertThat(eventually(() -> edt(table::getRowCount), n -> n == BULK)).isEqualTo(BULK);
    assertThat(eventually(() -> edt(table::getSelectedRowCount), n -> n == BULK)).isEqualTo(BULK);
    assertThat(edt(screen::allMatchingSelected)).isTrue();
    assertThat(edt(() -> screen.bulkItems().size())).isEqualTo(BULK);
    // the selection still covers the loaded rows; a click on one row ends "all matching"
    onEdt(() -> table.setRowSelectionInterval(3, 3));
    assertThat(edt(screen::allMatchingSelected)).isFalse();
    assertThat(edt(() -> screen.bulkItems().size())).isEqualTo(1);
    // a new filter ends it too
    onEdt(table::selectAll);
    onEdt(screen::selectAllMatching);
    eventually(() -> edt(screen::allMatchingSelected), v -> v);
    onEdt(() -> screen.filterBar().clearAll());
    assertThat(eventually(() -> edt(screen::allMatchingSelected), v -> !v)).isFalse();
  }

  // ------------------------------------------------------------------ CSV (7.2)

  @Test
  void csvOfTheListHasEveryFilteredRowTheVisibleColumnsAndTheSort() throws Exception {
    filterTo("name:qxcable");
    onEdt(() -> screen.setSort("-name"));
    eventually(
        () -> edt(() -> find(frame, "itemsTable", JTable.class).getModel().getValueAt(0, 2)),
        v -> String.valueOf(v).equals("Qxcable 229"));
    String csv =
        edt(
            () ->
                dev.homelabinv.desktop.dialogs.ExtrasDialogs.listCsv(
                    ctx(t.editor), screen.spec(), screen.currentSort(), screen.shownColumns()));
    List<String> lines = csv.lines().toList();
    assertThat(lines).hasSize(BULK + 1);
    List<String> titles = new ArrayList<>();
    for (var c : edt(screen::shownColumns)) {
      if (!c.key().equals("photo")) {
        titles.add(c.title());
      }
    }
    assertThat(lines.get(0)).isEqualTo(String.join(",", titles));
    assertThat(lines.get(1)).contains("Qxcable 229").contains("In stock");
    assertThat(lines.get(BULK)).contains("Qxcable 000");
    assertThat(csv).doesNotContain("Lonely lamp");
  }

  // ------------------------------------------------------------------ which items? (7.2)

  @Test
  void theWhichItemsDialogShowsTheCountAndPassesTheChoice() throws Exception {
    filterTo("name:qxcable");
    AtomicReference<FilterPick.Choice> picked = new AtomicReference<>();
    var spec = edt(screen::spec);
    var vs = new ViewService(t.db);
    var lamp =
        vs.save(
            t.editor,
            new ViewService.Input(
                null,
                0,
                "items",
                "Lamps",
                search.parse("name:lonely"),
                null,
                null,
                null,
                false,
                false,
                false,
                null,
                false));
    SwingUtilities.invokeLater(
        () ->
            FilterPick.open(
                frame,
                ctx(t.editor),
                "Print Labels For…",
                spec,
                "Items filter",
                n -> n < 0 ? "Print Labels…" : "Print " + n + " Labels…",
                null,
                picked::set));
    JButton ok = findAnywhere("pickOk", JButton.class);
    assertThat(eventually(() -> edt(ok::getText), s -> s.contains(String.valueOf(BULK))))
        .isEqualTo("Print " + BULK + " Labels…");
    assertThat(edt(ok::isEnabled)).isTrue();
    // a saved view: the count follows
    var combo = findAnywhere("pickViewCombo", javax.swing.JComboBox.class);
    eventually(() -> edt(combo::getItemCount), n -> n > 0);
    onEdt(
        () -> {
          find(SwingUtilities.getWindowAncestor(ok), "pickView", javax.swing.JRadioButton.class)
              .doClick();
          for (int i = 0; i < combo.getItemCount(); i++) {
            if (combo.getItemAt(i) instanceof ViewService.View v && v.id().equals(lamp.id())) {
              combo.setSelectedIndex(i);
            }
          }
        });
    assertThat(eventually(() -> edt(ok::getText), s -> s.equals("Print 1 Labels…")))
        .isEqualTo("Print 1 Labels…");
    onEdt(ok::doClick);
    FilterPick.Choice c = eventually(picked::get, java.util.Objects::nonNull);
    assertThat(c.count()).isEqualTo(1);
    assertThat(c.label()).isEqualTo("Lamps");
    assertThat(c.view().id()).isEqualTo(lamp.id());
  }

  // ------------------------------------------------------------------ dashboard (7.2)

  /** Stands in for Items: records what the dashboard opens. */
  static final class FakeItems implements Screen {
    final JPanel p = new JPanel();
    final List<Object> opened = new ArrayList<>();

    @Override
    public String id() {
      return "items";
    }

    @Override
    public JComponent component() {
      return p;
    }

    @Override
    public void open(Object arg) {
      opened.add(arg);
    }

    @Override
    public void refresh() {}
  }

  @Test
  void dashboardCardsFromViewsShowCountsWarnAndOpenItems() throws Exception {
    ViewService vs = new ViewService(t.db);
    var warn =
        vs.save(
            t.editor,
            new ViewService.Input(
                null,
                0,
                "items",
                "Bulk to sort",
                search.parse("name:qxcable"),
                null,
                null,
                null,
                false,
                true,
                false,
                null,
                false));
    vs.addDashboardCard(t.editor, warn.id());
    Navigator nav = new Navigator();
    FakeItems items = new FakeItems();
    nav.register(items);
    DashboardScreen d = edt(() -> new DashboardScreen(ctx(t.editor), nav, i -> {}));
    JFrame f =
        edt(
            () -> {
              JFrame fr = new JFrame("dashboard");
              fr.setContentPane(d.component());
              fr.setSize(1200, 900);
              fr.setVisible(true);
              d.refresh();
              return fr;
            });
    JPanel card = eventually(() -> edt(() -> find(f, "viewCard", JPanel.class)), c -> c != null);
    assertThat(card).isNotNull();
    JLabel count = edt(() -> find(card, "viewCardCount", JLabel.class));
    assertThat(edt(count::getText)).contains(BULK + " items");
    assertThat(edt(() -> card.getClientProperty("warns"))).isEqualTo(Boolean.TRUE);
    assertThat(edt(() -> find(f, "addViewCardLink", JLabel.class))).isNotNull();
    // a click opens Items with the view
    onEdt(
        () -> {
          for (var l : count.getMouseListeners()) {
            l.mouseClicked(
                new java.awt.event.MouseEvent(
                    count, java.awt.event.MouseEvent.MOUSE_CLICKED, 0, 0, 1, 1, 1, false));
          }
        });
    assertThat(items.opened).hasSize(1);
    assertThat(((ViewService.View) items.opened.get(0)).id()).isEqualTo(warn.id());
    // Remove card
    JLabel remove = edt(() -> find(card, "viewCardRemove", JLabel.class));
    onEdt(
        () -> {
          for (var l : remove.getMouseListeners()) {
            l.mouseClicked(
                new java.awt.event.MouseEvent(
                    remove, java.awt.event.MouseEvent.MOUSE_CLICKED, 0, 0, 1, 1, 1, false));
          }
        });
    eventually(() -> vs.dashboardCards(t.editor), List::isEmpty);
    assertThat(eventually(() -> edt(() -> find(f, "viewCard", JPanel.class)), c -> c == null))
        .isNull();
    onEdt(f::dispose);
  }

  // ------------------------------------------------------------------ reports (7.2)

  @Test
  void reportsLimitToAViewOrTheItemsFilter() throws Exception {
    ReportsScreen r =
        edt(() -> new ReportsScreen(ctx(t.editor), () -> search.parse("name:lonely")));
    JFrame f =
        edt(
            () -> {
              JFrame fr = new JFrame("reports");
              fr.setContentPane(r.component());
              fr.setSize(1200, 700);
              fr.setVisible(true);
              r.open("insurance");
              return fr;
            });
    JTable table = find(f, "reportTable", JTable.class);
    assertThat(eventually(() -> edt(table::getRowCount), n -> n == BULK + 1)).isEqualTo(BULK + 1);
    onEdt(() -> r.limit.setSelectedItem(ReportsScreen.CURRENT));
    assertThat(eventually(() -> edt(table::getRowCount), n -> n == 1)).isEqualTo(1);
    // a typed filter
    onEdt(() -> r.limit.setSelectedItem(ReportsScreen.CUSTOM));
    assertThat(edt(r.limitText::isVisible)).isTrue();
    onEdt(
        () -> {
          r.limitText.setText("name:\"qxcable 00\"");
          r.limitText.postActionEvent();
        });
    assertThat(eventually(() -> edt(table::getRowCount), n -> n == 10)).isEqualTo(10);
    // the views are listed too
    eventually(() -> edt(r.limit::getItemCount), n -> n > 3);
    assertThat(
            edt(
                () -> {
                  List<String> out = new ArrayList<>();
                  for (int i = 0; i < r.limit.getItemCount(); i++) {
                    out.add(r.limit.getItemAt(i).label());
                  }
                  return out;
                }))
        .contains(
            "All items", "Current Items filter", "View: Warranty ending soon", "Custom filter…");
    onEdt(f::dispose);
  }

  // ------------------------------------------------------------------ notify me (7.2)

  @Test
  void saveAsViewCanTurnOnNotifyMe() throws Exception {
    filterTo("name:lonely");
    SwingUtilities.invokeLater(
        () -> dev.homelabinv.desktop.views.ViewsUi.save(ctx(t.editor), screen, frame, true));
    javax.swing.JCheckBox notify = findAnywhere("viewNotify", javax.swing.JCheckBox.class);
    assertThat(edt(notify::isSelected)).isFalse();
    javax.swing.JTextField name = findAnywhere("viewName", javax.swing.JTextField.class);
    JButton saveNew = findAnywhere("viewSaveNew", JButton.class);
    onEdt(
        () -> {
          name.setText("Lonely watch");
          notify.setSelected(true);
          saveNew.doClick();
        });
    ViewService vs = new ViewService(t.db);
    var v =
        eventually(
            () -> vs.byName(t.editor, "items", "Lonely watch"), java.util.Optional::isPresent);
    assertThat(v).isPresent();
    assertThat(v.get().notifyWhenFound()).isTrue();
  }
}
