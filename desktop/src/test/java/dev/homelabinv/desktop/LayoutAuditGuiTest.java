package dev.homelabinv.desktop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.frame.MainFrame;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Window;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.AbstractButton;
import javax.swing.CellRendererPane;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JMenuItem;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assertj.swing.core.BasicRobot;
import org.assertj.swing.core.GenericTypeMatcher;
import org.assertj.swing.core.Robot;
import org.assertj.swing.edt.GuiActionRunner;
import org.assertj.swing.finder.WindowFinder;
import org.assertj.swing.fixture.DialogFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Opens every screen, every item tab and the main dialogs at a small and a large window size and
 * checks the geometry: no button or combo box stretched far past its preferred height, no text
 * field squeezed to a sliver, no screen whose content stops high above its bottom edge. Catches
 * MigLayout cell slips (a hidden {@code hidemode 3} component in a {@code split}, a row index
 * pointing at the wrong component).
 */
class LayoutAuditGuiTest {
  @TempDir static Path dir;
  static TestDb t;
  static Robot robot;
  static MainFrame mf;
  static List<Window> earlier = List.of();

  @AfterAll
  static void stop() {
    if (mf != null) {
      GuiActionRunner.execute(
          () -> {
            // closing the main window calls System.exit (ending the test run): drop its
            // listeners first, then dispose everything this test opened
            mf.stopBackgroundWork();
            for (java.awt.event.WindowListener l : mf.getWindowListeners()) {
              mf.removeWindowListener(l);
            }
            for (Window w : Window.getWindows()) {
              // only this test's windows: an earlier test's hidden main window still exits the
              // JVM when disposed
              if (!earlier.contains(w)) {
                w.dispose();
              }
            }
          });
    }
    if (robot != null) {
      robot.cleanUp();
    }
    if (t != null) {
      t.close();
    }
  }

