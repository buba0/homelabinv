package dev.homelabinv.desktop.views;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ItemFields;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.filter.FilterHost;
import dev.homelabinv.desktop.frame.SidebarNav;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * FILTERS.md 9.2 UI for saved views, with a fake list screen: save and pin a view, its count in the
 * sidebar, sharing rules, built-ins read-only, the Views menu's Modified section, stale saves, and
 * a Manage Views export → import round trip. Alt+1 on the real window is in GuiSmokeTest.
 */
class ViewsGuiTest {
  static TestDb t;
  static ViewService vs;
  static SearchService search;
  static JFrame owner;

  final java.util.Set<Window> before =
      java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

  /** A list screen as far as the views UI is concerned. */
  static final class FakeHost implements FilterHost {
    FilterSpec spec = FilterSpec.empty("items");
    String sort = "name";
    List<String> columns = List.of("asset_tag", "name");
    View open;
    final List<View> opened = new ArrayList<>();

    @Override
    public String screen() {
      return "items";
    }

    @Override
    public FieldRegistry registry() {
      return ItemFields.builtInRegistry();
    }

    @Override
    public FilterSpec spec() {
      return spec;
    }

    @Override
    public void setSpec(FilterSpec spec) {
      this.spec = spec;
    }

    @Override
    public String sort() {
      return sort;
    }

    @Override
    public void setSort(String sort) {
      this.sort = sort;
    }

    @Override
    public List<String> columns() {
      return columns;
    }

    @Override
    public void setColumns(List<String> columns) {
      this.columns = columns;
    }

    @Override
    public View openView() {
      return open;
    }

    @Override
    public void openView(View view) {
      open = view;
      opened.add(view);
      if (view == null) {
        spec = FilterSpec.empty("items");
      } else {
        spec = vs.spec(view);
        // like a real list: what the view doesn't store goes back to the default
        sort = view.sort() != null ? view.sort() : "asset_tag";
        columns = view.columns() != null ? view.columns() : List.of("asset_tag", "name");
      }
    }

    @Override
    public int count() {
      return search.count(spec);
    }
  }

