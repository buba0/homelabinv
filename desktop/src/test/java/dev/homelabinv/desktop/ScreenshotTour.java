package dev.homelabinv.desktop;

import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.frame.MainFrame;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.swing.JDialog;
import javax.swing.SwingUtilities;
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
 * FIXES F-18b: captures every screen and the main dialogs to {@code
 * docs/screenshots/<screen>-<phase>-<theme>.png}. Opt-in: {@code -Dhlinv.shots=before|after} and
 * {@code -Dhlinv.theme=light|dark}; skipped otherwise (and when headless). With {@code
 * -Dhlinv.fontSize=11..20} the tour runs at that text size ({@code ui.font_size}) and the files are
 * named {@code <screen>-<phase>-<theme>-<size>.png}.
 */
class ScreenshotTour {
  @TempDir static Path dir;
  static TestDb t;
  static Robot robot;

  @AfterAll
  static void stop() {
    if (robot != null) {
      robot.cleanUp();
    }
    if (t != null) {
      t.close();
    }
  }

  @Test
  void tour() throws Exception {
    String phase = System.getProperty("hlinv.shots", "");
    String theme = System.getProperty("hlinv.theme", "light");
    String fontSize = System.getProperty("hlinv.fontSize", "");
    assumeTrue(!phase.isBlank(), "screenshots not requested");
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display");
    Path out = Path.of(System.getProperty("hlinv.shotsDir", "../docs/screenshots"));
    Files.createDirectories(out);
    t = TestDb.fresh("shots" + theme);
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
                "Shelf 2", "SH2", LocationType.SHELF, room.id(), null, null, null, false, null));
    Location rack =
        locs.create(
            t.editor,
            new LocationInput(
                "Rack A", "RACKA", LocationType.RACK, room.id(), 24, null, null, false, null));
    ItemService items = new ItemService(t.db);
    Item server = null;
    String[][] seed = {
      {"Dell R730", "Server"},
      {"Synology DS920+", "NAS"},
      {"WD Red 8TB", "Hard drive (HDD)"},
      {"Cordless drill", "Tool"},
      {"Logitech MX mouse", "Tool"},
      {"USB receiver", "Tool"}
    };
    for (String[] s : seed) {
      Map<String, Object> f = new HashMap<>();
      f.put("name", s[0]);
      f.put("category", s[1]);
      f.put("location_id", s[1].equals("Server") ? rack.id() : shelf.id());
      Item i = items.create(t.editor, f, Map.of(), List.of());
      if (server == null) {
        server = i;
        items.move(
            t.editor,
            List.of(i.id()),
            rack.id(),
            new ItemService.RackPos(10, 2, dev.homelabinv.core.domain.RackFace.FRONT));
      }
    }
    Path cfg = t.configFile(dir, "shots");
    String extra = "ui.theme=" + theme + "\n";
    if (!fontSize.isBlank()) {
      extra += "ui.font_size=" + Integer.parseInt(fontSize.trim()) + "\n";
      // the size is part of the file name: <screen>-<phase>-<theme>-<size>.png
      theme = theme + "-" + fontSize.trim();
    }
    Files.writeString(cfg, extra, java.nio.file.StandardOpenOption.APPEND);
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
    shot(login.target(), out, "login", phase, theme);
    login.textBox("username").setText("admin");
    login.textBox("password").setText("admin-pw");
    login.button("loginButton").click();
    MainFrame mf =
        (MainFrame) WindowFinder.findFrame("mainFrame").withTimeout(30_000).using(robot).target();
    // -Dhlinv.size=WxH: window size (issue #7 checks that screens follow the window)
    String[] wh = System.getProperty("hlinv.size", "1240x820").split("x");
    int fw = Integer.parseInt(wh[0]);
    int fh = Integer.parseInt(wh[1]);
    GuiActionRunner.execute(() -> mf.setBounds(0, 0, fw, fh));

    String[] screens = {
      "dashboard",
      "items",
      "locations",
      "maintenance",
      "loans",
      "stock",
      "purchases",
      "labels",
      "activity",
      "reports"
    };
    for (String s : screens) {
      GuiActionRunner.execute(() -> mf.nav().go(s, null));
      shot(mf, out, s, phase, theme);
      if (Boolean.getBoolean("hlinv.tips")) {
        GuiActionRunner.execute(() -> reportMissingTips(mf, "screen " + s));
      }
    }
    // a filter set: the Clear filters button shows
    GuiActionRunner.execute(() -> mf.nav().go("items", "dell"));
    shot(mf, out, "items-filtered", phase, theme);
    // the menu bar with the File menu open (dark theme readability)
    GuiActionRunner.execute(() -> mf.getJMenuBar().getMenu(0).doClick(0));
    Thread.sleep(400);
    shot(mf, out, "menu", phase, theme);
    GuiActionRunner.execute(
        () -> javax.swing.MenuSelectionManager.defaultManager().clearSelectedPath());
    Item srv = server;
    GuiActionRunner.execute(() -> mf.nav().go("item", srv.id()));
    shot(mf, out, "item", phase, theme);
    GuiActionRunner.execute(() -> mf.nav().go("location", shelf.id()));
    shot(mf, out, "location", phase, theme);
    GuiActionRunner.execute(() -> mf.nav().go("location", rack.id()));
    shot(mf, out, "rack", phase, theme);
    dialog(mf, "file.newFull", out, "item-form", phase, theme);
    dialog(mf, "file.newQuick", out, "quick-add", phase, theme);
    dialog(mf, "tools.categories", out, "categories", phase, theme);
    dialog(mf, "admin.settings", out, "settings", phase, theme);
    dialog(mf, "help.about", out, "about", phase, theme);
    if (Boolean.getBoolean("hlinv.tips")) {
      for (String a :
          new String[] {
            "file.newLocation",
            "file.newPurchase",
            "file.newCategory",
            "admin.users",
            "tools.printers",
            "tools.templates",
            "file.importCsv"
          }) {
        dialog(mf, a, out, "tips-" + a, phase, theme);
      }
      GuiActionRunner.execute(() -> mf.nav().go("item", srv.id()));
      Thread.sleep(800);
      for (String a :
          new String[] {
            "item.edit",
            "item.status",
            "item.move",
            "item.lend",
            "item.note",
            "item.link",
            "item.stock"
          }) {
        dialog(mf, a, out, "tips-" + a, phase, theme);
      }
    }
    dialog(mf, "help.search", out, "command-palette", phase, theme);
    GuiActionRunner.execute(() -> mf.nav().go("item", srv.id()));
    Thread.sleep(800);
    dialog(mf, "file.print", out, "print", phase, theme);
    SwingUtilities.invokeLater(
        () ->
            dev.homelabinv.desktop.util.ErrorDialog.show(
                mf, new IllegalStateException("The database didn't answer in time.")));
    Thread.sleep(1200);
    shotTopDialog(mf, out, "error", phase, theme);
    GuiActionRunner.execute(
        () -> {
          for (Window x : Window.getWindows()) {
            if (x != mf) {
              x.dispose();
            }
          }
        });
    // switch to the other theme while running (no restart) and capture the dashboard
    String other = theme.startsWith("dark") ? "light" : "dark";
    GuiActionRunner.execute(
        () -> {
          mf.ctx().cfg().save(java.util.Map.of("ui.theme", other));
          mf.applyAppearance();
          mf.nav().go("dashboard", null);
        });
    shot(mf, out, "live-" + other, phase, theme);
  }

  /** Runs an action, captures the dialog (or window) it opens, then closes it. */
  void dialog(MainFrame mf, String action, Path out, String name, String phase, String theme)
      throws Exception {
    List<Window> before = GuiActionRunner.execute(() -> List.of(Window.getWindows()));
    SwingUtilities.invokeLater(
        () -> {
          mf.actions().refreshNow();
          mf.actions().run(action);
        });
    Window w = null;
    for (int i = 0; i < 50 && w == null; i++) {
      Thread.sleep(200);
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
      System.err.println("no window for " + action);
      return;
    }
    if (Boolean.getBoolean("hlinv.grow")) {
      // issue #7: a dialog made 60 % larger must give the room to its content
      Window grow = w;
      GuiActionRunner.execute(
          () -> {
            grow.setBounds(0, 0, (int) (grow.getWidth() * 1.6), (int) (grow.getHeight() * 1.6));
            grow.validate();
          });
    }
    shot(w, out, name, phase, theme);
    Window probe = w;
    GuiActionRunner.execute(() -> reportMissingTips(probe, name));
    Window close = w;
    GuiActionRunner.execute(() -> close.dispose());
  }

  /** Lists input fields without a tooltip (FieldHelp coverage), on stderr. */
  static Void reportMissingTips(java.awt.Component c, String where) {
    if (c instanceof javax.swing.JComponent j
        && j.isShowing()
        && dev.homelabinv.desktop.ui.FieldHelpProbe.isField(j)
        && (j.getToolTipText() == null || j.getToolTipText().isBlank())) {
      System.err.println(
          "NO TIP in "
              + where
              + ": "
              + j.getClass().getSimpleName()
              + " name="
              + j.getName()
              + " label="
              + dev.homelabinv.desktop.ui.FieldHelpProbe.labelOf(j));
    }
    if (c instanceof java.awt.Container k
        && !(c instanceof javax.swing.JComboBox)
        && !(c instanceof javax.swing.JSpinner)
        && !(c instanceof javax.swing.JTable)) {
      for (java.awt.Component x : k.getComponents()) {
        reportMissingTips(x, where);
      }
    }
    return null;
  }

  void shotTopDialog(MainFrame mf, Path out, String name, String phase, String theme)
      throws Exception {
    Window w =
        GuiActionRunner.execute(
            () -> {
              for (Window x : Window.getWindows()) {
                if (x.isShowing() && x != mf && x instanceof JDialog) {
                  return x;
                }
              }
              return null;
            });
    if (w != null) {
      shot(w, out, name, phase, theme);
      Window close = w;
      GuiActionRunner.execute(() -> close.dispose());
    }
  }

  static void shot(Window w, Path out, String name, String phase, String theme) throws Exception {
    robot.waitForIdle();
    Thread.sleep(1500);
    robot.waitForIdle();
    GuiActionRunner.execute(() -> w.toFront());
    Thread.sleep(300);
    Rectangle r = GuiActionRunner.execute(() -> w.getBounds());
    BufferedImage img = new java.awt.Robot().createScreenCapture(r);
    ImageIO.write(img, "png", out.resolve(name + "-" + phase + "-" + theme + ".png").toFile());
  }
}
