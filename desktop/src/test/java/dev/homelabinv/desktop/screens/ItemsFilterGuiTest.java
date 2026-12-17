package dev.homelabinv.desktop.screens;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.filter.Cmp;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterNode.Group;
import dev.homelabinv.core.filter.FilterNode.Op;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.filter.FilterBar;
import dev.homelabinv.desktop.filter.FilterBuilder;
import dev.homelabinv.desktop.filter.FilterTrees;
import dev.homelabinv.desktop.util.UiState;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.AbstractButton;
import javax.swing.JCheckBox;
import javax.swing.JFrame;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTextField;
import org.assertj.swing.core.BasicRobot;
import org.assertj.swing.core.Robot;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * FILTERS.md 2, 4, 7.3 UI: typing a filter, chips by keyboard, Show only from a cell, the builder's
 * OR group matching the text filter (9.4), the last filter restored.
 */
class ItemsFilterGuiTest {
  static TestDb t;
  static Robot robot;
  static SearchService search;
  static Location rackA;
  static Location rackB;
  static UUID network;
  static UUID servers;
  static UUID switches;

  final java.util.Set<Window> before =
      java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
  ItemsScreen screen;
  JFrame frame;

  @BeforeAll
  static void start() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    UiState.useFile(Files.createTempDirectory("filtersgui").resolve("ui-state.json"));
    t = TestDb.fresh("filtersgui");
    search = new SearchService(t.db);
    LocationService ls = new LocationService(t.db);
    Location site = ls.create(t.editor, loc("Lab", "LAB", LocationType.SITE, null));
    Location room = ls.create(t.editor, loc("Server room", "SRV", LocationType.ROOM, site.id()));
    rackA = ls.create(t.editor, loc("Rack A", "RACKA", LocationType.RACK, room.id()));
    rackB = ls.create(t.editor, loc("Rack B", "RACKB", LocationType.RACK, room.id()));
    Location shelf = ls.create(t.editor, loc("Shelf 2", "SH2", LocationType.SHELF, rackA.id()));
    network = UUID.randomUUID();
    servers = UUID.randomUUID();
    switches = UUID.randomUUID();
    t.db.useTransaction(
        h -> {
          h.createUpdate(
                  "INSERT INTO categories (id, name) VALUES (:n, 'Network'), (:s, 'Servers')")
              .bind("n", network)
              .bind("s", servers)
              .execute();
          h.createUpdate("INSERT INTO categories (id, name, parent_id) VALUES (:w, 'Switches', :n)")
              .bind("w", switches)
              .bind("n", network)
              .execute();
        });
    Item core = item("Core switch", switches, shelf);
    Item server = item("Big server", servers, rackB);
    Item small = item("Small server", servers, rackA);
    Item old = item("Old switch", switches, rackA);
    item("Router", network, room);
    item("Spare server", servers, site);
    t.db.useTransaction(
        h ->
            h.createUpdate("UPDATE items SET status = 'retired' WHERE id = :i")
                .bind("i", old.id())
                .execute());
    t.db.useTransaction(
        h -> {
          UUID p = UUID.randomUUID();
          h.createUpdate("INSERT INTO purchases (id, order_date, currency) VALUES (:p, :d, 'PLN')")
              .bind("p", p)
              .bind("d", LocalDate.now().minusYears(2))
              .execute();
          for (Object[] r :
              List.of(
                  new Object[] {core, 30},
                  new Object[] {server, 60},
                  new Object[] {small, -400},
                  new Object[] {old, 20})) {
            h.createUpdate(
                    "INSERT INTO purchase_lines (id, purchase_id, item_id, unit_price, quantity, warranty_end)"
                        + " VALUES (:a, :p, :c, 100, 1, :w)")
                .bind("a", UUID.randomUUID())
                .bind("p", p)
                .bind("c", ((Item) r[0]).id())
                .bind("w", LocalDate.now().plusDays((Integer) r[1]))
                .execute();
          }
        });
    robot = BasicRobot.robotWithNewAwtHierarchy();
    robot.settings().delayBetweenEvents(30);
  }

  @AfterAll
  static void stop() {
    if (robot != null) {
      robot.cleanUpWithoutDisposingWindows();
    }
    if (t != null) {
      t.close();
    }
  }

  static LocationInput loc(String name, String code, LocationType type, UUID parent) {
    return new LocationInput(
        name, code, type, parent, type == LocationType.RACK ? 42 : null, null, null, false, null);
  }

  static Item item(String name, UUID cat, Location where) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category_id", cat);
    f.put("location_id", where.id());
    return new ItemService(t.db).create(t.editor, f, Map.of(), List.of());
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
    // a fresh start: no remembered filter from another test
    new ViewService(t.db).saveLastState(t.editor, "items", "{}");
    screen = edt(() -> new ItemsScreen(ctx(t.editor), i -> {}, () -> {}));
    frame =
        edt(
            () -> {
              JFrame f = new JFrame("items");
              f.setContentPane(screen.component());
              f.setSize(1200, 800);
              f.setVisible(true);
              screen.open(null);
              return f;
            });
    eventually(() -> edt(() -> bar().countText()), s -> s.contains("items"));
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

  FilterBar bar() {
    return screen.filterBar();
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

  static <T extends Component> T find(Container c, String name, Class<T> type) {
    for (Component k : c.getComponents()) {
      if (name.equals(k.getName()) && type.isInstance(k)) {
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

  static void onEdtRun(Runnable r) throws Exception {
    javax.swing.SwingUtilities.invokeAndWait(r);
  }

  List<String> shownNames() {
    return edt(
        () -> {
          var tb = find(frame, "itemsTable", javax.swing.JTable.class);
          var m = (dev.homelabinv.desktop.components.PagedItemTableModel) tb.getModel();
          List<String> out = new ArrayList<>();
          for (ItemRow r : m.rows()) {
            out.add(r.item().name());
          }
          return out.stream().sorted().toList();
        });
  }

  static List<String> names(Object filter) {
    var page =
        filter instanceof FilterSpec fs
            ? search.page(fs, Sort.parse("name"), null, 500)
            : search.page((String) filter, Sort.parse("name"), null, 500);
    return page.rows().stream().map(r -> r.item().name()).sorted().toList();
  }

  @Test
  void typingAFilterFiltersTheRowsAndTheCount() throws Exception {
    JTextField q = edt(() -> bar().textField());
    robot.focus(q);
    robot.enterText("server");
    List<String> want = names("server");
    assertThat(want).isNotEmpty();
    assertThat(eventually(this::shownNames, want::equals))
        .as(() -> edt(() -> bar().textField().getText() + " → " + bar().spec().json()))
        .isEqualTo(want);
    int all = search.count(FilterSpec.empty("items"));
    String count =
        eventually(() -> edt(() -> bar().countText()), s -> s.startsWith(want.size() + " of"));
    assertThat(count).startsWith(want.size() + " of " + all + " items").contains("sorted by");
    // Enter moves a finished condition into a chip; plain words stay typed
    robot.enterText(" loc:RACKA");
    robot.pressAndReleaseKeys(KeyEvent.VK_ENTER);
    List<String> chips = eventually(() -> edt(() -> bar().chipLabels()), l -> !l.isEmpty());
    assertThat(chips).anyMatch(c -> c.matches("Location: .*RACKA \\(\\+ inside\\)"));
    assertThat(edt(() -> q.getText())).isEqualTo("server");
    List<String> both = names("server loc:RACKA");
    assertThat(eventually(this::shownNames, both::equals)).isEqualTo(both);
    // a bad part is underlined and left out; the rest still filters
    edt(
        () -> {
          q.setText("server warrenty:next90d");
          return null;
        });
    String problem =
        eventually(
            () -> edt(() -> bar().problems().isEmpty() ? "" : bar().problems().get(0).message()),
            s -> !s.isEmpty());
    assertThat(problem).contains("warranty");
    assertThat(edt(() -> q.getToolTipText())).contains("warranty");
    // Esc clears the typed text, not the chips
    robot.focus(q);
    robot.pressAndReleaseKeys(KeyEvent.VK_ESCAPE);
    assertThat(edt(() -> q.getText())).isEmpty();
    assertThat(edt(() -> bar().chipLabels())).anyMatch(c -> c.contains("RACKA (+ inside)"));
  }

  @Test
  void chipsCanBeAddedEditedAndRemovedByKeyboard() throws Exception {
    // start from an empty filter: other tests in this class leave chips behind
    onEdtRun(() -> bar().clearAll());
    // the quick chips are redrawn once the user's set has loaded
    eventually(() -> edt(() -> bar().quickKeys().contains("status")), b -> b);
    Thread.sleep(500);
    AbstractButton quickStatus = findAnywhere("quick:status", AbstractButton.class);
    robot.click(quickStatus);
    JCheckBox inStock = findAnywhere("condChoice:" + Status.IN_STOCK.db(), JCheckBox.class);
    robot.click(inStock);
    AbstractButton apply = findAnywhere("applyFilter", AbstractButton.class);
    eventually(() -> edt(apply::isEnabled), b -> b);
    robot.click(apply);
    List<String> chips =
        eventually(
            () -> edt(() -> bar().chipLabels()),
            l -> l.stream().anyMatch(s -> s.startsWith("Status")));
    String label = chips.stream().filter(s -> s.startsWith("Status")).findFirst().orElseThrow();
    assertThat(label).startsWith("Status: ");
    // Enter on the focused chip edits it (once the chip names have loaded)
    Thread.sleep(800);
    AbstractButton chip = findAnywhere("chip:status", AbstractButton.class);
    activate();
    robot.focus(chip);
    robot.pressAndReleaseKeys(KeyEvent.VK_ENTER);
    eventually(
        () -> {
          JCheckBox c = edt(() -> findAnywhereNow("condChoice:" + Status.IN_STOCK.db()));
          return c != null && edt(c::isSelected);
        },
        b -> b);
    // looked up after the popup shows the chip's values: the checklist is rebuilt when they load
    Thread.sleep(300);
    JCheckBox retired = findAnywhere("condChoice:" + Status.RETIRED.db(), JCheckBox.class);
    robot.click(retired);
    eventually(() -> edt(retired::isSelected), b -> b);
    AbstractButton apply2 = findAnywhere("applyFilter", AbstractButton.class);
    robot.click(apply2);
    assertThat(
            eventually(
                () -> edt(() -> bar().chipLabels()),
                l -> l.stream().anyMatch(s -> s.startsWith("Status") && s.contains(","))))
        .as("the edited chip lists both statuses")
        .anyMatch(s -> s.startsWith("Status") && s.contains(","));
    List<String> want = names("status:in-stock,retired");
    assertThat(eventually(this::shownNames, want::equals)).isEqualTo(want);
    // Delete on the focused chip removes it
    Thread.sleep(800);
    AbstractButton chip2 = findAnywhere("chip:status", AbstractButton.class);
    activate();
    robot.focus(chip2);
    robot.pressAndReleaseKeys(KeyEvent.VK_DELETE);
    assertThat(eventually(() -> edt(() -> bar().spec().isEmpty()), b -> b)).isTrue();
  }

  /** Without a window manager a closed dialog leaves no window active: click the list's frame. */
  void activate() throws InterruptedException {
    robot.click(find(frame, "filterCount", javax.swing.JLabel.class));
    eventually(() -> edt(frame::isFocused), b -> b);
  }

  JCheckBox findAnywhereNow(String name) {
    for (Window w : Window.getWindows()) {
      if (w.isShowing()) {
        JCheckBox x = find(w, name, JCheckBox.class);
        if (x != null) {
          return x;
        }
      }
    }
    return new JCheckBox();
  }

  @Test
  void showOnlyFromACellAddsAChip() throws Exception {
    eventually(() -> shownNames().size(), n -> n >= 5);
    int[] cell =
        edt(
            () -> {
              var tb = find(frame, "itemsTable", javax.swing.JTable.class);
              var m = (dev.homelabinv.desktop.components.PagedItemTableModel) tb.getModel();
              int col = -1;
              for (int c = 0; c < m.columns().size(); c++) {
                if (m.columns().get(c).key().equals("category")) {
                  col = c;
                }
              }
              for (int r = 0; r < m.getRowCount(); r++) {
                if ("Servers".equals(m.row(r).categoryName())) {
                  return new int[] {r, col};
                }
              }
              return new int[] {-1, col};
            });
    assertThat(cell[0]).isNotNegative();
    JPopupMenu m = new JPopupMenu();
    edt(() -> screen.cellMenu(m, cell[0], cell[1]));
    JMenuItem only = edt(() -> find(m, "showOnly", JMenuItem.class));
    assertThat(edt(only::getText)).isEqualTo("Show Only Servers");
    edt(
        () -> {
          only.doClick();
          return null;
        });
    List<String> chips =
        eventually(() -> edt(() -> bar().chipLabels()), l -> l.contains("Category: Servers"));
    assertThat(chips).contains("Category: Servers");
    FilterSpec exactly =
        FilterSpec.of(
            "items",
            new Cond("category", Cmp.IS, servers.toString(), Map.of("inside", false), false));
    List<String> want = names(exactly);
    assertThat(eventually(this::shownNames, want::equals)).isEqualTo(want);
    // Hide: the opposite
    JPopupMenu m2 = new JPopupMenu();
    edt(() -> screen.cellMenu(m2, 0, cell[1]));
    assertThat(edt(() -> find(m2, "hideValue", JMenuItem.class).getText())).startsWith("Hide ");
    assertThat(edt(() -> find(m2, "filterByColumn", JMenuItem.class).getText()))
        .isEqualTo("Filter by Category…");
  }

  /** FILTERS 9.4: the builder's tree and the typed text give the same rows. */
  @Test
  void builderWithAnOrGroupMatchesTheTextFilter() throws Exception {
    String text =
        "cat:Network,Servers warranty:next90d (loc:\"Rack A\" OR loc:\"Rack B\") -status:retired";
    List<String> want = names(text);
    assertThat(want).containsExactlyInAnyOrder("Big server", "Core switch");
    FilterBuilder b = edt(() -> bar().openBuilder());
    edt(
        () -> {
          var root = b.root();
          root.addCondition(
              new Cond(
                  "category",
                  Cmp.ANY_OF,
                  List.of(network.toString(), servers.toString()),
                  Map.of("inside", true),
                  false));
          root.addCondition(Cond.of("warranty_end", Cmp.NEXT, Map.of("n", 90, "unit", "d")));
          var any = root.addGroup(Op.OR); // comes with one empty (unfinished) row
          any.addCondition(
              new Cond("location", Cmp.IS, rackA.id().toString(), Map.of("inside", true), false));
          any.addCondition(
              new Cond("location", Cmp.IS, rackB.id().toString(), Map.of("inside", true), false));
          root.addCondition(Cond.of("status", Cmp.ANY_OF, List.of("retired")).negate());
          return null;
        });
    assertThat(eventually(() -> edt(b::unfinishedText), s -> !s.isBlank()))
        .isEqualTo("1 condition not finished");
    edt(
        () -> {
          b.applyNow();
          return null;
        });
    assertThat(eventually(this::shownNames, want::equals)).isEqualTo(want);
    assertThat(edt(() -> bar().chipLabels()).get(0)).startsWith("Custom filter (5 conditions)");
    assertThat(eventually(() -> edt(b::readsText), s -> s.contains(" or "))).contains("RACKA");
    String printed = eventually(() -> edt(() -> b.textField().getText()), s -> s.contains("OR"));
    assertThat(names(printed)).isEqualTo(want);
    // the other way: the Text: line rebuilds the tree
    edt(
        () -> {
          b.textField().setText(text);
          b.textField().postActionEvent();
          return null;
        });
    eventually(() -> edt(b::unfinishedText), String::isBlank);
    assertThat(eventually(this::shownNames, want::equals)).isEqualTo(want);
    // undo goes back, Simplify of a plain AND gives chips
    edt(
        () -> {
          b.undo();
          return null;
        });
    edt(
        () -> {
          b.load(FilterSpec.of("items", Cond.of("name", Cmp.CONTAINS, "server")), true);
          b.simplify();
          b.keep();
          return null;
        });
    assertThat(edt(() -> FilterTrees.isChips(bar().spec()))).isTrue();
    assertThat(eventually(() -> edt(() -> bar().chipLabels()), l -> l.get(0).startsWith("Name")))
        .first()
        .asString()
        .startsWith("Name: contains");
  }

  /** FILTERS 2.2 / 8.6: value counts for the current filter without the field's own condition. */
  @Test
  void checklistAndSuggestionsShowValueCounts() throws Exception {
    onEdtRun(
        () ->
            bar()
                .setSpec(
                    FilterSpec.of(
                        "items",
                        Cond.of("name", Cmp.CONTAINS, "server"),
                        Cond.of("status", Cmp.ANY_OF, List.of(Status.RETIRED.db())))));
    int inStock = search.count("name:server status:in-stock");
    int retired = search.count("name:server status:retired");
    assertThat(inStock).isPositive();
    onEdtRun(() -> bar().addFilter(bar().registry().byKey("status").orElseThrow()));
    JCheckBox box = findAnywhere("condChoice:" + Status.IN_STOCK.db(), JCheckBox.class);
    assertThat(eventually(() -> edt(box::getText), x -> x.endsWith(")")))
        .endsWith(" (" + inStock + ")");
    JCheckBox ret = findAnywhere("condChoice:" + Status.RETIRED.db(), JCheckBox.class);
    assertThat(eventually(() -> edt(ret::getText), x -> x.endsWith(")")))
        .endsWith(" (" + retired + ")");
    AbstractButton cancel = findAnywhere("cancelFilter", AbstractButton.class);
    onEdtRun(cancel::doClick);
    // the same counts after "status:" in the filter field
    JTextField q = edt(() -> bar().textField());
    robot.focus(q);
    robot.enterText("status:");
    List<String> sugg =
        eventually(
            () -> edt(() -> bar().suggestions()),
            l -> l.stream().anyMatch(x -> x.contains("in-stock") && x.contains("(")));
    assertThat(sugg).anyMatch(x -> x.contains(" (" + inStock + ")") && x.endsWith("in-stock"));
    robot.pressAndReleaseKeys(KeyEvent.VK_ESCAPE);
    onEdtRun(() -> bar().clearAll());
  }

  /** FILTERS 7.3: committed changes (not typing) are reported for Back / Forward. */
  @Test
  void committedChangesAreReportedForBackAndForward() throws Exception {
    onEdtRun(() -> bar().clearAll());
    List<FilterSpec> seen = new java.util.concurrent.CopyOnWriteArrayList<>();
    onEdtRun(() -> bar().onBaseChange(seen::add));
    onEdtRun(() -> bar().addCondition(Cond.of("name", Cmp.CONTAINS, "server")));
    assertThat(seen).hasSize(1);
    // typing alone filters but isn't a step
    onEdtRun(() -> bar().textField().setText("loc:RACKA"));
    eventually(() -> edt(() -> FilterTrees.conditions(bar().spec())), n -> n == 2);
    assertThat(seen).hasSize(1);
    // Enter moves it into a chip: a step
    onEdtRun(() -> bar().commit());
    eventually(() -> seen.size(), n -> n == 2);
    assertThat(FilterTrees.conditions(seen.get(1))).isEqualTo(2);
    onEdtRun(() -> bar().clearAll());
    assertThat(seen).hasSize(3);
    assertThat(seen.get(2).isEmpty()).isTrue();
  }

  /** FILTERS 4.2: drag and drop between groups, Mod+↑ / Mod+↓, undo. */
  @Test
  void builderMovesRowsAndGroups() throws Exception {
    Cond a = Cond.of("name", Cmp.CONTAINS, "a");
    Cond b = Cond.of("name", Cmp.CONTAINS, "b");
    Cond c = Cond.of("name", Cmp.CONTAINS, "c");
    Cond d = Cond.of("name", Cmp.CONTAINS, "d");
    FilterBuilder fb = edt(() -> bar().openBuilder());
    onEdtRun(
        () ->
            fb.load(
                new FilterSpec(
                    FilterSpec.VERSION,
                    "items",
                    Group.and(List.of(a, new Group(Op.OR, List.of(b, c), false), d))),
                true));
    FilterBuilder.GroupPanel root = edt(fb::root);
    FilterBuilder.GroupPanel any = edt(() -> (FilterBuilder.GroupPanel) root.parts().get(1));
    // drop the last row (d) into the ANY group, as a drag would (TransferHandler, no real XDnD)
    java.awt.Component rowD = edt(() -> root.parts().get(2));
    boolean dropped =
        edt(
            () ->
                fb.dropHandler()
                    .importData(
                        new javax.swing.TransferHandler.TransferSupport(
                            any.rowsPanel(), FilterBuilder.transferable(rowD))));
    assertThat(dropped).isTrue();
    onEdtRun(fb::applyNow);
    assertThat(edt(() -> bar().spec().root()))
        .isEqualTo(Group.and(List.of(a, new Group(Op.OR, List.of(b, c, d), false))));
    // a group can't go into itself; a row moves to a place in another group
    assertThat(edt(() -> fb.canMove(any, any))).isFalse();
    assertThat(edt(() -> fb.move(any, any, 0))).isFalse();
    java.awt.Component rowB = edt(() -> any.parts().get(0));
    assertThat(edt(() -> fb.move(rowB, root, 0))).isTrue();
    onEdtRun(fb::applyNow);
    assertThat(edt(() -> bar().spec().root()))
        .isEqualTo(Group.and(List.of(b, a, new Group(Op.OR, List.of(c, d), false))));
    // groups move too, and their names follow the new depth; nesting stops at 4 levels
    FilterBuilder.GroupPanel inner = edt(() -> any.addGroup(Op.AND));
    assertThat(edt(inner::getName)).isEqualTo("group3");
    FilterBuilder.GroupPanel deep = edt(() -> inner.addGroup(Op.OR));
    assertThat(edt(deep::depth)).isEqualTo(4);
    assertThat(edt(() -> fb.canMove(any, inner))).isFalse(); // into its own group
    FilterBuilder.GroupPanel other = edt(() -> root.addGroup(Op.AND));
    assertThat(edt(() -> fb.canMove(any, other))).as("would be 5 levels deep").isFalse();
    assertThat(edt(() -> fb.move(deep, root, 0))).isTrue();
    assertThat(edt(deep::getName)).isEqualTo("group2");
    // keyboard: Mod+↓ moves the focused row down within its group; undo puts it back
    onEdtRun(
        () -> fb.load(new FilterSpec(VERSION_ONE, "items", Group.and(List.of(a, b, c))), true));
    java.awt.Component first = edt(() -> fb.root().parts().get(0));
    javax.swing.JComponent focus =
        edt(() -> ((FilterBuilder.CondRow) first).editor().focusTarget());
    robot.focus(focus);
    robot.pressKey(MOD);
    robot.pressAndReleaseKeys(KeyEvent.VK_DOWN);
    robot.releaseKey(MOD);
    robot.waitForIdle();
    onEdtRun(fb::applyNow);
    assertThat(edt(() -> bar().spec().root())).isEqualTo(Group.and(List.of(b, a, c)));
    robot.pressKey(MOD);
    robot.pressAndReleaseKeys(KeyEvent.VK_UP);
    robot.releaseKey(MOD);
    robot.waitForIdle();
    onEdtRun(fb::applyNow);
    assertThat(edt(() -> bar().spec().root())).isEqualTo(Group.and(List.of(a, b, c)));
    onEdtRun(fb::undo);
    assertThat(edt(() -> bar().spec().root())).isEqualTo(Group.and(List.of(b, a, c)));
    onEdtRun(
        () -> {
          fb.keep();
          bar().clearAll();
        });
  }

  static final int VERSION_ONE = FilterSpec.VERSION;
  static final int MOD =
      System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("mac")
          ? KeyEvent.VK_META
          : KeyEvent.VK_CONTROL;

  /** FILTERS 4.2: every group has a NOT toggle, not only a group loaded negated. */
  @Test
  void groupNotToggleNegatesTheGroup() throws Exception {
    FilterBuilder b = edt(() -> bar().openBuilder());
    Group any =
        new Group(
            Op.OR,
            List.of(
                Cond.of("name", Cmp.CONTAINS, "server"), Cond.of("name", Cmp.CONTAINS, "router")),
            false);
    edt(
        () -> {
          b.load(new FilterSpec(FilterSpec.VERSION, "items", Group.and(List.of(any))), true);
          return null;
        });
    FilterBuilder.GroupPanel g = edt(() -> (FilterBuilder.GroupPanel) b.root().parts().get(0));
    AbstractButton not = edt(g::notToggle);
    assertThat(edt(not::isShowing))
        .as("the toggle is shown on a group that isn't negated")
        .isTrue();
    assertThat(edt(() -> b.root().notToggle().isShowing())).isTrue();
    robot.click(not);
    edt(
        () -> {
          b.applyNow();
          return null;
        });
    FilterSpec want =
        new FilterSpec(
            FilterSpec.VERSION, "items", Group.and(List.of(new Group(Op.OR, any.items(), true))));
    assertThat(edt(() -> bar().spec().root())).isEqualTo(want.root());
    List<String> rows = names(want);
    assertThat(rows).doesNotContain("Big server", "Router").contains("Core switch");
    assertThat(eventually(this::shownNames, rows::equals)).isEqualTo(rows);
    // and back off again
    robot.click(not);
    edt(
        () -> {
          b.applyNow();
          return null;
        });
    assertThat(edt(() -> ((Group) bar().spec().root().items().get(0)).not())).isFalse();
    edt(
        () -> {
          b.keep();
          bar().clearAll(); // the next test starts from no filter
          return null;
        });
  }

  /** FILTERS 7.3: the open view comes back on start, changed or not, not only its filter. */
  @Test
  void theOpenViewIsRestored() throws Exception {
    ViewService vs = new ViewService(t.db);
    ViewService.View v =
        vs.save(
            t.editor,
            new ViewService.Input(
                null,
                0,
                "items",
                "Restored switches",
                FilterSpec.of("items", Cond.of("name", Cmp.CONTAINS, "switch")),
                "name",
                null,
                null,
                false,
                false,
                false,
                null,
                false));
    edt(
        () -> {
          screen.openView(v);
          return null;
        });
    List<String> want = names("name:switch");
    assertThat(eventually(this::shownNames, want::equals)).isEqualTo(want);
    // opening a view records it for Manage Views' "last used" (5.6)
    assertThat(eventually(() -> vs.lastUsed(t.editor).containsKey(v.id()), b -> b)).isTrue();
    eventually(
        () -> new ViewService(t.db).lastState(t.editor, "items").orElse(""),
        s -> s.contains(v.id().toString()));
    ItemsScreen again = restart();
    ViewService.View back = eventually(() -> edt(() -> again.openView()), x -> x != null);
    assertThat(back.id()).isEqualTo(v.id());
    assertThat(edt(again::title)).isEqualTo("Restored switches");
    assertThat(eventually(() -> edt(() -> again.filterBar().spec().isEmpty()), b -> !b)).isFalse();
    assertThat(
            edt(
                () ->
                    find(again.component(), "viewModified", javax.swing.JLabel.class).isVisible()))
        .isFalse();
    // changed after opening: the change and the view both come back, shown as Modified
    edt(
        () -> {
          bar().addCondition(Cond.of("name", Cmp.CONTAINS, "core"));
          return null;
        });
    eventually(
        () -> new ViewService(t.db).lastState(t.editor, "items").orElse(""),
        s -> s.contains("core") && s.contains(v.id().toString()));
    ItemsScreen third = restart();
    eventually(() -> edt(third::openView), x -> x != null);
    eventually(() -> edt(() -> FilterTrees.conditions(third.filterBar().spec())), n -> n == 2);
    assertThat(edt(third::title)).isEqualTo("Restored switches");
    assertThat(
            eventually(
                () ->
                    edt(
                        () ->
                            find(third.component(), "viewModified", javax.swing.JLabel.class)
                                .isVisible()),
                b -> b))
        .isTrue();
    // a deleted view isn't restored; the filter still is
    vs.delete(t.editor, v.id());
    ItemsScreen fourth = restart();
    eventually(() -> edt(() -> FilterTrees.conditions(fourth.filterBar().spec())), n -> n == 2);
    assertThat(edt(() -> fourth.openView() == null)).isTrue();
    assertThat(edt(fourth::title)).isEqualTo("Items");
    // the restarted lists save their state after loading: let them, then leave no filter behind
    Thread.sleep(1000);
    onEdtRun(() -> bar().clearAll());
    eventually(
        () -> new ViewService(t.db).lastState(t.editor, "items").orElse(""),
        s -> !s.contains("switch"));
  }

  /** A new Items screen in a new window, as after a restart. */
  ItemsScreen restart() throws InterruptedException {
    ItemsScreen again = edt(() -> new ItemsScreen(ctx(t.editor), i -> {}, () -> {}));
    edt(
        () -> {
          JFrame f = new JFrame("again");
          f.setContentPane(again.component());
          f.setSize(1000, 700);
          f.setVisible(true);
          again.open(null);
          return null;
        });
    eventually(() -> edt(() -> again.filterBar().countText()), c -> c.contains("item"));
    return again;
  }

  @Test
  void theLastFilterIsRestored() throws Exception {
    edt(
        () -> {
          bar().setSpec(FilterSpec.of("items", Cond.of("name", Cmp.CONTAINS, "switch")));
          return null;
        });
    List<String> want = names("name:switch");
    assertThat(eventually(this::shownNames, want::equals)).isEqualTo(want);
    eventually(
        () -> new ViewService(t.db).lastState(t.editor, "items").orElse(""),
        s -> s.contains("switch"));
    // a new window (a restart): the same filter comes back
    ItemsScreen again = edt(() -> new ItemsScreen(ctx(t.editor), i -> {}, () -> {}));
    edt(
        () -> {
          JFrame f = new JFrame("again");
          f.setContentPane(again.component());
          f.setSize(1000, 700);
          f.setVisible(true);
          again.open(null);
          return null;
        });
    FilterSpec restored = eventually(() -> edt(() -> again.filterBar().spec()), s -> !s.isEmpty());
    assertThat(restored.root()).isEqualTo(edt(() -> bar().spec().root()));
  }
}