  @BeforeAll
  static void start() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    t = TestDb.fresh("viewsgui");
    vs = new ViewService(t.db);
    search = new SearchService(t.db);
    ItemService items = new ItemService(t.db);
    dev.homelabinv.core.domain.Location shelf =
        new dev.homelabinv.core.service.LocationService(t.db)
            .create(
                t.editor,
                new dev.homelabinv.core.service.LocationService.LocationInput(
                    "View shelf",
                    "VSHELF",
                    dev.homelabinv.core.domain.LocationType.SITE,
                    null,
                    null,
                    null,
                    null,
                    false,
                    null));
    for (String n : List.of("Loose cable", "Loose drive", "Loose fan")) {
      items.create(
          t.editor,
          Map.of("name", n, "category", "Tool", "location_id", shelf.id()),
          Map.of(),
          List.of());
    }
    owner =
        GuiActionRunner.execute(
            () -> {
              JFrame f = new JFrame("views owner");
              f.setSize(600, 400);
              f.setVisible(true);
              return f;
            });
  }

  @AfterAll
  static void stop() {
    if (owner != null) {
      onEdt(owner::dispose);
    }
    if (t != null) {
      t.close();
    }
  }

  @BeforeEach
  void remember() {
    before.addAll(java.util.Arrays.asList(edt(Window::getWindows)));
  }

  @AfterEach
  void close() {
    // only our own windows: disposing another test's MainFrame would end the JVM
    onEdt(
        () -> {
          for (Window w : Window.getWindows()) {
            if (!before.contains(w) && !(w instanceof dev.homelabinv.desktop.frame.MainFrame)) {
              w.dispose();
            }
          }
        });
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

  // ------------------------------------------------------------------ tests

  @Test
  void saveAViewPinItAndSeeItsCountInTheSidebar() throws Exception {
    FakeHost host = new FakeHost();
    host.spec = search.parse("loc:VSHELF \"Loose\"");
    AppContext ctx = ctx(t.editor);
    SwingUtilities.invokeLater(() -> ViewsUi.save(ctx, host, owner, true));
    SaveViewDialog d = (SaveViewDialog) window(w -> w instanceof SaveViewDialog);
    assertThat(edt(d::getTitle)).isEqualTo("Save as View");
    assertThat(edt(() -> d.name.getText())).as("name made from the filter").isNotBlank();
    assertThat(edt(() -> d.pin.isSelected())).isTrue();
    assertThat(edt(() -> d.shortcut.getSelectedItem())).isEqualTo(1);
    assertThat(edt(() -> d.save.isVisible())).isFalse();
    onEdt(
        () -> {
          d.name.setText("Loose ends");
          d.warn.setSelected(true);
          d.colour.setSelectedItem("orange");
          d.saveNew.doClick();
        });
    eventually(() -> host.open, v -> v != null);
    View saved = vs.byName(t.editor, "items", "Loose ends").orElseThrow();
    assertThat(saved.pinned()).isTrue();
    assertThat(saved.shortcut()).isEqualTo(1);
    assertThat(saved.colour()).isEqualTo("orange");
    assertThat(saved.sort()).isEqualTo("name");
    assertThat(saved.columns()).containsExactly("asset_tag", "name");
    assertThat(host.open.id()).isEqualTo(saved.id());

    // the sidebar shows it under VIEWS with its count, amber because it warns when not empty
    SidebarNav nav =
        edt(
            () ->
                new SidebarNav(
                    List.of(
                        new SidebarNav.Entry("Items", "items", "item", "INVENTORY"),
                        new SidebarNav.Entry("Manage views…", "view.manage", "settings", "VIEWS"),
                        new SidebarNav.Entry("Reports", "reports", "chart", "INSIGHTS")),
                    (s, a) -> {}));
    List<View> pinned = vs.pinned(t.editor);
    onEdt(() -> nav.setViews(pinned));
    assertThat(edt(nav::labels)).containsExactly("Items", "Loose ends", "Manage views…", "Reports");
    ViewCounts counts = new ViewCounts(ctx);
    onEdt(() -> counts.refresh(pinned, false, (v, c) -> nav.setViewCount(v.id(), c)));
    String expected = String.valueOf(search.count(vs.spec(saved)));
    assertThat(eventually(() -> edt(() -> nav.viewBadge("Loose ends")), expected::equals))
        .isEqualTo("3");
    assertThat(edt(() -> nav.viewWarns("Loose ends"))).isTrue();
  }

  @Test
  void untickedPartsStayAsTheUserHasThem() throws Exception {
    FakeHost host = new FakeHost();
    host.spec = search.parse("\"Loose fan\"");
    host.columns = List.of("name", "status");
    host.sort = "-name";
    SwingUtilities.invokeLater(() -> ViewsUi.save(ctx(t.editor), host, owner, true));
    SaveViewDialog d = (SaveViewDialog) window(w -> w instanceof SaveViewDialog);
    onEdt(
        () -> {
          d.name.setText("Filter only");
          d.keepSort.setSelected(false);
          d.keepColumns.setSelected(false);
          d.pin.setSelected(false);
          d.saveNew.doClick();
        });
    eventually(() -> host.open, v -> v != null);
    View saved = vs.byName(t.editor, "items", "Filter only").orElseThrow();
    assertThat(saved.sort()).isNull();
    assertThat(saved.columns()).isNull();
    assertThat(saved.pinned()).isFalse();
    assertThat(eventually(() -> host.columns, c -> c.equals(List.of("name", "status"))))
        .containsExactly("name", "status");
    assertThat(host.sort).isEqualTo("-name");
  }

  @Test
  void viewersCantShareAndOnlyAdminsSetTheDefaultForEveryone() throws Exception {
    FakeHost host = new FakeHost();
    SwingUtilities.invokeLater(() -> ViewsUi.save(ctx(t.viewer), host, owner, true));
    SaveViewDialog d = (SaveViewDialog) window(w -> w instanceof SaveViewDialog);
    assertThat(edt(() -> d.everyone.isEnabled())).isFalse();
    assertThat(edt(() -> d.onlyMe.isSelected())).isTrue();
    assertThat(edt(() -> d.defaultAll.isVisible())).isFalse();
    onEdt(d::dispose);

    SwingUtilities.invokeLater(() -> ViewsUi.save(ctx(t.admin), host, owner, true));
    SaveViewDialog a = (SaveViewDialog) window(w -> w instanceof SaveViewDialog && w != d);
    assertThat(edt(() -> a.everyone.isEnabled())).isTrue();
    assertThat(edt(() -> a.defaultAll.isVisible())).isTrue();
  }

  @Test
  void builtInViewsAreReadOnly() throws Exception {
    View overdue = vs.byName(t.editor, "items", "Overdue").orElseThrow();
    assertThat(overdue.kind()).isEqualTo(ViewService.Kind.BUILTIN);
    FakeHost host = new FakeHost();
    onEdt(() -> host.openView(overdue));
    SwingUtilities.invokeLater(() -> ViewsUi.save(ctx(t.admin), host, owner, false));
    SaveViewDialog d = (SaveViewDialog) window(w -> w instanceof SaveViewDialog);
    assertThat(edt(d::getTitle)).isEqualTo("Save as View");
    assertThat(edt(() -> d.save.isVisible())).as("no overwrite").isFalse();
    assertThat(edt(() -> d.name.getText())).isEqualTo("Overdue copy");
    onEdt(d.saveNew::doClick);
    View copy = eventually(() -> host.open, v -> v != null && !v.id().equals(overdue.id()));
    assertThat(copy.kind()).isEqualTo(ViewService.Kind.MINE);
    assertThat(copy.name()).isEqualTo("Overdue copy");
    assertThat(vs.find(t.admin, overdue.id()).orElseThrow().version()).isEqualTo(overdue.version());
  }

  @Test
  void theViewsMenuShowsGroupsCountsAndModified() throws Exception {
    AppContext ctx = ctx(t.editor);
    View mine = save(t.editor, "Menu view", "\"Loose\"");
    FakeHost host = new FakeHost();
    onEdt(() -> host.openView(mine));
    JButton anchor = edt(() -> new JButton("Views"));
    onEdt(
        () -> {
          owner.getContentPane().add(anchor);
          owner.revalidate();
        });
    ViewsMenu.last = null;
    onEdt(() -> ViewsUi.showMenu(ctx, host, anchor));
    JPopupMenu m = eventually(() -> ViewsMenu.last, x -> x != null);
    assertThat(texts(m)).contains("All items", "My views", "Built-in views", "New View…");
    assertThat(texts(m)).noneMatch(s -> s.startsWith("●"));
    assertThat(eventually(() -> texts(m), l -> l.contains("Menu view  (3)")))
        .contains("Menu view  (3)");
    onEdt(() -> m.setVisible(false));

    // change the filter: the open view is Modified, with Save / Save as New / Revert
    host.spec = search.parse("\"Loose fan\"");
    ViewsMenu.last = null;
    onEdt(() -> ViewsUi.showMenu(ctx, host, anchor));
    JPopupMenu m2 = eventually(() -> ViewsMenu.last, x -> x != null);
    assertThat(texts(m2)).contains("● Menu view – Modified", "Save", "Save as New…", "Revert");
    JMenuItem revert = item(m2, "Revert");
    onEdt(revert::doClick);
    assertThat(host.spec).isEqualTo(vs.spec(mine));
    onEdt(() -> m2.setVisible(false));
  }

  @Test
  void aStaleSaveAndANameClashShowInline() throws Exception {
    View v = save(t.editor, "Stale one", "\"Loose\"");
    save(t.editor, "Taken name", "\"Loose\"");
    FakeHost host = new FakeHost();
    onEdt(() -> host.openView(v));
    host.spec = search.parse("\"Loose drive\"");
    SwingUtilities.invokeLater(() -> ViewsUi.save(ctx(t.editor), host, owner, false));
    SaveViewDialog d = (SaveViewDialog) window(w -> w instanceof SaveViewDialog);
    assertThat(edt(() -> d.save.isVisible())).isTrue();
    // someone else saves it meanwhile
    vs.save(t.editor, ViewsUi.withName(ViewsUi.input(v, vs.spec(v)), "Stale one"));
    onEdt(d.save::doClick);
    assertThat(eventually(() -> edt(() -> d.error.isVisible()), b -> b)).isTrue();
    assertThat(edt(() -> text(d.error))).contains("changed by someone else");
    // Save as New with a name that's taken
    onEdt(
        () -> {
          d.name.setText("Taken name");
          d.saveNew.doClick();
        });
    assertThat(eventually(() -> edt(() -> text(d.error)), s -> s.contains("already")))
        .contains("Taken name");
    assertThat(edt(d::isDisplayable)).isTrue();
  }

  @Test
  void manageViewsExportsAndImportsAView(@TempDir Path dir) throws Exception {
    View v = save(t.editor, "Exported view", "loc:VSHELF \"Loose\"");
    AppContext ctx = ctx(t.editor);
    Path file = dir.resolve("exported.homelabinv-view.json");
    AtomicReference<Path> pick = new AtomicReference<>(file);
    var original = ManageViewsWindow.chooser;
    ManageViewsWindow.chooser = a -> pick.get();
    try {
      ManageViewsWindow w = edt(() -> ManageViewsWindow.open(ctx, owner));
      eventually(
          () -> edt(w::views), l -> l.stream().anyMatch(x -> x.name().equals("Exported view")));
      assertThat(edt(w::views))
          .anyMatch(x -> x.kind() == ViewService.Kind.BUILTIN)
          .anyMatch(x -> x.name().equals("Exported view"));
      onEdt(() -> w.select("Overdue"));
      assertThat(edt(() -> w.delete.isEnabled())).as("built-ins can't be deleted").isFalse();
      assertThat(edt(() -> w.rename.isEnabled())).isFalse();
      onEdt(() -> w.select("Exported view"));
      assertThat(edt(() -> w.delete.isEnabled())).isTrue();
      // "Last used" (5.6): empty until the view is opened, then "just now"
      assertThat(edt(() -> w.lastUsedText("Exported view"))).isEmpty();
      vs.markUsed(t.editor, v.id());
      onEdt(w::reload);
      assertThat(eventually(() -> edt(() -> w.lastUsedText("Exported view")), s -> !s.isEmpty()))
          .isEqualTo("just now");
      onEdt(w.export::doClick);
      eventually(() -> Files.exists(file) && edt(() -> text(w.note)).contains("Exported"), b -> b);
      assertThat(Files.readString(file)).contains("\"format\" : \"homelabinv-view\"");
      // import it back: a new view with a free name and the same filter
      onEdt(w.importFile::doClick);
      View back =
          eventually(
              () -> vs.byName(t.editor, "items", "Exported view 2").orElse(null), x -> x != null);
      assertThat(back.query()).isEqualTo(v.query());
      assertThat(back.sort()).isEqualTo(v.sort());
      // the note follows on the EDT once the import's background save is done
      assertThat(eventually(() -> edt(() -> text(w.note)), x -> x.contains("Imported")))
          .contains("Imported \"Exported view 2\"");
      // a field this install doesn't have is dropped and listed
      Files.writeString(
          file,
          Files.readString(file)
              .replaceFirst("\"field\" : \"[^\"]+\"", "\"field\" : \"cf:gone\"")
              .replace("\"name\" : \"Exported view\"", "\"name\" : \"Odd view\""));
      onEdt(w.importFile::doClick);
      eventually(() -> edt(() -> text(w.note)), s -> s.contains("Odd view"));
      assertThat(edt(() -> text(w.note))).contains("Dropped").contains("cf:gone");
      eventually(() -> edt(w::views), l -> l.stream().anyMatch(x -> x.name().equals("Odd view")));
    } finally {
      ManageViewsWindow.chooser = original;
    }
  }

  @Test
  void slowCountsShowEllipsisAndAreNotRefreshedAutomatically() throws Exception {
    View v = save(t.editor, "Slow view", "\"Loose\"");
    ViewCounts counts = new ViewCounts(ctx(t.editor));
    long[] now = {1_000};
    counts.testing(() -> now[0], -1); // every count is "slow"
    List<ViewCounts.Count> got = new java.util.concurrent.CopyOnWriteArrayList<>();
    onEdt(() -> counts.refresh(List.of(v), false, (x, c) -> got.add(c)));
    eventually(() -> got.size(), n -> n == 1);
    assertThat(got.get(0).text()).isEqualTo("…");
    now[0] += 60_000;
    onEdt(() -> counts.refresh(List.of(v), false, (x, c) -> got.add(c)));
    Thread.sleep(500);
    assertThat(got).hasSize(1);
    // Refresh Count (sidebar / Views menu) counts it anyway and shows the number, slow or not
    onEdt(() -> counts.refresh(List.of(v), true, (x, c) -> got.add(c)));
    eventually(() -> got.size(), n -> n == 2);
    assertThat(got.get(1).text()).isEqualTo("3");
    assertThat(edt(() -> counts.slow(v.id()))).isTrue();
    // … and it still isn't refreshed by itself
    now[0] += 60_000;
    onEdt(() -> counts.refresh(List.of(v), false, (x, c) -> got.add(c)));
    Thread.sleep(500);
    assertThat(got).hasSize(2);
    assertThat(edt(() -> counts.get(v.id()).text())).isEqualTo("3");
    // a normal count is throttled to once every 10 s
    ViewCounts fast = new ViewCounts(ctx(t.editor));
    fast.testing(() -> now[0], 60_000);
    List<ViewCounts.Count> f = new java.util.concurrent.CopyOnWriteArrayList<>();
    onEdt(() -> fast.refresh(List.of(v), false, (x, c) -> f.add(c)));
    eventually(() -> f.size(), n -> n == 1);
    now[0] += 5_000;
    onEdt(() -> fast.refresh(List.of(v), false, (x, c) -> f.add(c)));
    Thread.sleep(500);
    assertThat(f).hasSize(1);
    now[0] += 6_000;
    onEdt(() -> fast.refresh(List.of(v), false, (x, c) -> f.add(c)));
    eventually(() -> f.size(), n -> n == 2);
    assertThat(f.get(1).text()).isEqualTo("3");
  }

  @Test
  void theViewsMenuRefreshesSlowCountsWhenAsked() throws Exception {
    // the admin's counts: the cache is per user, so the other tests' counts stay normal
    AppContext ctx = ctx(t.admin);
    View v = save(t.admin, "Slow menu view", "\"Loose\"");
    ViewCounts shared = edt(() -> ViewCounts.shared(ctx));
    onEdt(() -> shared.testing(System::currentTimeMillis, -1)); // every count is "slow"
    try {
      FakeHost host = new FakeHost();
      JButton anchor = edt(() -> new JButton("Views"));
      ViewsMenu.Loaded l = new ViewsMenu.Loaded(vs.list(t.admin, "items"), null);
      JPopupMenu m = edt(() -> ViewsMenu.build(ctx, host, anchor, l));
      JMenuItem it =
          eventually(
              () -> item(m, "Slow menu view  (…)"),
              x -> x != null && edt(() -> shared.get(v.id()) != null));
      assertThat(it).isNotNull();
      // every view of the menu has been counted (all "slow" here)
      eventually(
          () -> edt(() -> l.views().stream().allMatch(x -> shared.get(x.id()) != null)), b -> b);
      JButton refresh = find(m, "viewsRefreshCounts", JButton.class);
      assertThat(eventually(() -> edt(refresh::isVisible), b -> b)).isTrue();
      // a second menu shows "…" from the shared cache at once and doesn't count it again
      JPopupMenu m2 = edt(() -> ViewsMenu.build(ctx, host, anchor, l));
      assertThat(texts(m2)).contains("Slow menu view  (…)");
      onEdt(refresh::doClick);
      assertThat(eventually(() -> texts(m), x -> x.contains("Slow menu view  (3)")))
          .contains("Slow menu view  (3)");
      assertThat(eventually(() -> edt(refresh::isVisible), b -> !b)).isFalse();
    } finally {
      onEdt(() -> shared.testing(System::currentTimeMillis, ViewCounts.SLOW_MS));
    }
  }

  /** FILTERS 5.1: a search box at the top of the Views menu when there are more than 10. */
  @Test
  void theViewsMenuSearchBoxNarrowsTheViews() throws Exception {
    AppContext ctx = ctx(t.viewer);
    for (int i = 1; i <= 11; i++) {
      save(t.viewer, String.format("Shelf view %02d", i), "\"Loose\"");
    }
    save(t.viewer, "Other view", "\"Loose\"");
    List<View> all = vs.list(t.viewer, "items");
    assertThat(all.size()).isGreaterThan(10);
    JPopupMenu m =
        edt(
            () ->
                ViewsMenu.build(
                    ctx, new FakeHost(), new JButton("Views"), new ViewsMenu.Loaded(all, null)));
    javax.swing.JTextField search = find(m, "viewsSearch", javax.swing.JTextField.class);
    assertThat(search).as("search box with more than 10 views").isNotNull();
    onEdt(() -> search.setText("view 1"));
    List<String> shown = visibleViews(m);
    assertThat(shown).containsExactlyInAnyOrder("Shelf view 10", "Shelf view 11");
    onEdt(() -> search.setText("OTHER"));
    assertThat(visibleViews(m)).containsExactly("Other view");
    onEdt(() -> search.setText(""));
    assertThat(visibleViews(m)).hasSize(all.size());
    // with 10 or fewer there is no search box
    JPopupMenu few =
        edt(
            () ->
                ViewsMenu.build(
                    ctx,
                    new FakeHost(),
                    new JButton("Views"),
                    new ViewsMenu.Loaded(all.subList(0, 10), null)));
    assertThat(find(few, "viewsSearch", javax.swing.JTextField.class)).isNull();
  }

  static List<String> visibleViews(JPopupMenu m) {
    return edt(
        () -> {
          List<String> out = new ArrayList<>();
          for (Component c : m.getComponents()) {
            if (c instanceof JMenuItem it
                && it.isVisible()
                && it.getClientProperty("view.name") != null) {
              out.add((String) it.getClientProperty("view.name"));
            }
          }
          return out;
        });
  }

  static <T extends Component> T find(Container c, String name, Class<T> type) {
    return edt(
        () -> {
          // Ui.named sets the accessible name (and tooltip), not the component name
          for (Component k : c.getComponents()) {
            if (type.isInstance(k)
                && (name.equals(k.getName())
                    || k instanceof javax.swing.JComponent jc
                        && name.equals(jc.getAccessibleContext().getAccessibleName()))) {
              return type.cast(k);
            }
          }
          return null;
        });
  }

  @Test
  void draggingAPinnedViewReordersTheSidebar() throws Exception {
    Actor a = t.viewer;
    View one = save(a, "Drag one", "\"Loose\"");
    View two = save(a, "Drag two", "\"Loose\"");
    vs.pin(a, one.id(), true);
    vs.pin(a, two.id(), true);
    SidebarNav nav =
        edt(
            () ->
                new SidebarNav(
                    List.of(
                        new SidebarNav.Entry("Manage views…", "view.manage", "settings", "VIEWS")),
                    (s, x) -> {}));
    List<List<View>> orders = new ArrayList<>();
    onEdt(
        () -> {
          nav.setViews(vs.pinned(a));
          nav.onViewsReordered(orders::add);
          nav.move("Drag two", 0);
        });
    assertThat(orders).hasSize(1);
    vs.reorder(a, orders.get(0).stream().map(View::id).toList());
    assertThat(vs.pinned(a)).extracting(View::name).startsWith("Drag two", "Drag one");
    assertThat(edt(nav::labels)).startsWith("Drag two", "Drag one");
  }

  // ---------------------------------------------------------------- helpers

  static View save(Actor a, String name, String filter) {
    return vs.save(
        a,
        new ViewService.Input(
            null,
            0,
            "items",
            name,
            search.parse(filter),
            "name",
            null,
            null,
            false,
            false,
            false,
            null,
            false));
  }

  static List<String> texts(JPopupMenu m) {
    return edt(
        () -> {
          List<String> out = new ArrayList<>();
          for (Component c : m.getComponents()) {
            if (c instanceof JMenuItem it) {
              out.add(it.getText());
            }
          }
          return out;
        });
  }

  static JMenuItem item(JPopupMenu m, String text) {
    return edt(
        () -> {
          for (Component c : m.getComponents()) {
            if (c instanceof JMenuItem it && text.equals(it.getText())) {
              return it;
            }
          }
          return null;
        });
  }

  /** All text under a component (InlineMessage uses a text area). */
  static String text(Container c) {
    StringBuilder b = new StringBuilder();
    for (Component k : c.getComponents()) {
      if (k instanceof javax.swing.text.JTextComponent tc) {
        b.append(tc.getText());
      } else if (k instanceof javax.swing.JLabel l) {
        b.append(l.getText());
      } else if (k instanceof Container cc) {
        b.append(text(cc));
      }
    }
    return b.toString();
  }

  static <T> T eventually(Supplier<T> s, Predicate<T> ok) throws InterruptedException {
    long end = System.currentTimeMillis() + 20_000;
    T v = s.get();
    while (!ok.test(v) && System.currentTimeMillis() < end) {
      Thread.sleep(100);
      v = s.get();
    }
    return v;
  }

  static void onEdt(Runnable r) {
    GuiActionRunner.execute(
        () -> {
          r.run();
          return null;
        });
  }

  static <T> T edt(Supplier<T> s) {
    return GuiActionRunner.execute(s::get);
  }

  static Window window(Predicate<Window> p) throws InterruptedException {
    return eventually(
        () ->
            edt(
                () -> {
                  for (Window w : Window.getWindows()) {
                    if (w.isShowing() && p.test(w)) {
                      return w;
                    }
                  }
                  return null;
                }),
        w -> w != null);
  }
}
