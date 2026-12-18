package dev.homelabinv.desktop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.theme.NimbusTheme;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import javax.swing.JButton;
import org.assertj.swing.core.BasicRobot;
import org.assertj.swing.core.GenericTypeMatcher;
import org.assertj.swing.core.Robot;
import org.assertj.swing.edt.GuiActionRunner;
import org.assertj.swing.finder.WindowFinder;
import org.assertj.swing.fixture.DialogFixture;
import org.assertj.swing.fixture.FrameFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * SPEC 16.3 "GUI smoke" (AssertJ-Swing, Xvfb in CI): app starts with Nimbus active, login works,
 * add item, move item. Phase 4 adds the status dialog check. Skipped when there is no display.
 */
class GuiSmokeTest {
  @TempDir static Path dir;
  static TestDb t;
  static Robot robot;
  static FrameFixture frame;
  static Location shelf;
  static Location bin;
  static Location rackA;

  /** FIXES F-05: plain text fields for tags, codes or locations seen in any dialog. */
  static final java.util.Set<String> plainRefFields =
      java.util.concurrent.ConcurrentHashMap.newKeySet();

  static final java.util.Set<String> dialogsChecked =
      java.util.concurrent.ConcurrentHashMap.newKeySet();

  /**
   * Every dialog opened during the run is checked for bare JTextFields named *Tag/*Code/*Location.
   */
  static void watchDialogs() {
    java.awt.Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            e -> {
              if (e.getID() == java.awt.event.WindowEvent.WINDOW_OPENED
                  && e.getSource() instanceof java.awt.Window w) {
                opened.add(w);
              }
              if (e.getID() == java.awt.event.WindowEvent.WINDOW_OPENED
                  && e.getSource() instanceof javax.swing.JDialog d) {
                dialogsChecked.add(String.valueOf(d.getTitle()));
                scanFields(d, d.getTitle());
              }
            },
            java.awt.AWTEvent.WINDOW_EVENT_MASK);
  }

  /** Windows whose WINDOW_OPENED has been delivered (their initial focus request has run). */
  static final java.util.Set<java.awt.Window> opened =
      java.util.Collections.synchronizedSet(
          java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

  /**
   * Waits until a dialog found "showing" is really ready for typing: WINDOW_OPENED delivered (the
   * form's windowOpened handler moves the focus to the category or the name), the window active
   * (the window manager maps and activates it asynchronously) and the focus inside it. Typing
   * before that loses the focus to that late request ("Focus change to categoryPick failed").
   */
  static void ready(DialogFixture d) {
    java.awt.Window w = d.target();
    org.assertj.swing.timing.Pause.pause(
        new org.assertj.swing.timing.Condition(w.getName() + " opened, active and focused") {
          @Override
          public boolean test() {
            return GuiActionRunner.execute(
                () -> {
                  java.awt.Component f =
                      java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
                          .getFocusOwner();
                  return opened.contains(w)
                      && w.isActive()
                      && f != null
                      && javax.swing.SwingUtilities.isDescendingFrom(f, w);
                });
          }
        },
        15_000);
    robot.waitForIdle();
  }

  /** Picks a category by typing its name + Enter in a ready item form. */
  static void pickCategory(DialogFixture form, String name) {
    ready(form);
    try {
      form.textBox("categoryPick").setText(name);
      form.textBox("categoryPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    } catch (org.assertj.swing.exception.ActionFailedException e) {
      throw new AssertionError(e.getMessage() + " · " + focusReport(), e);
    }
  }

  /** A form's shown error texts, plus the focus report (for a failure message). */
  static String formReport(java.awt.Container form) {
    return GuiActionRunner.execute(
            () -> {
              StringBuilder b = new StringBuilder("errors:");
              errors(form, b);
              b.append(" · form showing: ").append(form.isShowing());
              return b.toString();
            })
        + " · "
        + focusReport();
  }

  private static void errors(java.awt.Container c, StringBuilder b) {
    for (java.awt.Component k : c.getComponents()) {
      if (k instanceof javax.swing.JLabel l
          && l.isShowing()
          && l.getName() != null
          && l.getName().toLowerCase(java.util.Locale.ROOT).contains("error")
          && !l.getText().isBlank()) {
        b.append(' ').append(l.getName()).append('=').append(l.getText());
      }
      if (k instanceof java.awt.Container cc) {
        errors(cc, b);
      }
    }
  }

  /** Who has the focus and which windows show (for a failure message). */
  static String focusReport() {
    return GuiActionRunner.execute(
        () -> {
          java.awt.KeyboardFocusManager k =
              java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager();
          StringBuilder b = new StringBuilder("focus owner: ");
          java.awt.Component f = k.getFocusOwner();
          b.append(f == null ? "none" : f.getClass().getSimpleName() + " " + f.getName());
          b.append(" · active: ")
              .append(k.getActiveWindow() == null ? "none" : k.getActiveWindow().getName());
          for (java.awt.Window w : java.awt.Window.getWindows()) {
            if (w.isShowing()) {
              b.append(" · showing ")
                  .append(w.getClass().getSimpleName())
                  .append(' ')
                  .append(w.getName())
                  .append(w.isActive() ? " (active)" : "")
                  .append(w.isFocusableWindow() ? "" : " (not focusable)");
            }
          }
          return b.toString();
        });
  }

  static void scanFields(java.awt.Container c, String where) {
    for (java.awt.Component k : c.getComponents()) {
      if (k instanceof javax.swing.JTextField f
          && !(f.getParent() instanceof dev.homelabinv.desktop.components.Picker<?>)
          && f.getName() != null
          && f.getName().matches("(?i).*(tag|code|location)$")) {
        plainRefFields.add(where + ": " + f.getName());
      }
      if (k instanceof java.awt.Container cc) {
        scanFields(cc, where);
      }
    }
  }

  @BeforeAll
  static void start() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI smoke test skipped");
    t = TestDb.fresh("gui");
    LocationService locs = new LocationService(t.db);
    Location home =
        locs.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    Location room =
        locs.create(
            t.editor,
            new LocationInput(
                "Basement", "BASE", LocationType.ROOM, home.id(), null, null, null, false, null));
    shelf =
        locs.create(
            t.editor,
            new LocationInput(
                "Shelf 2", "SH2", LocationType.SHELF, room.id(), null, null, null, false, null));
    bin =
        locs.create(
            t.editor,
            new LocationInput(
                "Bin 7",
                "BIN07",
                LocationType.CONTAINER,
                room.id(),
                null,
                null,
                null,
                false,
                null));
    rackA =
        locs.create(
            t.editor,
            new LocationInput(
                "Rack A", null, LocationType.RACK, room.id(), 42, null, null, false, null));
    watchDialogs();
    Path cfg = t.configFile(dir, "gui");
    robot = BasicRobot.robotWithCurrentAwtHierarchy();
    robot.settings().delayBetweenEvents(20);
    Thread app = new Thread(() -> App.main(new String[] {"--config", cfg.toString()}), "app-main");
    app.setDaemon(true);
    app.start();
  }

  @AfterAll
  static void stop() {
    if (robot != null) {
      robot.cleanUpWithoutDisposingWindows();
    }
    // the main window stays (closing it exits the JVM), but its refresh timers would hit this
    // test's dropped database and pop "Error" dialogs into later test classes
    for (java.awt.Window w : java.awt.Window.getWindows()) {
      if (w instanceof MainFrame f) {
        GuiActionRunner.execute(
            () -> {
              f.stopBackgroundWork();
              f.setVisible(false);
            });
      } else if (w.isShowing()) {
        GuiActionRunner.execute(w::dispose);
      }
    }
    if (t != null) {
      t.close();
    }
  }

  static <T> T eventually(Supplier<T> s, java.util.function.Predicate<T> ok)
      throws InterruptedException {
    long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    T v = s.get();
    while (!ok.test(v) && System.nanoTime() < end) {
      Thread.sleep(200);
      v = s.get();
    }
    return v;
  }

  static GenericTypeMatcher<JButton> addHere() {
    return new GenericTypeMatcher<JButton>(JButton.class) {
      @Override
      protected boolean isMatching(JButton b) {
        return b.isShowing() && "Add item here".equals(b.getText());
      }
    };
  }

  static GenericTypeMatcher<JButton> byText(String text) {
    return new GenericTypeMatcher<JButton>(JButton.class) {
      @Override
      protected boolean isMatching(JButton b) {
        return b.isShowing() && text.equals(b.getText());
      }
    };
  }

  static void waitForName(String name) {
    org.assertj.swing.timing.Pause.pause(
        new org.assertj.swing.timing.Condition(name + " showing") {
          @Override
          public boolean test() {
            return !robot
                .finder()
                .findAll(
                    frame.target(),
                    new GenericTypeMatcher<java.awt.Component>(java.awt.Component.class) {
                      @Override
                      protected boolean isMatching(java.awt.Component c) {
                        return c.isShowing() && name.equals(c.getName());
                      }
                    })
                .isEmpty();
          }
        },
        20_000);
  }

  @Test
  void startLoginAddMove() throws Exception {
    DialogFixture login =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().contains("Log in");
                  }
                })
            .withTimeout(30_000)
            .using(robot);
    assertThat(GuiActionRunner.execute(NimbusTheme::activeLookAndFeel)).isEqualTo("Nimbus");
    login.textBox("username").setText("editor");
    login.textBox("password").setText("editor-pw");
    login.button("loginButton").click();

    frame = WindowFinder.findFrame("mainFrame").withTimeout(30_000).using(robot);
    frame.requireVisible();
    assertThat(frame.target().getTitle()).contains("editor");

    // add an item at a location
    GuiActionRunner.execute(() -> ((MainFrame) frame.target()).nav().go("location", shelf.id()));
    org.assertj.swing.timing.Pause.pause(
        new org.assertj.swing.timing.Condition("location screen loaded") {
          @Override
          public boolean test() {
            return !robot.finder().findAll(frame.target(), addHere()).isEmpty();
          }
        },
        20_000);
    frame.button(addHere()).click();
    DialogFixture form =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("New item");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    // FIXES F-05: the category is a picker; typing its exact name + Enter picks it
    pickCategory(form, "Tool");
    form.textBox("name").setText("GUI smoke drill");
    form.button("saveButton").click();
    SearchService search = new SearchService(t.db);
    List<Item> found =
        eventually(
            () ->
                search.page("\"GUI smoke drill\"", Sort.parse("name"), null, 10).rows().stream()
                    .map(r -> r.item())
                    .toList(),
            l -> !l.isEmpty());
    assertThat(found).hasSize(1);
    Item drill = found.get(0);
    assertThat(drill.locationId()).isEqualTo(shelf.id());

    // move it to the bin through the Move dialog
    GuiActionRunner.execute(() -> ((MainFrame) frame.target()).openItem(drill));
    waitForName("moveItem");
    frame.button("moveItem").click();
    DialogFixture move =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("Move");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    Thread.sleep(500);
    // FIXES B-02: the filter has focus, a scanned code + Enter moves
    org.assertj.swing.timing.Pause.pause(
        new org.assertj.swing.timing.Condition("filter focused") {
          @Override
          public boolean test() {
            return move.textBox("moveToPick").target().isFocusOwner();
          }
        },
        5_000);
    move.textBox("moveToPick").setText("BIN07");
    move.textBox("moveToPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    Item moved =
        eventually(
            () -> new ItemService(t.db).get(drill.id()), i -> i.locationId().equals(bin.id()));
    assertThat(moved.locationId()).isEqualTo(bin.id());
    assertThat(t.count("SELECT COUNT(*) FROM history_events WHERE action = 'move'")).isEqualTo(1);
    // the item screen shows the new place after a refresh
    GuiActionRunner.execute(() -> ((MainFrame) frame.target()).nav().refresh());
    Thread.sleep(1500);
    assertThat(frame.textBox("itemTag").text()).isEqualTo(drill.assetTag());

    // status dialog: only the targets allowed from in_stock (editor, no override), required fields
    org.assertj.swing.timing.Pause.pause(
        new org.assertj.swing.timing.Condition("status button") {
          @Override
          public boolean test() {
            return !robot.finder().findAll(frame.target(), byText("Change status")).isEmpty();
          }
        },
        20_000);
    frame.button(byText("Change status")).click();
    DialogFixture st =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("Change status");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    java.util.List<String> combo = java.util.Arrays.asList(st.comboBox("statusTarget").contents());
    java.util.List<String> allowed =
        dev.homelabinv.core.domain.StatusTransitions.allowed(
                dev.homelabinv.core.domain.Status.IN_STOCK)
            .stream()
            .map(dev.homelabinv.core.i18n.Labels::of)
            .toList();
    assertThat(combo).containsExactlyInAnyOrderElementsOf(allowed);
    st.comboBox("statusTarget").selectItem("Lent out");
    Thread.sleep(800);
    st.textBox("field.borrower").requireVisible();
    st.button("statusSave").click(); // borrower missing → stays open with an inline error
    Thread.sleep(800);
    st.label("error.borrower").requireVisible();
    st.textBox("field.borrower").setText("Piotr");
    st.button("statusSave").click();
    Item lent =
        eventually(
            () -> new ItemService(t.db).get(drill.id()),
            i -> i.status() == dev.homelabinv.core.domain.Status.LENT_OUT);
    assertThat(lent.status()).isEqualTo(dev.homelabinv.core.domain.Status.LENT_OUT);
    Map<String, Object> unused = Map.of();
    assertThat(unused).isEmpty();

    // SPEC-MENUS 3: the menu bar, built from the shared actions
    MainFrame mf = (MainFrame) frame.target();
    List<String> menus =
        GuiActionRunner.execute(
            () -> {
              List<String> out = new java.util.ArrayList<>();
              for (int i = 0; i < mf.getJMenuBar().getMenuCount(); i++) {
                out.add(mf.getJMenuBar().getMenu(i).getText());
              }
              return out;
            });
    assertThat(menus)
        .containsExactly(
            "File", "Edit", "View", "Item", "Scan", "Tools", "Window", "Admin", "Help");
    // every shortcut in the table belongs to a registered action (dialog keys aside)
    for (String id : dev.homelabinv.desktop.actions.Shortcuts.ids()) {
      if (!id.startsWith("form.")) {
        assertThat(mf.actions().has(id)).as(id).isTrue();
      }
    }
    GuiActionRunner.execute(() -> mf.nav().refresh());
    Thread.sleep(1500);
    // the open item is the selection: Lend becomes Return for a lent item, Copy Special works
    String lendName =
        GuiActionRunner.execute(
            () -> {
              mf.actions().refreshNow();
              return (String) mf.actions().get("item.lend").getValue(javax.swing.Action.NAME);
            });
    assertThat(lendName).isEqualTo("Return");
    GuiActionRunner.execute(() -> mf.actions().run("edit.copyTag"));
    assertThat(clipboard()).isEqualTo(drill.assetTag());

    // SPEC-MENUS 8.4 clipboard: by keystroke and by the Edit menu action, in a text field
    GuiActionRunner.execute(
        () -> {
          mf.toFront();
          mf.requestFocus();
          mf.nav().go("items", null);
        });
    waitForName("itemsQuery");
    Thread.sleep(500);
    var searchBox = frame.textBox("itemsQuery");
    searchBox.setText("clip-by-key");
    searchBox.focus();
    int modKey =
        dev.homelabinv.desktop.actions.Shortcuts.mac()
            ? java.awt.event.KeyEvent.VK_META
            : java.awt.event.KeyEvent.VK_CONTROL;
    robot.pressKey(modKey);
    robot.pressAndReleaseKey(java.awt.event.KeyEvent.VK_A);
    robot.pressAndReleaseKey(java.awt.event.KeyEvent.VK_C);
    robot.releaseKey(modKey);
    robot.waitForIdle();
    assertThat(clipboard()).isEqualTo("clip-by-key");
    searchBox.setText("clip-by-menu");
    searchBox.focus();
    GuiActionRunner.execute(
        () -> {
          mf.actions().run("edit.selectAll");
          mf.actions().run("edit.copy");
        });
    assertThat(clipboard()).isEqualTo("clip-by-menu");
    searchBox.setText("");

    // FIXES B-02: Mod+O puts the cursor in the field; a scan + Enter opens the item
    GuiActionRunner.execute(() -> mf.nav().go("items", null));
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.open"));
    DialogFixture openCode = WindowFinder.findDialog("openByCode").withTimeout(10_000).using(robot);
    org.assertj.swing.timing.Pause.pause(
        new org.assertj.swing.timing.Condition("code field focused") {
          @Override
          public boolean test() {
            return openCode.textBox("openPick").target().isFocusOwner();
          }
        },
        5_000);
    openCode.textBox("openPick").setText(drill.assetTag());
    openCode.textBox("openPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    org.assertj.swing.timing.Pause.pause(
        new org.assertj.swing.timing.Condition("item opened") {
          @Override
          public boolean test() {
            return GuiActionRunner.execute(
                () ->
                    "item".equals(mf.nav().current().screen())
                        && mf.itemScreen().item() != null
                        && mf.itemScreen().item().id().equals(drill.id()));
          }
        },
        15_000);

    // FIXES F-12: sort a location's items by price, select the top row, Edit opens that item
    var bought =
        new dev.homelabinv.core.service.PurchaseService(t.db)
            .create(
                t.editor,
                new dev.homelabinv.core.service.PurchaseService.PurchaseInput(
                    "Sort shop",
                    null,
                    java.time.LocalDate.of(2026, 1, 5),
                    null,
                    "PLN",
                    null,
                    null,
                    null),
                List.of(),
                List.of(
                    new dev.homelabinv.core.service.PurchaseService.NewItems(
                        1,
                        "Tool",
                        "Sort drill cheap",
                        new java.math.BigDecimal("50"),
                        null,
                        null,
                        shelf.id()),
                    new dev.homelabinv.core.service.PurchaseService.NewItems(
                        1,
                        "Tool",
                        "Sort drill dear",
                        new java.math.BigDecimal("1200"),
                        null,
                        null,
                        shelf.id()),
                    new dev.homelabinv.core.service.PurchaseService.NewItems(
                        1,
                        "Tool",
                        "Sort drill mid",
                        new java.math.BigDecimal("300"),
                        null,
                        null,
                        shelf.id())));
    assertThat(bought.lineCount()).isEqualTo(3);
    GuiActionRunner.execute(() -> mf.nav().go("location", shelf.id()));
    waitForName("locationItems");
    org.assertj.swing.fixture.JTableFixture li =
        new org.assertj.swing.fixture.JTableFixture(
            robot, robot.finder().findByName(mf, "locationItems", javax.swing.JTable.class, false));
    eventually(() -> li.rowCount(), n -> n >= 3);
    li.tableHeader().clickColumn("Price");
    Thread.sleep(800); // two quick clicks are a double-click, which the header ignores
    li.tableHeader().clickColumn("Price"); // descending: the 1200 zł drill first
    assertThat(li.valueAt(org.assertj.swing.data.TableCell.row(0).column(1)))
        .isEqualTo("Sort drill dear");
    li.selectRows(li.rowCount() - 1); // the selection is elsewhere; right-click the top row
    li.showPopupMenuAt(org.assertj.swing.data.TableCell.row(0).column(1))
        .menuItemWithPath("Edit…")
        .click();
    DialogFixture edit =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("Edit ");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    edit.textBox("name").requireText("Sort drill dear");
    edit.close();

    // FIXES B-04: + Add field… in Add Item, to the category and to this item only
    GuiActionRunner.execute(() -> mf.nav().go("location", shelf.id()));
    Thread.sleep(800);
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.newFull"));
    DialogFixture add =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("New item");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    pickCategory(add, "Tool");
    add.textBox("name").setText("GUI field drill");
    add.button("addField").click();
    DialogFixture fd = WindowFinder.findDialog("addFieldDialog").withTimeout(10_000).using(robot);
    fd.textBox("fieldLabel").setText("Torque");
    fd.comboBox("fieldType").selectItem("Whole number");
    fd.button("addFieldButton").click();
    org.assertj.swing.timing.Pause.pause(
        new org.assertj.swing.timing.Condition("category field in the form") {
          @Override
          public boolean test() {
            return !robot.finder().findAll(add.target(), byName("custom.torque")).isEmpty();
          }
        },
        10_000);
    add.textBox("custom.torque").setText("40");
    // the form rebuilds after a field is added; on slow runners the first click can land on the
    // old button, so wait for it to settle and click again until the dialog opens
    DialogFixture fd2 = null;
    for (int attempt = 0; attempt < 4 && fd2 == null; attempt++) {
      robot.waitForIdle();
      Thread.sleep(500);
      add.button("addField").click();
      try {
        fd2 = WindowFinder.findDialog("addFieldDialog").withTimeout(8_000).using(robot);
      } catch (org.assertj.swing.exception.WaitTimedOutError notYet) {
        // try again
      }
    }
    assertThat(fd2).as("Add field dialog opened").isNotNull();
    fd2.textBox("fieldLabel").setText("Bought from");
    fd2.radioButton("itemOnly").click();
    fd2.button("addFieldButton").click();
    Thread.sleep(500);
    add.textBox("name").requireText("GUI field drill"); // nothing typed was lost
    add.textBox("custom.torque").requireText("40");
    add.textBox("extra.Bought from").setText("flea market");
    add.button("saveButton").click();
    List<Item> withField =
        eventually(
            () ->
                search.page("\"GUI field drill\"", Sort.parse("name"), null, 10).rows().stream()
                    .map(r -> r.item())
                    .toList(),
            l -> !l.isEmpty());
    assertThat(withField).as(() -> "not saved: " + formReport(add.target())).isNotEmpty();
    Item fieldDrill = withField.get(0);
    assertThat(fieldDrill.custom()).containsEntry("torque", 40L);
    assertThat(dev.homelabinv.core.service.CustomFields.extraOf(fieldDrill.custom()))
        .singleElement()
        .satisfies(f -> assertThat(f).containsEntry("value", "flea market"));

    // FIXES B-03/F-09: the sidebar follows every kind of navigation
    dev.homelabinv.desktop.frame.SidebarNav side =
        GuiActionRunner.execute(() -> mf.sidebar().nav());
    java.util.function.Supplier<String> highlighted =
        () -> GuiActionRunner.execute(side::currentLabel);
    assertThat(GuiActionRunner.execute(side::labels))
        .startsWith("Dashboard", "Items", "Pending labels", "Locations")
        .containsSubsequence(
            "Locations",
            "Manage views…", // FILTERS.md 5.3: VIEWS (pinned views, then this) under INVENTORY
            "Maintenance",
            "Loans",
            "Stock",
            "Purchases",
            "Labels and Printing",
            "Activity",
            "Reports");
    GuiActionRunner.execute(() -> mf.actions().run("view.maintenance"));
    assertThat(highlighted.get()).isEqualTo("Maintenance");
    GuiActionRunner.execute(() -> mf.openItem(drill));
    assertThat(highlighted.get()).isEqualTo("Items");
    // F-09: the item's location is revealed in the tree, the nav stays on Items
    dev.homelabinv.desktop.frame.LocationTree locTree =
        GuiActionRunner.execute(() -> mf.sidebar().tree());
    java.util.UUID drillLoc = new ItemService(t.db).get(drill.id()).locationId();
    boolean revealedOk =
        eventually(
            () ->
                GuiActionRunner.execute(
                    () -> drillLoc.equals(locTree.revealed()) && locTree.isShown(drillLoc)),
            b -> b);
    assertThat(revealedOk).isTrue();
    assertThat(GuiActionRunner.execute(() -> locTree.getSelectionPath())).isNull();
    java.awt.Rectangle itemsRow = GuiActionRunner.execute(() -> side.bounds("Items"));
    robot.click(side, new java.awt.Point(itemsRow.x + 40, itemsRow.y + itemsRow.height / 2));
    org.assertj.swing.timing.Pause.pause(
        new org.assertj.swing.timing.Condition("back on the Items list") {
          @Override
          public boolean test() {
            return GuiActionRunner.execute(() -> "items".equals(mf.nav().current().screen()));
          }
        },
        5_000);
    GuiActionRunner.execute(() -> mf.nav().back());
    assertThat(highlighted.get()).isEqualTo("Items"); // the item screen
    GuiActionRunner.execute(() -> mf.nav().back());
    assertThat(highlighted.get()).isEqualTo("Maintenance");
    // F-09: the location filter narrows the tree; Mod+B gives the icon rail
    GuiActionRunner.execute(() -> locTree.setFilter("zzz-no-such-place"));
    assertThat(GuiActionRunner.execute(locTree::getRowCount)).isZero();
    GuiActionRunner.execute(() -> locTree.setFilter(""));
    assertThat(GuiActionRunner.execute(locTree::getRowCount)).isPositive();
    GuiActionRunner.execute(() -> mf.actions().run("view.sidebar"));
    assertThat(GuiActionRunner.execute(side::rail)).isTrue();
    assertThat(GuiActionRunner.execute(side::getWidth)).isLessThanOrEqualTo(60);
    GuiActionRunner.execute(() -> mf.actions().run("view.sidebar"));
    assertThat(GuiActionRunner.execute(side::rail)).isFalse();

    // FILTERS.md 5.3 / 2.5: a pinned view shows under VIEWS with its count; Alt+n (⌥⌘n) opens it
    dev.homelabinv.core.filter.ViewService viewSvc =
        new dev.homelabinv.core.filter.ViewService(t.db);
    dev.homelabinv.core.service.Actor me = mf.ctx().actor();
    dev.homelabinv.core.filter.ViewService.View smokeView =
        viewSvc.save(
            me,
            new dev.homelabinv.core.filter.ViewService.Input(
                null,
                0,
                "items",
                "Smoke drills",
                new SearchService(t.db).parse("\"" + drill.name() + "\""),
                null,
                null,
                null,
                false,
                false,
                false,
                null,
                false));
    viewSvc.pin(me, smokeView.id(), true);
    int key = viewSvc.nextFreeShortcut(me);
    viewSvc.shortcut(me, smokeView.id(), key);
    GuiActionRunner.execute(dev.homelabinv.desktop.views.ViewsUi::changed);
    java.util.List<String> withView =
        eventually(() -> GuiActionRunner.execute(side::labels), l -> l.contains("Smoke drills"));
    assertThat(withView).containsSubsequence("Locations", "Smoke drills", "Manage views…");
    String expectedCount = String.valueOf(new SearchService(t.db).count(viewSvc.spec(smokeView)));
    assertThat(
            eventually(
                () -> GuiActionRunner.execute(() -> side.viewBadge("Smoke drills")),
                expectedCount::equals))
        .isEqualTo(expectedCount);
    GuiActionRunner.execute(() -> mf.nav().go("dashboard", null));
    GuiActionRunner.execute(() -> mf.toFront());
    robot.pressKey(java.awt.event.KeyEvent.VK_ALT);
    robot.pressAndReleaseKey(java.awt.event.KeyEvent.VK_0 + key);
    robot.releaseKey(java.awt.event.KeyEvent.VK_ALT);
    Object openedView =
        eventually(
            () -> GuiActionRunner.execute(() -> mf.nav().current().arg()),
            a -> a instanceof dev.homelabinv.core.filter.ViewService.View);
    assertThat(openedView)
        .isInstanceOfSatisfying(
            dev.homelabinv.core.filter.ViewService.View.class,
            v -> assertThat(v.id()).isEqualTo(smokeView.id()));
    assertThat(GuiActionRunner.execute(() -> mf.nav().current().screen())).isEqualTo("items");
    assertThat(highlighted.get()).isEqualTo("Smoke drills");

    // FIXES F-10: Up goes from an item to its location (item highlighted), then further up
    GuiActionRunner.execute(() -> mf.openItem(drill));
    assertThat(eventually(() -> GuiActionRunner.execute(mf::canUp), b -> b)).isTrue();
    assertThat(GuiActionRunner.execute(() -> mf.upTarget().screen())).isEqualTo("location");
    assertThat(GuiActionRunner.execute(() -> mf.upTarget().highlight())).isEqualTo(drill.id());
    GuiActionRunner.execute(() -> mf.actions().run("view.up"));
    assertThat(GuiActionRunner.execute(() -> mf.nav().current().arg())).isEqualTo(drillLoc);
    assertThat(eventually(() -> GuiActionRunner.execute(mf::canUp), b -> b)).isTrue();
    GuiActionRunner.execute(() -> mf.actions().run("view.up"));
    assertThat(GuiActionRunner.execute(() -> mf.nav().current().screen()))
        .isIn("location", "locations");
    GuiActionRunner.execute(() -> mf.nav().back());
    GuiActionRunner.execute(() -> mf.nav().back());
    assertThat(GuiActionRunner.execute(() -> mf.nav().current().screen())).isEqualTo("item");

    // FIXES F-11: Help → Search Commands lists Item › Move… with its shortcut
    GuiActionRunner.execute(() -> mf.actions().run("help.search"));
    DialogFixture palette =
        WindowFinder.findDialog("commandPalette").withTimeout(5_000).using(robot);
    palette.textBox("paletteField").enterText("move");
    javax.swing.JList<?> pl = (javax.swing.JList<?>) palette.list("paletteList").target();
    java.util.List<String> paletteRows =
        GuiActionRunner.execute(
            () -> {
              java.util.List<String> out = new java.util.ArrayList<>();
              for (int k = 0; k < pl.getModel().getSize(); k++) {
                var cmd =
                    (dev.homelabinv.desktop.frame.CommandPalette.Command)
                        pl.getModel().getElementAt(k);
                out.add(cmd.where() + " › " + cmd.name() + (cmd.why() == null ? "" : " (off)"));
              }
              return out;
            });
    assertThat(paletteRows).anyMatch(x -> x.startsWith("Item › Move…") && !x.endsWith("(off)"));
    palette.textBox("paletteField").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ESCAPE);
    assertThat(eventually(() -> GuiActionRunner.execute(() -> pl.isShowing()), b -> !b)).isFalse();

    // File → New Location opens a form with its fields (it used to open empty)
    GuiActionRunner.execute(() -> mf.actions().run("file.newLocation"));
    DialogFixture loc =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && "New location".equals(d.getTitle());
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    loc.textBox("locName").requireVisible();
    assertThat(loc.target().getHeight()).isGreaterThan(150);
    loc.close();

    // FIXES F-05 checks
    // 1. In the Move dialog, typing "rack" lists the racks with their free U
    Item box =
        new ItemService(t.db)
            .create(
                t.editor,
                Map.of("name", "GUI box", "category", "Server", "location_id", shelf.id()),
                Map.of(),
                List.of());
    Item card =
        new ItemService(t.db)
            .create(
                t.editor,
                Map.of("name", "GUI card", "category", "HBA/RAID card", "location_id", shelf.id()),
                Map.of(),
                List.of());
    GuiActionRunner.execute(() -> mf.openItem(card));
    Thread.sleep(800);
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("item.move"));
    DialogFixture mv =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("Move");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    mv.textBox("moveToPick").focus();
    mv.textBox("moveToPick").selectAll();
    mv.textBox("moveToPick").enterText("rack");
    @SuppressWarnings("unchecked")
    dev.homelabinv.desktop.components.Picker<Location> moveTo =
        (dev.homelabinv.desktop.components.Picker<Location>) mv.panel("moveToPicker").target();
    List<String> lines =
        eventually(
            () ->
                GuiActionRunner.execute(
                    () -> moveTo.popupShowing() ? moveTo.shownLines() : List.<String>of()),
            l -> !l.isEmpty());
    assertThat(lines).anyMatch(l -> l.contains("Rack A") && l.contains("free U1–U42"));
    // Esc closes the list first, then the dialog
    mv.textBox("moveToPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ESCAPE);
    assertThat(GuiActionRunner.execute(moveTo::popupShowing)).isFalse();
    mv.requireVisible();
    mv.textBox("moveToPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ESCAPE);
    eventually(() -> mv.target().isVisible(), v -> !v);
    mv.requireNotVisible();

    // 2. A scanned (typed + Enter) tag picks the right item: put the card into the box
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("item.putInto"));
    DialogFixture put = WindowFinder.findDialog("putIntoDialog").withTimeout(15_000).using(robot);
    put.textBox("putIntoParentPick").setText(box.assetTag());
    put.textBox("putIntoParentPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    put.textBox("putIntoParentPick").requireText(box.assetTag() + "  GUI box");
    put.button("putIntoButton").click();
    Item inBox =
        eventually(() -> new ItemService(t.db).get(card.id()), i -> box.id().equals(i.parentId()));
    assertThat(inBox.parentId()).isEqualTo(box.id());

    // 3. The parent picker never offers the item itself or its children
    GuiActionRunner.execute(() -> mf.openItem(new ItemService(t.db).get(box.id())));
    Thread.sleep(800);
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("item.putInto"));
    DialogFixture put2 = WindowFinder.findDialog("putIntoDialog").withTimeout(15_000).using(robot);
    for (Item refused : List.of(box, card)) {
      put2.textBox("putIntoParentPick").setText(refused.assetTag());
      put2.textBox("putIntoParentPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
      put2.label("putIntoParentError")
          .requireText(java.util.regex.Pattern.compile(".*can't be picked here.*"));
    }
    put2.textBox("putIntoParentPick").setText("GUI");
    @SuppressWarnings("unchecked")
    dev.homelabinv.desktop.components.Picker<Item> par =
        (dev.homelabinv.desktop.components.Picker<Item>) put2.panel("putIntoParentPicker").target();
    List<String> offered =
        eventually(
            () ->
                GuiActionRunner.execute(
                    () -> par.popupShowing() ? par.shownLines() : List.<String>of()),
            l -> !l.isEmpty());
    assertThat(offered).noneMatch(l -> l.contains("GUI box") || l.contains("GUI card"));
    put2.close();

    // 4. Rack → Place item here: an item picker of unracked items that fit, not a typed tag
    dev.homelabinv.desktop.AppContext appCtx = GuiActionRunner.execute(mf::ctx);
    javax.swing.SwingUtilities.invokeLater(
        () ->
            dev.homelabinv.desktop.dialogs.PlaceItemDialog.open(
                mf, appCtx, rackA, 10, dev.homelabinv.core.domain.RackFace.FRONT, () -> {}));
    DialogFixture place = WindowFinder.findDialog("placeItem").withTimeout(15_000).using(robot);
    assertThat(place.target().getTitle()).isEqualTo("Place at U10, front");
    place.textBox("placeItemPick").setText(box.assetTag());
    place.textBox("placeItemPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    Item racked = eventually(() -> new ItemService(t.db).get(box.id()), i -> i.racked());
    assertThat(racked.locationId()).isEqualTo(rackA.id());
    assertThat(racked.rackUStart()).isEqualTo(10);
    // now it is racked, so it is refused the next time
    javax.swing.SwingUtilities.invokeLater(
        () ->
            dev.homelabinv.desktop.dialogs.PlaceItemDialog.open(
                mf, appCtx, rackA, 30, dev.homelabinv.core.domain.RackFace.FRONT, () -> {}));
    DialogFixture place2 = WindowFinder.findDialog("placeItem").withTimeout(15_000).using(robot);
    place2.textBox("placeItemPick").setText(box.assetTag());
    place2.textBox("placeItemPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    place2
        .label("placeItemError")
        .requireText(java.util.regex.Pattern.compile(".*already racked.*"));
    place2.close();

    // 5. Filter chips (FILTERS 2.1, 2.4): the Location quick chip picks a location (F-05 picker)
    // and adds a "Location: CODE (+ inside)" chip; its ✕ removes it
    GuiActionRunner.execute(() -> mf.nav().go("items", null));
    GuiActionRunner.execute(() -> mf.itemsScreen().filterBar().clearAll());
    waitForName("quick:location");
    frame.button("quick:location").click();
    DialogFixture fl = WindowFinder.findDialog("conditionDialog").withTimeout(10_000).using(robot);
    fl.textBox("condValuePick").setText("SH2");
    fl.textBox("condValuePick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    eventually(
        () -> GuiActionRunner.execute(() -> fl.button("applyFilter").target().isEnabled()), b -> b);
    fl.button("applyFilter").click();
    String chip =
        eventually(
            () ->
                GuiActionRunner.execute(
                    () -> String.join("|", mf.itemsScreen().filterBar().chipLabels())),
            l -> l.contains(shelf.code()));
    assertThat(chip).contains("Location: " + shelf.code() + " (+ inside)");
    frame.button("chipRemove:location").click();
    assertThat(
            eventually(
                () -> GuiActionRunner.execute(() -> mf.itemsScreen().filterBar().spec().isEmpty()),
                b -> b))
        .isTrue();

    // 6. The scan bar suggests items while typing; picking one opens it (View mode)
    frame.textBox("scanField").focus();
    frame.textBox("scanField").enterText("GUI bo");
    @SuppressWarnings("unchecked")
    dev.homelabinv.desktop.components.Picker<?> scanPick =
        (dev.homelabinv.desktop.components.Picker<?>) frame.panel("scanPicker").target();
    List<String> scanLines =
        eventually(
            () ->
                GuiActionRunner.execute(
                    () -> scanPick.popupShowing() ? scanPick.shownLines() : List.<String>of()),
            l -> !l.isEmpty());
    int boxRow = -1;
    for (int k = 0; k < scanLines.size(); k++) {
      if (scanLines.get(k).contains("GUI box")) {
        boxRow = k;
        break;
      }
    }
    assertThat(boxRow).as("GUI box among %s", scanLines).isGreaterThanOrEqualTo(0);
    // free-text mode: ↓ chooses a suggestion (Enter alone would send the typed text)
    for (int k = 0; k <= boxRow; k++) {
      frame.textBox("scanField").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_DOWN);
    }
    frame.textBox("scanField").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    assertThat(
            eventually(
                () ->
                    GuiActionRunner.execute(
                        () ->
                            mf.itemScreen().item() != null
                                && mf.itemScreen().item().id().equals(box.id())),
                v -> v))
        .isTrue();

    // FIXES F-01: the category decides the form. Network cable: no serial or hostname, its own
    // fields with Cat6 prefilled; switching to Server and back restores what was typed
    dev.homelabinv.core.service.CategoryService catSvc =
        new dev.homelabinv.core.service.CategoryService(t.db);
    dev.homelabinv.core.domain.Category cable =
        catSvc.update(
            t.admin,
            catSvc
                .byName("Network cable")
                .withBuiltinFields(Map.of("serial_number", "hidden", "hostname", "hidden")));
    for (dev.homelabinv.core.domain.CustomFieldDef d : catSvc.form(cable.id()).fields()) {
      if (d.key().equals("type")) {
        catSvc.updateField(
            t.admin,
            new dev.homelabinv.core.domain.CustomFieldDef(
                d.id(),
                d.categoryId(),
                d.key(),
                d.label(),
                d.type(),
                d.unit(),
                d.options(),
                d.required(),
                d.showOnLabel(),
                d.showInList(),
                d.sortOrder(),
                d.version(),
                "Cat6",
                null,
                null,
                true));
      }
    }
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.newFull"));
    DialogFixture nf =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("New item");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    java.awt.Component serialField = nf.textBox("serial").target();
    pickCategory(nf, "Network cable");
    assertThat(eventually(serialField::isShowing, v -> !v)).isFalse();
    assertThat(nf.comboBox("custom.type").selectedItem()).isEqualTo("Cat6");
    nf.textBox("custom.color").setText("blue");
    pickCategory(nf, "Server");
    assertThat(eventually(serialField::isShowing, v -> v)).isTrue();
    pickCategory(nf, "Network cable");
    assertThat(eventually(() -> nf.textBox("custom.color").text(), "blue"::equals))
        .isEqualTo("blue");
    GuiActionRunner.execute(() -> nf.target().dispose());

    // FIXES F-02: a category with types shows Type; picking Label shows its own field
    dev.homelabinv.core.domain.Category prn =
        catSvc.create(
            t.admin,
            new dev.homelabinv.core.domain.Category(
                null,
                "GUI printer",
                null,
                null,
                null,
                null,
                false,
                false,
                null,
                null,
                0,
                Map.of(),
                false,
                false));
    dev.homelabinv.core.domain.CategoryType labelType = catSvc.addType(t.admin, prn.id(), "Label");
    catSvc.addType(t.admin, prn.id(), "Laser");
    catSvc.addField(
        t.admin,
        new dev.homelabinv.core.domain.CustomFieldDef(
            null,
            prn.id(),
            "tape_width",
            "Tape width",
            dev.homelabinv.core.domain.FieldType.TEXT,
            "mm",
            List.of(),
            false,
            false,
            false,
            10,
            0,
            null,
            null,
            null,
            true,
            labelType.id()));
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.newFull"));
    DialogFixture pf =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("New item");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    java.awt.Component typeRow = robot.finder().findByName(pf.target(), "typeHolder", false);
    pickCategory(pf, "Tool");
    assertThat(eventually(typeRow::isShowing, v -> !v)).isFalse();
    pickCategory(pf, "GUI printer");
    assertThat(eventually(typeRow::isShowing, v -> v)).isTrue();
    assertThat(robot.finder().findAll(pf.target(), byName("custom.tape_width"))).isEmpty();
    pf.comboBox("typeCombo").selectItem("Label");
    assertThat(
            eventually(
                () -> robot.finder().findAll(pf.target(), byName("custom.tape_width")).size(),
                n -> n == 1))
        .isEqualTo(1);
    GuiActionRunner.execute(() -> pf.target().dispose());

    // FIXES F-03: a new condition appears in Add Item
    new dev.homelabinv.core.service.ConditionService(t.db)
        .create(t.editor, "Refurbished", "#16a34a", false, false);
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.newFull"));
    DialogFixture cf =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("New item");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    javax.swing.JComboBox<?> condCombo =
        (javax.swing.JComboBox<?>) cf.comboBox("condition").target();
    List<String> condCodes =
        GuiActionRunner.execute(
            () -> {
              List<String> out = new java.util.ArrayList<>();
              for (int k = 0; k < condCombo.getItemCount(); k++) {
                out.add(String.valueOf(condCombo.getItemAt(k)));
              }
              return out;
            });
    assertThat(condCodes).contains("good", "refurbished");
    assertThat(
            dev.homelabinv.core.i18n.Labels.of(
                new dev.homelabinv.core.domain.Condition("refurbished")))
        .isEqualTo("Refurbished");
    GuiActionRunner.execute(() -> cf.target().dispose());

    // FIXES F-06: in Add Item, "Create location "Shelf 3"…" under Rack A fills the field
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.newFull"));
    DialogFixture lf =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("New item");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    lf.textBox("locationPick").focus();
    lf.textBox("locationPick").enterText("Shelf 3");
    @SuppressWarnings("unchecked")
    dev.homelabinv.desktop.components.Picker<Location> locPick =
        (dev.homelabinv.desktop.components.Picker<Location>) lf.panel("locationPicker").target();
    List<String> locLines =
        eventually(
            () ->
                GuiActionRunner.execute(
                    () -> locPick.popupShowing() ? locPick.shownLines() : List.<String>of()),
            l -> l.stream().anyMatch(x -> x.startsWith("Create location")));
    assertThat(locLines).contains("Create location \"Shelf 3\"…", "+ New location…");
    javax.swing.SwingUtilities.invokeLater(() -> locPick.runCreate("Shelf 3"));
    DialogFixture nl =
        WindowFinder.findDialog("newLocationDialog").withTimeout(10_000).using(robot);
    nl.textBox("locName").requireText("Shelf 3");
    nl.textBox("parentLocationPick").setText(rackA.code());
    nl.textBox("parentLocationPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    assertThat(
            GuiActionRunner.execute(() -> String.valueOf(nl.comboBox().target().getSelectedItem())))
        .isEqualTo("container");
    nl.button(byText("Save")).click();
    String picked =
        eventually(
            () ->
                GuiActionRunner.execute(
                    () -> locPick.value() == null ? "" : locPick.value().code()),
            v -> !v.isEmpty());
    assertThat(picked).startsWith(rackA.code()).endsWith("SHLF03");
    GuiActionRunner.execute(() -> lf.target().dispose());

    // FIXES F-08: three item windows at once, filled in any order, saved separately
    for (int k = 0; k < 3; k++) {
      javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.newFull"));
      int want = k + 1;
      eventually(() -> openForms().size(), n -> n >= want);
    }
    List<javax.swing.JDialog> forms = openForms();
    assertThat(forms).hasSize(3);
    assertThat(forms).allMatch(d -> !d.isModal());
    String[] names = {"Win C", "Win A", "Win B"};
    for (int k = 2; k >= 0; k--) {
      DialogFixture w = new DialogFixture(robot, forms.get(k));
      w.moveToFront();
      robot.click(w.textBox("categoryPick").target()); // activates that window
      robot.waitForIdle();
      w.textBox("categoryPick").setText("Tool");
      w.textBox("categoryPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
      w.textBox("name").setText(names[k]);
      w.textBox("locationPick").setText(shelf.code());
      w.textBox("locationPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    }
    for (int k = 0; k < 3; k++) {
      DialogFixture w = new DialogFixture(robot, forms.get(k));
      w.moveToFront();
      robot.waitForIdle();
      w.button("saveButton").click();
    }
    SearchService ss = new SearchService(t.db);
    for (String n : names) {
      assertThat(
              eventually(
                  () -> ss.page("\"" + n + "\"", Sort.parse("name"), null, 5).rows().size(),
                  c -> c == 1))
          .as(n)
          .isEqualTo(1);
    }
    assertThat(eventually(() -> openForms().size(), c -> c == 0)).isZero();

    // Save & Duplicate 4 times: 5 disks with the same model and different serials
    assertThat(eventually(() -> openForms().size(), c -> c == 0)).isZero();
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.newFull"));
    eventually(() -> openForms().size(), n -> n == 1);
    DialogFixture dup = new DialogFixture(robot, openForms().get(0));
    pickCategory(dup, "Tool");
    dup.textBox("name").setText("Dup disk");
    dup.textBox("model").setText("WD80EFZZ");
    dup.textBox("locationPick").setText(shelf.code());
    dup.textBox("locationPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    for (int k = 1; k <= 5; k++) {
      dup.textBox("serial").setText("DUPSN" + k);
      dup.button(k < 5 ? "saveDuplicateButton" : "saveButton").click();
      int want = k;
      eventually(
          () -> ss.page("\"Dup disk\"", Sort.parse("name"), null, 10).rows().size(),
          c -> c == want);
      if (k < 5) { // the duplicate form clears the serial once the save is back on the EDT
        eventually(
            () -> GuiActionRunner.execute(() -> dup.textBox("serial").text()), String::isEmpty);
      }
    }
    List<Item> dups =
        ss.page("\"Dup disk\"", Sort.parse("name"), null, 10).rows().stream()
            .map(r -> r.item())
            .toList();
    assertThat(dups).hasSize(5);
    assertThat(dups).allMatch(i -> "WD80EFZZ".equals(i.model()));
    assertThat(dups.stream().map(Item::serialNumber).distinct()).hasSize(5);

    // Save & Print: the item is saved, the form closes and the print window opens for it
    // (the last duplicate form closes once its save is back: don't take it for the new one)
    assertThat(eventually(() -> openForms().size(), c -> c == 0)).isZero();
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.newFull"));
    eventually(() -> openForms().size(), n -> n == 1);
    DialogFixture sp = new DialogFixture(robot, openForms().get(0));
    // a new item starts in the category field (Ctrl+Shift+N)
    assertThat(
            eventually(
                () ->
                    GuiActionRunner.execute(
                        () -> sp.textBox("categoryPick").target().isFocusOwner()),
                Boolean::booleanValue))
        .isTrue();
    sp.textBox("categoryPick").setText("Tool");
    sp.textBox("categoryPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    sp.textBox("name").setText("Printed drill");
    sp.textBox("locationPick").setText(shelf.code());
    sp.textBox("locationPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    sp.button("savePrintButton").click();
    Item printed =
        eventually(
            () ->
                ss.page("\"Printed drill\"", Sort.parse("name"), null, 5).rows().stream()
                    .map(r -> r.item())
                    .findFirst()
                    .orElse(null),
            java.util.Objects::nonNull);
    assertThat(printed).isNotNull();
    DialogFixture pd =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("Print labels");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    assertThat(pd.target().getTitle()).contains(printed.assetTag());
    assertThat(openForms()).isEmpty();
    GuiActionRunner.execute(() -> pd.target().dispose());

    // default location: "Make default" in one form, the next new item starts there
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.newFull"));
    eventually(() -> openForms().size(), n -> n == 1);
    DialogFixture d1 = new DialogFixture(robot, openForms().get(0));
    d1.textBox("locationPick").setText(shelf.code());
    d1.textBox("locationPick").pressAndReleaseKeys(java.awt.event.KeyEvent.VK_ENTER);
    eventually(
        () -> GuiActionRunner.execute(() -> d1.label("defaultLocationLink").target().isShowing()),
        Boolean::booleanValue);
    d1.label("defaultLocationLink").click();
    assertThat(
            eventually(
                () ->
                    dev.homelabinv.desktop.ui.DefaultLocation.id(mf.ctx().cfg()) != null
                        && dev.homelabinv.desktop.ui.DefaultLocation.id(mf.ctx().cfg())
                            .equals(shelf.id()),
                Boolean::booleanValue))
        .isTrue();
    GuiActionRunner.execute(() -> d1.target().dispose());
    eventually(() -> openForms().size(), n -> n == 0);
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("file.newFull"));
    eventually(() -> openForms().size(), n -> n == 1);
    DialogFixture d2 = new DialogFixture(robot, openForms().get(0));
    assertThat(
            eventually(
                () -> GuiActionRunner.execute(() -> d2.textBox("locationPick").text()),
                t -> t.contains(shelf.code())))
        .contains(shelf.code());
    d2.label("defaultLocationLink").click(); // clear it again
    assertThat(
            eventually(
                () -> dev.homelabinv.desktop.ui.DefaultLocation.id(mf.ctx().cfg()),
                java.util.Objects::isNull))
        .isNull();
    GuiActionRunner.execute(() -> d2.target().dispose());
    eventually(() -> openForms().size(), n -> n == 0);

    // FIXES F-13: right-click a row → Copy Special ▸ one field; several rows → one per line
    GuiActionRunner.execute(() -> mf.nav().go("items", "\"Dup disk\""));
    org.assertj.swing.fixture.JTableFixture it = frame.table("itemsTable");
    eventually(() -> GuiActionRunner.execute(() -> it.target().getRowCount()), n -> n == 5);
    GuiActionRunner.execute(
        () -> {
          mf.toFront();
          mf.requestFocus();
        });
    java.awt.Rectangle r0 = GuiActionRunner.execute(() -> it.target().getCellRect(0, 1, true));
    robot.click(it.target(), new java.awt.Point(r0.x + 5, r0.y + r0.height / 2));
    robot.waitForIdle();
    org.assertj.swing.fixture.JPopupMenuFixture pop =
        it.showPopupMenuAt(org.assertj.swing.data.TableCell.row(0).column(1));
    assertThat(pop.menuItem("copyMenu").target().getText()).isEqualTo("Copy Special");
    pop.target().setVisible(false);
    java.util.List<Item> firstRow = GuiActionRunner.execute(() -> mf.itemsScreen().selectedItems());
    assertThat(firstRow).hasSize(1);
    javax.swing.JMenu cm =
        GuiActionRunner.execute(
            () -> dev.homelabinv.desktop.frame.ItemMenus.copyMenu(it.target(), firstRow, null));
    java.util.function.Function<String, javax.swing.JMenuItem> entry =
        n ->
            GuiActionRunner.execute(
                () -> {
                  for (java.awt.Component c : cm.getMenuComponents()) {
                    if (n.equals(c.getName())) {
                      return (javax.swing.JMenuItem) c;
                    }
                  }
                  return null;
                });
    assertThat(eventually(() -> entry.apply("copy.serial_number"), x -> x != null)).isNotNull();
    GuiActionRunner.execute(() -> entry.apply("copy.serial_number").doClick());
    assertThat(clipboard()).isEqualTo(firstRow.get(0).serialNumber());
    GuiActionRunner.execute(() -> entry.apply("copyAllText").doClick());
    assertThat(clipboard()).contains("Serial number: " + firstRow.get(0).serialNumber());
    GuiActionRunner.execute(() -> it.target().selectAll());
    java.util.List<Item> five = GuiActionRunner.execute(() -> mf.itemsScreen().selectedItems());
    javax.swing.JMenu cm5 =
        GuiActionRunner.execute(
            () -> dev.homelabinv.desktop.frame.ItemMenus.copyMenu(it.target(), five, null));
    javax.swing.JMenuItem tags5 =
        eventually(
            () ->
                GuiActionRunner.execute(
                    () -> {
                      for (java.awt.Component c : cm5.getMenuComponents()) {
                        if ("copy.asset_tag".equals(c.getName())) {
                          return (javax.swing.JMenuItem) c;
                        }
                      }
                      return null;
                    }),
            x -> x != null);
    GuiActionRunner.execute(() -> tags5.doClick());
    assertThat(clipboard().lines()).hasSize(5);

    // SPEC-MENUS 6.3/6.4: Cut a row, paste on a location in the tree moves it; Undo moves it back
    robot.click(it.target(), new java.awt.Point(r0.x + 5, r0.y + r0.height / 2));
    robot.waitForIdle();
    Item cutOne = GuiActionRunner.execute(() -> mf.itemsScreen().selectedItems().get(0));
    GuiActionRunner.execute(() -> mf.actions().run("edit.cut"));
    assertThat(
            eventually(
                () -> GuiActionRunner.execute(dev.homelabinv.desktop.transfer.ItemClipboard::cut),
                b -> b))
        .isTrue();
    dev.homelabinv.desktop.frame.LocationTree lt =
        GuiActionRunner.execute(() -> mf.sidebar().tree());
    GuiActionRunner.execute(() -> lt.select(bin.id()));
    java.awt.Rectangle binRow =
        GuiActionRunner.execute(() -> lt.getPathBounds(lt.getSelectionPath()));
    robot.pressMouse(
        lt,
        new java.awt.Point(binRow.x + 10, binRow.y + binRow.height / 2),
        org.assertj.swing.core.MouseButton.LEFT_BUTTON);
    robot.releaseMouse(org.assertj.swing.core.MouseButton.LEFT_BUTTON);
    robot.waitForIdle();
    GuiActionRunner.execute(() -> lt.select(bin.id()));
    robot.focusAndWaitForFocusGain(lt);
    GuiActionRunner.execute(() -> mf.actions().run("edit.paste"));
    assertThat(
            eventually(() -> new ItemService(t.db).get(cutOne.id()).locationId(), bin.id()::equals))
        .isEqualTo(bin.id());
    assertThat(
            eventually(
                () -> GuiActionRunner.execute(dev.homelabinv.desktop.transfer.ItemClipboard::cut),
                b -> !b))
        .isFalse();
    GuiActionRunner.execute(() -> mf.actions().refreshNow());
    assertThat(GuiActionRunner.execute(() -> mf.actions().get("edit.undo").getValue("Name")))
        .isEqualTo("Undo Move");
    GuiActionRunner.execute(() -> mf.actions().run("edit.undo"));
    assertThat(
            eventually(
                () -> new ItemService(t.db).get(cutOne.id()).locationId(), shelf.id()::equals))
        .isEqualTo(shelf.id());

    // FIXES F-14: click an empty U → placing panel; double-click a card places it at that U
    GuiActionRunner.execute(() -> mf.openLocation(rackA));
    waitForName("rackPanel");
    Thread.sleep(1500); // the location screen may rebuild once more after its first load
    robot.waitForIdle();
    dev.homelabinv.desktop.components.RackPanel rack =
        (dev.homelabinv.desktop.components.RackPanel)
            eventually(
                () -> {
                  try {
                    return robot.finder().find(mf, byName("rackPanel"));
                  } catch (org.assertj.swing.exception.ComponentLookupException e) {
                    return null;
                  }
                },
                c -> c != null);
    java.awt.Point u20 =
        GuiActionRunner.execute(() -> rack.pointOf(20, dev.homelabinv.core.domain.RackFace.FRONT));
    assertThat(GuiActionRunner.execute(rack::isShowing)).isTrue();
    GuiActionRunner.execute(
        () -> rack.scrollRectToVisible(new java.awt.Rectangle(u20.x, u20.y - 20, 10, 40)));
    robot.waitForIdle();
    robot.click(rack, u20);
    org.assertj.swing.fixture.JLabelFixture placingTitle = frame.label("placingTitle");
    placingTitle.requireText("Place at U20, front");
    org.assertj.swing.fixture.JListFixture cards = frame.list("placingList");
    eventually(
        () -> GuiActionRunner.execute(() -> cards.target().getModel().getSize()), n -> n > 0);
    Item firstCard =
        GuiActionRunner.execute(() -> (Item) cards.target().getModel().getElementAt(0));
    // wait for this placement itself (the card's item may already sit in a rack elsewhere); the
    // list may still be rebuilding when the first double-click lands, so try up to three times
    java.util.function.Predicate<Item> placedHere =
        i ->
            i.racked()
                && rackA.id().equals(i.locationId())
                && Integer.valueOf(20).equals(i.rackUStart());
    Item placed = null;
    for (int attempt = 0; attempt < 3; attempt++) {
      cards.item(0).doubleClick();
      long until = System.currentTimeMillis() + 6000;
      placed = new ItemService(t.db).get(firstCard.id());
      while (!placedHere.test(placed) && System.currentTimeMillis() < until) {
        Thread.sleep(200);
        placed = new ItemService(t.db).get(firstCard.id());
      }
      if (placedHere.test(placed)) {
        break;
      }
    }
    assertThat(placed.locationId()).isEqualTo(rackA.id());
    assertThat(placed.rackUStart()).isEqualTo(20);
    frame.button("placingDone").click();

    // FIXES F-04: Item → Link to… links two items; the link is visible from both sides
    java.util.Map<String, Object> pairF = new java.util.HashMap<>();
    pairF.put("name", "GUI link partner");
    pairF.put("category_id", cutOne.categoryId());
    pairF.put("location_id", shelf.id());
    Item partner = new ItemService(t.db).create(t.editor, pairF, java.util.Map.of(), List.of());
    javax.swing.SwingUtilities.invokeLater(
        () -> dev.homelabinv.desktop.dialogs.LinkDialog.open(mf, mf.ctx(), cutOne, () -> {}));
    DialogFixture ld = WindowFinder.findDialog("linkDialog").withTimeout(10_000).using(robot);
    ld.textBox("linkOtherPick").enterText(partner.assetTag());
    @SuppressWarnings("unchecked")
    dev.homelabinv.desktop.components.Picker<Item> otherPick =
        (dev.homelabinv.desktop.components.Picker<Item>) ld.panel("linkOtherPicker").target();
    eventually(
        () ->
            GuiActionRunner.execute(
                () -> otherPick.popupShowing() ? otherPick.shownLines() : List.<String>of()),
        l -> l.stream().anyMatch(x -> x.contains(partner.assetTag())));
    GuiActionRunner.execute(() -> otherPick.setValue(partner));
    ld.button("linkOk").click();
    assertThat(eventually(() -> GuiActionRunner.execute(() -> ld.target().isShowing()), v -> !v))
        .as(() -> "link error: " + GuiActionRunner.execute(() -> ld.label("linkError").text()))
        .isFalse();
    var linkSvc = new dev.homelabinv.core.service.LinkService(t.db);
    assertThat(eventually(() -> linkSvc.links(partner.id()), l -> !l.isEmpty()))
        .extracting(v -> v.other().id())
        .contains(cutOne.id());

    linkedItemChecks(mf);

    // SPEC-MENUS 9.1: File → New Category… creates a category editors can use right away
    javax.swing.SwingUtilities.invokeLater(
        () -> dev.homelabinv.desktop.dialogs.NewCategoryDialog.open(mf, mf.ctx(), made -> {}));
    DialogFixture nc =
        WindowFinder.findDialog("newCategoryDialog").withTimeout(10_000).using(robot);
    nc.textBox("newCategoryName").enterText("GUI Gadgets");
    nc.button("newCategorySave").click();
    assertThat(
            eventually(
                () ->
                    new dev.homelabinv.core.service.CategoryService(t.db)
                        .list().stream().anyMatch(c -> c.name().equals("GUI Gadgets")),
                b -> b))
        .isTrue();

    // FIXES F-17: Settings has pages and a search across them; editors see shared pages read-only
    javax.swing.SwingUtilities.invokeLater(() -> mf.actions().run("admin.settings"));
    DialogFixture settingsWin =
        WindowFinder.findDialog("settingsWindow").withTimeout(10_000).using(robot);
    eventually(
        () -> GuiActionRunner.execute(() -> settingsWin.list("settingsPages").contents().length),
        n -> n >= 13);
    settingsWin.textBox("settingsSearch").enterText("retention");
    String[] hits =
        eventually(
            () -> GuiActionRunner.execute(() -> settingsWin.list("settingsPages").contents()),
            h -> h.length >= 2);
    assertThat(String.join("|", hits)).contains("Trash retention", "Print job retention");
    settingsWin.button("settingsSave").requireDisabled();
    assertThat(
            GuiActionRunner.execute(
                () ->
                    settingsWin
                        .robot()
                        .finder()
                        .findByName(
                            settingsWin.target(),
                            "spin.trash.retention_days",
                            javax.swing.JSpinner.class,
                            false)
                        .isEnabled()))
        .isFalse();
    settingsWin
        .button(
            new GenericTypeMatcher<javax.swing.JButton>(javax.swing.JButton.class) {
              @Override
              protected boolean isMatching(javax.swing.JButton b) {
                return "Close".equals(b.getText()) && b.isShowing();
              }
            })
        .click();

    // no dialog opened during this run has a plain text field for a tag, code or location
    assertThat(dialogsChecked).isNotEmpty();
    assertThat(plainRefFields).isEmpty();

    // Help → Keyboard Shortcuts lists the shortcut table
    GuiActionRunner.execute(() -> mf.actions().run("help.shortcuts"));
    DialogFixture keys =
        WindowFinder.findDialog("shortcutsWindow").withTimeout(10_000).using(robot);
    assertThat(keys.table("shortcutsTable").rowCount()).isGreaterThan(30);
    keys.textBox("shortcutsFilter").setText("Move");
    assertThat(keys.table("shortcutsTable").rowCount()).isGreaterThanOrEqualTo(1);
    keys.close();

    // SPEC-MENUS 9.1 (#2): create a category from the CSV mapping and from Claim Tag
    javax.swing.SwingUtilities.invokeLater(
        () ->
            dev.homelabinv.desktop.dialogs.CsvImportDialog.openWith(
                mf,
                mf.ctx(),
                "name,category,location_code\nUPS 1,Csv Mini UPS,"
                    + shelf.code()
                    + "\nNAS 1,server,"
                    + shelf.code()
                    + "\n"));
    DialogFixture csvDlg =
        WindowFinder.findDialog("csvImportDialog").withTimeout(10_000).using(robot);
    // only the unknown value gets a row ("server" matches Server)
    csvDlg.panel("csvCat0Picker").requireVisible();
    assertThat(
            GuiActionRunner.execute(
                () -> csvDlg.robot().finder().findAll(byName("csvCat1Picker")).isEmpty()))
        .isTrue();
    @SuppressWarnings("unchecked")
    dev.homelabinv.desktop.components.Picker<dev.homelabinv.core.domain.Category> csvPick =
        (dev.homelabinv.desktop.components.Picker<dev.homelabinv.core.domain.Category>)
            csvDlg.panel("csvCat0Picker").target();
    csvDlg.textBox("csvCat0Pick").focus();
    csvDlg.textBox("csvCat0Pick").enterText("Csv Mini");
    List<String> csvLines =
        eventually(
            () ->
                GuiActionRunner.execute(
                    () -> csvPick.popupShowing() ? csvPick.shownLines() : List.<String>of()),
            l -> l.stream().anyMatch(x -> x.startsWith("Create category")));
    assertThat(csvLines).contains("Create category \"Csv Mini\"…", "+ New category…");
    GuiActionRunner.execute(() -> csvPick.field().setText(""));
    robot.waitForIdle();
    // the rows may be rebuilt as the field clears: click the button that is there now, from the
    // EDT (later: it opens a modal dialog, which would block a synchronous call)
    javax.swing.SwingUtilities.invokeLater(
        () ->
            csvDlg
                .robot()
                .finder()
                .find(
                    csvDlg.target(),
                    org.assertj.swing.core.matcher.JButtonMatcher.withName("csvCat0Create")
                        .andShowing())
                .doClick());
    DialogFixture ncCsv =
        WindowFinder.findDialog("newCategoryDialog").withTimeout(10_000).using(robot);
    ncCsv.textBox("newCategoryName").requireText("Csv Mini UPS");
    ncCsv.button("newCategorySave").click();
    assertThat(
            eventually(
                () ->
                    GuiActionRunner.execute(
                        () -> csvPick.value() == null ? "" : csvPick.value().name()),
                v -> !v.isEmpty()))
        .isEqualTo("Csv Mini UPS");
    GuiActionRunner.execute(() -> csvDlg.target().dispose());

    javax.swing.SwingUtilities.invokeLater(
        () ->
            dev.homelabinv.desktop.dialogs.ClaimDialog.open(
                mf, mf.ctx(), "HL-990001", null, item -> {}));
    DialogFixture claim =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().equals("Claim tag HL-990001");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    @SuppressWarnings("unchecked")
    dev.homelabinv.desktop.components.Picker<dev.homelabinv.core.domain.Category> claimPick =
        (dev.homelabinv.desktop.components.Picker<dev.homelabinv.core.domain.Category>)
            claim.panel("claimCategoryPicker").target();
    claim.textBox("claimCategoryPick").focus();
    claim.textBox("claimCategoryPick").enterText("Claim Widget");
    List<String> claimLines =
        eventually(
            () ->
                GuiActionRunner.execute(
                    () -> claimPick.popupShowing() ? claimPick.shownLines() : List.<String>of()),
            l -> l.stream().anyMatch(x -> x.startsWith("Create category")));
    assertThat(claimLines).contains("Create category \"Claim Widget\"…", "+ New category…");
    javax.swing.SwingUtilities.invokeLater(() -> claimPick.runCreate("Claim Widget"));
    DialogFixture ncClaim =
        WindowFinder.findDialog("newCategoryDialog").withTimeout(10_000).using(robot);
    ncClaim.textBox("newCategoryName").requireText("Claim Widget");
    ncClaim.button("newCategorySave").click();
    assertThat(
            eventually(
                () ->
                    GuiActionRunner.execute(
                        () -> claimPick.value() == null ? "" : claimPick.value().name()),
                v -> !v.isEmpty()))
        .isEqualTo("Claim Widget");
    GuiActionRunner.execute(() -> claim.target().dispose());
  }

  /**
   * FIXES 4.7 (issue #4): the F-04 checks that live in dialogs. Create linked item… logs the dongle
   * at the mouse's place and pairs them; the Move dialog offers the dongle ticked and unticking it
   * leaves a separated pair; the status dialog offers an accessory when lending and again when
   * returning.
   */
  static void linkedItemChecks(MainFrame mf) throws Exception {
    ItemService itemSvc = new ItemService(t.db);
    var linkSvc = new dev.homelabinv.core.service.LinkService(t.db);
    Item mouse =
        itemSvc.create(
            t.editor,
            Map.of("name", "GUI pair mouse", "category", "Tool", "location_id", shelf.id()),
            Map.of(),
            List.of());

    // Create linked item…: both exist, both say "Paired with", history on both shows the link
    javax.swing.SwingUtilities.invokeLater(
        () -> dev.homelabinv.desktop.dialogs.LinkDialog.open(mf, mf.ctx(), mouse, () -> {}));
    DialogFixture cl = WindowFinder.findDialog("linkDialog").withTimeout(10_000).using(robot);
    cl.button("linkCreate").click();
    DialogFixture df =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("New item");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    pickCategory(df, "Tool");
    df.textBox("name").setText("GUI pair dongle");
    df.button("saveButton").click();
    var fromMouse = eventually(() -> linkSvc.links(mouse.id()), l -> !l.isEmpty());
    assertThat(fromMouse).hasSize(1);
    Item dongle = fromMouse.get(0).other();
    assertThat(dongle.name()).isEqualTo("GUI pair dongle");
    assertThat(dongle.locationId()).isEqualTo(shelf.id()); // the location is copied
    assertThat(fromMouse.get(0).label()).isEqualTo("Paired with");
    assertThat(linkSvc.links(dongle.id()))
        .singleElement()
        .satisfies(
            v -> {
              assertThat(v.label()).isEqualTo("Paired with");
              assertThat(v.other().id()).isEqualTo(mouse.id());
              assertThat(v.separated()).isFalse();
            });
    for (Item i : List.of(mouse, dongle)) {
      int linkEvents =
          t.db
              .jdbi()
              .withHandle(
                  h ->
                      h.createQuery(
                              "SELECT COUNT(*) FROM history_events WHERE action = 'link'"
                                  + " AND entity_id = :i")
                          .bind("i", i.id())
                          .mapTo(Integer.class)
                          .one());
      assertThat(linkEvents).as("link history on %s", i.assetTag()).isEqualTo(1);
    }

    // Move: "Also move" offers the dongle ticked; unticked, the pair ends up separated
    javax.swing.SwingUtilities.invokeLater(
        () ->
            dev.homelabinv.desktop.dialogs.MoveDialog.open(
                mf, mf.ctx(), List.of(itemSvc.get(mouse.id())), () -> {}));
    DialogFixture mv =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().equals("Move " + mouse.assetTag());
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    javax.swing.JCheckBox also =
        eventually(
            () -> named(mv.target(), "alsoMove." + dongle.assetTag(), javax.swing.JCheckBox.class),
            b -> b != null && GuiActionRunner.execute(b::isShowing));
    assertThat(also).as("Also move %s offered", dongle.assetTag()).isNotNull();
    assertThat(GuiActionRunner.execute(also::isSelected)).isTrue();
    assertThat(GuiActionRunner.execute(also::isEnabled)).isTrue();
    mv.checkBox("alsoMove." + dongle.assetTag()).uncheck();
    @SuppressWarnings("unchecked")
    dev.homelabinv.desktop.components.Picker<Location> to =
        (dev.homelabinv.desktop.components.Picker<Location>) mv.panel("moveToPicker").target();
    GuiActionRunner.execute(() -> to.setValue(bin));
    mv.button("moveButton").click();
    assertThat(eventually(() -> itemSvc.get(mouse.id()).locationId(), l -> bin.id().equals(l)))
        .isEqualTo(bin.id());
    assertThat(itemSvc.get(dongle.id()).locationId()).isEqualTo(shelf.id());
    assertThat(linkSvc.links(mouse.id()).get(0).separated()).isTrue();
    String view =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery("SELECT query FROM saved_views WHERE name = 'Separated pairs'")
                        .mapTo(String.class)
                        .one());
    assertThat(
            new SearchService(t.db)
                .page(view, Sort.parse("name"), null, 200).rows().stream()
                    .map(r -> r.item().id())
                    .toList())
        .contains(mouse.id(), dongle.id());

    // Lending a device offers its accessory; returning it offers the accessory back
    Item device =
        itemSvc.create(
            t.editor,
            Map.of("name", "GUI loan device", "category", "Tool", "location_id", shelf.id()),
            Map.of(),
            List.of());
    Item battery =
        itemSvc.create(
            t.editor,
            Map.of("name", "GUI loan battery", "category", "Tool", "location_id", shelf.id()),
            Map.of(),
            List.of());
    linkSvc.link(t.editor, battery.id(), device.id(), "accessory_of", null);
    for (dev.homelabinv.core.domain.Status target :
        List.of(
            dev.homelabinv.core.domain.Status.LENT_OUT,
            dev.homelabinv.core.domain.Status.IN_STOCK)) {
      Item now = itemSvc.get(device.id());
      javax.swing.SwingUtilities.invokeLater(
          () ->
              dev.homelabinv.desktop.dialogs.StatusDialog.open(
                  mf, mf.ctx(), List.of(now), () -> {}));
      DialogFixture sd =
          WindowFinder.findDialog(
                  new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                    @Override
                    protected boolean isMatching(javax.swing.JDialog d) {
                      return d.isShowing()
                          && d.getTitle().equals("Change status – " + device.assetTag());
                    }
                  })
              .withTimeout(15_000)
              .using(robot);
      sd.comboBox("statusTarget").selectItem(dev.homelabinv.core.i18n.Labels.of(target));
      javax.swing.JCheckBox offer =
          eventually(
              () ->
                  named(
                      sd.target(),
                      "statusLinked." + battery.assetTag(),
                      javax.swing.JCheckBox.class),
              b -> b != null && GuiActionRunner.execute(b::isShowing));
      assertThat(offer).as("%s offers %s", target, battery.assetTag()).isNotNull();
      assertThat(GuiActionRunner.execute(offer::isSelected)).isTrue();
      if (target == dev.homelabinv.core.domain.Status.LENT_OUT) {
        sd.textBox("field.borrower").setText("Ola");
      }
      sd.button("statusSave").click();
      assertThat(eventually(() -> itemSvc.get(battery.id()).status(), s -> s == target))
          .isEqualTo(target);
      assertThat(itemSvc.get(device.id()).status()).isEqualTo(target);
      eventually(() -> GuiActionRunner.execute(() -> sd.target().isShowing()), v -> !v);
    }
  }

  /** The showing component named {@code name} under {@code root}, looked up on the EDT. */
  static <C extends java.awt.Component> C named(
      java.awt.Container root, String name, Class<C> type) {
    return GuiActionRunner.execute(
        () -> {
          java.util.ArrayDeque<java.awt.Component> q = new java.util.ArrayDeque<>();
          q.add(root);
          while (!q.isEmpty()) {
            java.awt.Component c = q.poll();
            if (name.equals(c.getName()) && type.isInstance(c)) {
              return type.cast(c);
            }
            if (c instanceof java.awt.Container k) {
              q.addAll(java.util.Arrays.asList(k.getComponents()));
            }
          }
          return null;
        });
  }

  static GenericTypeMatcher<java.awt.Component> byName(String name) {
    return new GenericTypeMatcher<>(java.awt.Component.class) {
      @Override
      protected boolean isMatching(java.awt.Component c) {
        return name.equals(c.getName()) && c.isShowing();
      }
    };
  }

  static String clipboard() throws Exception {
    Thread.sleep(300);
    return (String)
        java.awt.Toolkit.getDefaultToolkit()
            .getSystemClipboard()
            .getData(java.awt.datatransfer.DataFlavor.stringFlavor);
  }

  /** Item windows now open (FIXES F-08). */
  static List<javax.swing.JDialog> openForms() {
    return GuiActionRunner.execute(
        () -> {
          List<javax.swing.JDialog> out = new java.util.ArrayList<>();
          for (java.awt.Window w : java.awt.Window.getWindows()) {
            if (w instanceof javax.swing.JDialog d
                && d.isShowing()
                && d instanceof dev.homelabinv.desktop.dialogs.ItemFormDialog) {
              out.add(d);
            }
          }
          out.sort(java.util.Comparator.comparing(javax.swing.JDialog::getTitle));
          return out;
        });
  }
}