  @Test
  void everyScreenAndDialogIsLaidOutSanely() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display");
    earlier = GuiActionRunner.execute(() -> List.of(Window.getWindows()));
    t = TestDb.fresh("layoutaudit");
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
                "Lab", "LAB", LocationType.ROOM, home.id(), null, null, null, false, null));
    Location shelf =
        locs.create(
            t.editor,
            new LocationInput(
                "Shelf", "SH1", LocationType.SHELF, room.id(), null, null, null, false, null));
    Location rack =
        locs.create(
            t.editor,
            new LocationInput(
                "Rack", "RK1", LocationType.RACK, room.id(), 24, null, null, false, null));
    ItemService items = new ItemService(t.db);
    Item first = null;
    for (String[] s : new String[][] {{"Dell R730", "Server"}, {"Cordless drill", "Tool"}}) {
      Map<String, Object> f = new HashMap<>();
      f.put("name", s[0]);
      f.put("category", s[1]);
      f.put("location_id", shelf.id());
      Item i = items.create(t.editor, f, Map.of(), List.of());
      if (first == null) {
        first = i;
      }
    }
    Path cfg = t.configFile(dir, "audit");
    robot = BasicRobot.robotWithCurrentAwtHierarchy();
    Thread app = new Thread(() -> App.main(new String[] {"--config", cfg.toString()}), "app");
    app.setDaemon(true);
    app.start();
    DialogFixture login =
        WindowFinder.findDialog(
                new GenericTypeMatcher<JDialog>(JDialog.class) {
                  @Override
                  protected boolean isMatching(JDialog d) {
                    return d.isShowing() && d.getTitle().contains("Log in");
                  }
                })
            .withTimeout(30_000)
            .using(robot);
    login.textBox("username").setText("admin");
    login.textBox("password").setText("admin-pw");
    login.button("loginButton").click();
    mf = (MainFrame) WindowFinder.findFrame("mainFrame").withTimeout(30_000).using(robot).target();

    Set<String> problems = new LinkedHashSet<>();
    String[] screens = {
      "dashboard",
      "items",
      "pendingLabels",
      "locations",
      "maintenance",
      "loans",
      "stock",
      "purchases",
      "labels",
      "activity",
      "reports"
    };
    Item item = first;
    // a laptop-sized window and a large one (the bugs differ: squeezed vs stretched)
    for (Dimension size : List.of(new Dimension(1100, 720), new Dimension(1580, 980))) {
      String at = size.width + "x" + size.height;
      GuiActionRunner.execute(() -> mf.setBounds(0, 0, size.width, size.height));
      for (String s : screens) {
        GuiActionRunner.execute(() -> mf.nav().go(s, null));
        settle();
        audit("screen " + s + " @" + at, "screen." + s, problems);
      }
      GuiActionRunner.execute(() -> mf.nav().go("item", item.id()));
      settle();
      auditTabs("item @" + at, "screen.item", problems);
      GuiActionRunner.execute(() -> mf.nav().go("location", shelf.id()));
      settle();
      audit("location @" + at, "screen.location", problems);
      GuiActionRunner.execute(() -> mf.nav().go("location", rack.id()));
      settle();
      audit("rack @" + at, "screen.location", problems);
    }
    GuiActionRunner.execute(() -> mf.setBounds(0, 0, 1280, 820));
    // clicking Items in the sidebar while an item is open goes back to the list, even when the
    // mouse moves a pixel between press and release (Swing then sends no mouseClicked)
    GuiActionRunner.execute(() -> mf.nav().go("item", item.id()));
    settle();
    var side = GuiActionRunner.execute(() -> mf.sidebar().nav());
    java.awt.Rectangle r = GuiActionRunner.execute(() -> side.bounds("Items"));
    Point at =
        GuiActionRunner.execute(
            () -> {
              Point p = new Point(r.x + 30, r.y + r.height / 2);
              SwingUtilities.convertPointToScreen(p, side);
              return p;
            });
    robot.moveMouse(at);
    robot.pressMouse(org.assertj.swing.core.MouseButton.LEFT_BUTTON);
    robot.moveMouse(new Point(at.x + 2, at.y + 1));
    robot.releaseMouse(org.assertj.swing.core.MouseButton.LEFT_BUTTON);
    settle();
    assertThat(GuiActionRunner.execute(() -> find(mf, "screen.items") != null))
        .as("Items in the sidebar leaves the open item")
        .isTrue();
    for (String a :
        new String[] {
          "file.newFull",
          "file.newQuick",
          "file.newLocation",
          "file.newPurchase",
          "file.newCategory",
          "file.importCsv",
          "tools.categories",
          "admin.users",
          "admin.settings",
          "help.about",
          "help.search"
        }) {
      dialog(a, problems);
    }
    GuiActionRunner.execute(() -> mf.nav().go("item", item.id()));
    settle();
    for (String a :
        new String[] {
          "item.edit",
          "item.status",
          "item.move",
          "item.lend",
          "item.note",
          "item.link",
          "file.print"
        }) {
      dialog(a, problems);
    }
    problems.forEach(p -> System.err.println("LAYOUT " + p));
    assertThat(problems).isEmpty();
  }

  static void settle() throws InterruptedException {
    robot.waitForIdle();
    Thread.sleep(700);
    robot.waitForIdle();
  }

  /** Every tab of every tabbed pane under the named screen (History, Settings pages …). */
  static void auditTabs(String where, String screenName, Set<String> problems) throws Exception {
    List<JTabbedPane> tabs =
        GuiActionRunner.execute(
            () -> {
              List<JTabbedPane> l = new ArrayList<>();
              collect(find(mf, screenName), JTabbedPane.class, l);
              return l;
            });
    audit(where, screenName, problems);
    for (JTabbedPane tp : tabs) {
      int n = GuiActionRunner.execute(tp::getTabCount);
      for (int i = 0; i < n; i++) {
        int k = i;
        String title = GuiActionRunner.execute(() -> tp.getTitleAt(k));
        GuiActionRunner.execute(() -> tp.setSelectedIndex(k));
        settle();
        // tabs may be short forms (Purchase & warranty): geometry only, no empty-space check
        check(
            where + " tab " + title, GuiActionRunner.execute(() -> find(mf, screenName)), problems);
      }
    }
  }

  void dialog(String action, Set<String> problems) throws Exception {
    List<Window> before = GuiActionRunner.execute(() -> List.of(Window.getWindows()));
    SwingUtilities.invokeLater(
        () -> {
          mf.actions().refreshNow();
          mf.actions().run(action);
        });
    Window w = null;
    for (int i = 0; i < 40 && w == null; i++) {
      Thread.sleep(150);
      w =
          GuiActionRunner.execute(
              () -> {
                for (Window x : Window.getWindows()) {
                  if (x.isShowing() && x != mf && !before.contains(x)) {
                    return x;
                  }
                }
                return null;
              });
    }
    if (w == null) {
      problems.add("dialog " + action + ": nothing opened");
      return;
    }
    Window win = w;
    settle();
    check("dialog " + action, win, problems);
    List<JTabbedPane> tabs = new ArrayList<>();
    GuiActionRunner.execute(() -> collect(win, JTabbedPane.class, tabs));
    for (JTabbedPane tp : tabs) {
      int n = GuiActionRunner.execute(tp::getTabCount);
      for (int i = 0; i < n; i++) {
        int k = i;
        String title = GuiActionRunner.execute(() -> tp.getTitleAt(k));
        GuiActionRunner.execute(() -> tp.setSelectedIndex(k));
        settle();
        check("dialog " + action + " tab " + title, win, problems);
      }
    }
    // a dialog made larger must give the room to its content, not to one button
    GuiActionRunner.execute(
        () -> {
          win.setSize((int) (win.getWidth() * 1.4), (int) (win.getHeight() * 1.4));
          win.validate();
        });
    settle();
    check("dialog " + action + " enlarged", win, problems);
    GuiActionRunner.execute(win::dispose);
    settle();
  }

  static void audit(String where, String screenName, Set<String> problems) {
    GuiActionRunner.execute(
        () -> {
          Component root = find(mf, screenName);
          if (root == null) {
            problems.add(where + ": no component named " + screenName);
            return null;
          }
          check(where, root, problems);
          emptyBelow(where, (JComponent) root, problems);
          return null;
        });
  }

  static void check(String where, Component root, Set<String> problems) {
    GuiActionRunner.execute(
        () -> {
          walk(where, root, problems);
          return null;
        });
  }

  private static void walk(String where, Component c, Set<String> problems) {
    if (!c.isShowing() || c instanceof CellRendererPane) {
      return;
    }
    Dimension pref = c.getPreferredSize();
    String id = describe(c);
    if ((c instanceof AbstractButton && !(c instanceof JMenuItem)) || c instanceof JComboBox) {
      if (c.getHeight() > Math.max(pref.height * 1.5, pref.height + 14)) {
        problems.add(
            where + ": " + id + " is " + c.getHeight() + " px tall (wants " + pref.height + ")");
      }
    }
    if (c instanceof JTextField
        && !(SwingUtilities.getAncestorOfClass(JComboBox.class, c) != null)
        && !(SwingUtilities.getAncestorOfClass(JSpinner.class, c) != null)
        && !(SwingUtilities.getAncestorOfClass(JTable.class, c) != null)) {
      int want = Math.min(pref.width, 140);
      boolean narrowOnPurpose = ((JTextField) c).getColumns() > 0 && pref.width < 60;
      if (c.getWidth() < want * 0.6 || (c.getWidth() < 50 && !narrowOnPurpose)) {
        problems.add(
            where + ": " + id + " is " + c.getWidth() + " px wide (wants " + pref.width + ")");
      }
    }
    if (c instanceof Container k
        && !(c instanceof JComboBox)
        && !(c instanceof JSpinner)
        && !(c instanceof JTable)
        && !(c instanceof JTextComponent)) {
      for (Component x : k.getComponents()) {
        walk(where, x, problems);
      }
    }
  }

  /** A screen whose content ends far above its bottom edge (a grow row given to nothing). */
  private static void emptyBelow(String where, JComponent root, Set<String> problems) {
    int[] bottom = {0};
    lowest(root, root, bottom);
    int empty = root.getHeight() - bottom[0];
    if (root.getHeight() > 0 && empty > root.getHeight() / 4 && empty > 120) {
      problems.add(
          where + ": content ends " + empty + " px above the bottom of " + root.getHeight());
    }
  }

  private static void lowest(Component c, JComponent root, int[] bottom) {
    if (!c.isShowing() || c instanceof CellRendererPane) {
      return;
    }
    if (c instanceof Container k
        && k.getComponentCount() > 0
        && !(c instanceof JComboBox)
        && !(c instanceof javax.swing.JScrollPane)
        && !(c instanceof JTabbedPane)) {
      for (Component x : k.getComponents()) {
        lowest(x, root, bottom);
      }
    } else {
      Point p = SwingUtilities.convertPoint(c.getParent(), c.getLocation(), root);
      bottom[0] = Math.max(bottom[0], p.y + c.getHeight());
    }
  }

  static String describe(Component c) {
    String text =
        c instanceof AbstractButton b
            ? b.getText()
            : c instanceof JComboBox<?> cb && cb.getSelectedItem() != null
                ? String.valueOf(cb.getSelectedItem())
                : null;
    return c.getClass().getSimpleName()
        + (c.getName() == null ? "" : " name=" + c.getName())
        + (text == null || text.isBlank() ? "" : " \"" + text + "\"");
  }

  static Component find(Container c, String name) {
    for (Component x : c.getComponents()) {
      if (name.equals(x.getName()) && x.isShowing()) {
        return x;
      }
      if (x instanceof Container k) {
        Component f = find(k, name);
        if (f != null) {
          return f;
        }
      }
    }
    return null;
  }

  static <T> Void collect(Component c, Class<T> type, List<T> out) {
    if (type.isInstance(c) && c.isShowing()) {
      out.add(type.cast(c));
    }
    if (c instanceof Container k) {
      for (Component x : k.getComponents()) {
        collect(x, type, out);
      }
    }
    return null;
  }
}
