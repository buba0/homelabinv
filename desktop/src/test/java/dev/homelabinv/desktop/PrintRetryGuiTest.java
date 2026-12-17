package dev.homelabinv.desktop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.dialogs.PrintDialog;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.JComboBox;
import javax.swing.SwingUtilities;
import org.assertj.swing.core.BasicRobot;
import org.assertj.swing.core.Robot;
import org.assertj.swing.edt.GuiActionRunner;
import org.assertj.swing.finder.WindowFinder;
import org.assertj.swing.fixture.DialogFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Print dialog: an unreachable printer shows Retry; Retry prints with the current settings. */
class PrintRetryGuiTest {
  @TempDir static Path dir;
  static TestDb t;
  static Robot robot;
  static Item item;
  static Path out;

  @BeforeAll
  static void start() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    t = TestDb.fresh("printretry");
    PrintService ps = new PrintService(t.db);
    // nothing listens on port 9 here: the connection is refused at once
    ps.savePrinter(
        t.admin,
        new Printer(
            null,
            "Dead Zebra",
            "zpl",
            "tcp://127.0.0.1:9",
            null,
            "40x25",
            203,
            "",
            true,
            Map.of(),
            0));
    out = dir.resolve("label.zpl");
    ps.savePrinter(
        t.admin,
        new Printer(
            null, "File Zebra", "zpl", "file:" + out, null, "40x25", 203, "", false, Map.of(), 0));
    LocationService ls = new LocationService(t.db);
    Location site =
        ls.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    Map<String, Object> f = new HashMap<>();
    f.put("name", "Retry drill");
    f.put("category", "Tool");
    f.put("location_id", site.id());
    item = new ItemService(t.db).create(t.editor, f, Map.of(), List.of());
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

  static <T> T eventually(Supplier<T> s, Predicate<T> ok) throws InterruptedException {
    long end = System.currentTimeMillis() + 20_000;
    T v = s.get();
    while (!ok.test(v) && System.currentTimeMillis() < end) {
      Thread.sleep(200);
      v = s.get();
    }
    return v;
  }

  static void choose(DialogFixture d, String name) {
    @SuppressWarnings("unchecked")
    JComboBox<Printer> c = (JComboBox<Printer>) d.comboBox("printer").target();
    GuiActionRunner.execute(
        () -> {
          for (int i = 0; i < c.getItemCount(); i++) {
            if (c.getItemAt(i).name().equals(name)) {
              c.setSelectedIndex(i);
            }
          }
        });
  }

  @Test
  void unreachablePrinterOffersRetryAndRetryUsesTheCurrentPrinter() throws Exception {
    SwingUtilities.invokeLater(() -> PrintDialog.forItems(null, ctx(t.editor), List.of(item)));
    DialogFixture d =
        WindowFinder.findDialog(
                new org.assertj.swing.core.GenericTypeMatcher<javax.swing.JDialog>(
                    javax.swing.JDialog.class) {
                  @Override
                  protected boolean isMatching(javax.swing.JDialog x) {
                    return x.isShowing() && x.getTitle().startsWith("Print labels");
                  }
                })
            .withTimeout(15_000)
            .using(robot);
    eventually(
        () -> GuiActionRunner.execute(() -> d.button("printButton").target().isEnabled()), b -> b);
    javax.swing.JButton retry =
        robot.finder().findByName(d.target(), "retryButton", javax.swing.JButton.class, false);
    javax.swing.JLabel status =
        robot.finder().findByName(d.target(), "printStatus", javax.swing.JLabel.class, false);
    choose(d, "Dead Zebra");
    d.button("printButton").click();
    boolean shown = eventually(() -> GuiActionRunner.execute(() -> retry.isShowing()), b -> b);
    String text = GuiActionRunner.execute(() -> status.getText());
    assertThat(shown).as("Retry after a failed print; status: " + text).isTrue();
    assertThat(text).contains("Couldn't print on Dead Zebra").contains("Retry");
    // Retry again on the dead printer: still fails, Retry is offered again
    GuiActionRunner.execute(() -> retry.doClick());
    assertThat(
            eventually(
                () ->
                    GuiActionRunner.execute(
                        () -> retry.isShowing() && status.getText().contains("Dead")),
                b -> b))
        .isTrue();
    // pick a working printer and Retry: it prints there
    choose(d, "File Zebra");
    GuiActionRunner.execute(() -> retry.doClick());
    String done =
        eventually(
            () -> GuiActionRunner.execute(() -> status.getText()), s -> s.startsWith("Sent to"));
    assertThat(done).isEqualTo("Sent to File Zebra.");
    assertThat(GuiActionRunner.execute(() -> retry.isShowing())).isFalse();
    assertThat(Files.size(out)).isPositive();
    d.close();
  }
}
