package dev.homelabinv.desktop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.dialogs.CategoriesDialog;
import java.awt.GraphicsEnvironment;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assertj.swing.core.BasicRobot;
import org.assertj.swing.core.GenericTypeMatcher;
import org.assertj.swing.core.Robot;
import org.assertj.swing.finder.WindowFinder;
import org.assertj.swing.fixture.DialogFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** SPEC-MENUS 9.3: New category in Tools → Categories and Fields creates and selects it. */
class CategoriesDialogGuiTest {
  static TestDb t;
  static Robot robot;

  @BeforeAll
  static void start() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    t = TestDb.fresh("catsgui");
    robot = BasicRobot.robotWithNewAwtHierarchy();
    robot.settings().delayBetweenEvents(20);
  }

  @AfterAll
  static void stop() {
    if (robot != null) {
      robot.cleanUp();
    }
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

  static GenericTypeMatcher<JButton> text(String s) {
    return new GenericTypeMatcher<>(JButton.class) {
      @Override
      protected boolean isMatching(JButton b) {
        return s.equals(b.getText()) && b.isShowing();
      }
    };
  }

  @Test
  void adminAddsACategory() throws Exception {
    SwingUtilities.invokeLater(() -> CategoriesDialog.open(null, ctx(t.admin)));
    DialogFixture cats =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("Categories");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    cats.button("newCategoryTop").click();
    DialogFixture nc =
        WindowFinder.findDialog("newCategoryDialog").withTimeout(10_000).using(robot);
    nc.textBox("newCategoryName").enterText("GUI gadgets");
    nc.button("newCategorySave").click();
    long end = System.currentTimeMillis() + 15_000;
    boolean made = false;
    while (!made && System.currentTimeMillis() < end) {
      made =
          new CategoryService(t.db).list().stream().anyMatch(c -> c.name().equals("GUI gadgets"));
      Thread.sleep(200);
    }
    String err = nc.target().isShowing() ? nc.label("newCategoryError").text() : "(dialog closed)";
    assertThat(made).as("category created; dialog says: " + err).isTrue();
  }

  @Test
  void iconsAddedElsewhereShowInTheIconsTab() throws Exception {
    java.awt.image.BufferedImage img =
        new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB);
    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(img, "png", o);
    // "another device" adds an icon straight into the shared database
    new dev.homelabinv.core.service.IconService(t.db).add(t.editor, "my-nas", o.toByteArray());
    SwingUtilities.invokeLater(() -> CategoriesDialog.open(null, ctx(t.admin)));
    DialogFixture cats =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("Categories");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    cats.tabbedPane("categoryTabs").selectTab("Icons");
    org.assertj.swing.fixture.JListFixture grid = cats.list("iconGrid");
    long end = System.currentTimeMillis() + 15_000;
    java.util.List<String> shown = java.util.List.of();
    while (System.currentTimeMillis() < end && !shown.contains("custom:my-nas")) {
      shown =
          org.assertj.swing.edt.GuiActionRunner.execute(
              () -> {
                java.util.List<String> l = new java.util.ArrayList<>();
                for (int i = 0; i < grid.target().getModel().getSize(); i++) {
                  l.add(String.valueOf(grid.target().getModel().getElementAt(i)));
                }
                return l;
              });
      Thread.sleep(200);
    }
    assertThat(shown).contains("custom:my-nas");
    cats.close();
  }

  @Test
  void enlargingTheWindowGivesTheTablesTheRoom() throws Exception {
    SwingUtilities.invokeLater(() -> CategoriesDialog.open(null, ctx(t.admin)));
    DialogFixture cats =
        WindowFinder.findDialog(
                new GenericTypeMatcher<javax.swing.JDialog>(javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog d) {
                    return d.isShowing() && d.getTitle().startsWith("Categories");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    javax.swing.JTable builtins = cats.table("builtinFields").target();
    robot.waitForIdle();
    int before =
        org.assertj.swing.edt.GuiActionRunner.execute(() -> builtins.getParent().getWidth());
    org.assertj.swing.edt.GuiActionRunner.execute(
        () -> {
          java.awt.Window w = cats.target();
          w.setBounds(0, 0, w.getWidth() + 400, w.getHeight());
          w.validate();
        });
    robot.waitForIdle();
    Thread.sleep(500);
    int after =
        org.assertj.swing.edt.GuiActionRunner.execute(() -> builtins.getParent().getWidth());
    assertThat(after).as("built-in fields table width after +400 px").isGreaterThan(before + 200);
    cats.close();
  }
}
