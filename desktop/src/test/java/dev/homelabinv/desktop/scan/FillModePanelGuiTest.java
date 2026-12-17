package dev.homelabinv.desktop.scan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.scan.FillScan;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.BatchRequest;
import dev.homelabinv.core.service.LabelPoolService.State;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.AppContext;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** PENDING-LABELS.md 6.1 / 10.2 UI: the Fill mode queue, Skip, Fill, Save first, Undo, Stop. */
class FillModePanelGuiTest {
  static TestDb t;
  static Location home;
  static LabelPoolService pool;
  static final List<String> beeps = new CopyOnWriteArrayList<>();
  static final List<String> summaries = new CopyOnWriteArrayList<>();
  static final List<Item> opened = new CopyOnWriteArrayList<>();
  static FillModePanel panel;
  static JFrame window;

  @BeforeAll
  static void start() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    t = TestDb.fresh("fillgui");
    pool = new LabelPoolService(t.db);
    home =
        new LocationService(t.db)
            .create(
                t.editor,
                new LocationInput(
                    "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    Beeper.enabled = false;
    Beeper.listener = beeps::add;
  }

  @AfterAll
  static void stop() throws Exception {
    Beeper.listener = null;
    // let the panel's background loads finish before the next test class touches UIManager
    Thread.sleep(1000);
    if (window != null) {
      SwingUtilities.invokeAndWait(window::dispose);
      window = null;
    }
    SwingUtilities.invokeAndWait(() -> {});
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

  static void eventually(String what, BooleanSupplier ok) throws InterruptedException {
    long end = System.currentTimeMillis() + 20_000;
    while (!ok.getAsBoolean() && System.currentTimeMillis() < end) {
      Thread.sleep(100);
    }
    assertThat(ok.getAsBoolean()).as(what).isTrue();
  }

  static <T extends Component> T find(Class<T> type, String name) {
    return GuiActionRunner.execute(() -> find(window.getContentPane(), type, name));
  }

  static <T extends Component> T find(Container c, Class<T> type, String name) {
    for (Component k : c.getComponents()) {
      if (type.isInstance(k) && name.equals(k.getName())) {
        return type.cast(k);
      }
      if (k instanceof Container kc) {
        T f = find(kc, type, name);
        if (f != null) {
          return f;
        }
      }
    }
    return null;
  }

  static String text(String name) {
    return GuiActionRunner.execute(
        () -> find(window.getContentPane(), JLabel.class, name).getText());
  }

  static String openCode() {
    return GuiActionRunner.execute(panel::openCode);
  }

  static void click(String name) {
    JButton b = find(JButton.class, name);
    assertThat(b).as(name).isNotNull();
    SwingUtilities.invokeLater(b::doClick);
  }

  static void type(String field, String value) {
    JTextField f = find(JTextField.class, field);
    GuiActionRunner.execute(() -> f.setText(value));
  }

  @Test
  void queueSkipFillSaveFirstUndoAndStop() throws Exception {
    List<String> c =
        pool.reserve(t.editor, new BatchRequest(4, null, 1, null, null, null, null, true)).codes();
    FillScan session = new FillScan(t.db, t.editor);
    session.sticky(FillScan.CATEGORY, "Tool");
    session.sticky(FillScan.LOCATION, home.id());
    SwingUtilities.invokeAndWait(
        () -> {
          panel =
              new FillModePanel(
                  ctx(t.editor),
                  session,
                  new FillModePanel.Hooks() {
                    @Override
                    public void openItem(Item item) {
                      opened.add(item);
                    }

                    @Override
                    public void stopped(String summary) {
                      summaries.add(summary);
                    }
                  });
          window = new JFrame("Fill mode test");
          window.setContentPane(panel);
          window.setSize(1300, 600);
          window.setVisible(true);
        });
    // "Fill These" on three labels: queued in code order, the first opens by itself
    SwingUtilities.invokeLater(() -> panel.queue(List.of(c.get(2), c.get(1), c.get(0))));
    eventually("first opens", () -> c.get(0).equals(openCode()));
    assertThat(text("fillNext")).isEqualTo("Next: " + c.get(0));
    assertThat(text("fillCode")).isEqualTo(c.get(0));
    // Skip: the label stays pending, the next one opens
    click("fillSkip");
    eventually("second opens", () -> c.get(1).equals(openCode()));
    assertThat(text("fillNext")).isEqualTo("Next: " + c.get(1));
    assertThat(pool.find(c.get(0)).orElseThrow().state()).isEqualTo(State.PENDING);
    // Fill: the item is made, a log row with Undo, the next label opens
    type("fillName", "Queue disk");
    click("fillFill");
    eventually("third opens", () -> c.get(2).equals(openCode()));
    assertThat(pool.find(c.get(1)).orElseThrow().state()).isEqualTo(State.FILLED);
    assertThat(GuiActionRunner.execute(panel::logRows)).contains(c.get(1) + " → Queue disk ✔");
    assertThat(find(JButton.class, "fillUndo_" + c.get(1))).isNotNull();
    // scanning another label with unsaved input: "Save … first?"
    type("fillName", "Half typed");
    SwingUtilities.invokeLater(() -> panel.handle(c.get(3)));
    eventually(
        "save first bar",
        () -> GuiActionRunner.execute(() -> find(JLabel.class, "fillSaveFirstText").isShowing()));
    assertThat(text("fillSaveFirstText")).isEqualTo("Save " + c.get(2) + " first?");
    click("fillSaveFirstDraft");
    eventually("the scanned label opens", () -> c.get(3).equals(openCode()));
    assertThat(pool.find(c.get(2)).orElseThrow().draft().text("name")).isEqualTo("Half typed");
    // quick serial: a scan that isn't a code goes into the focused text field
    JTextField serial = find(JTextField.class, "fillSerial");
    GuiActionRunner.execute(
        () -> {
          panel.focusOwner = () -> serial;
          return null;
        });
    SwingUtilities.invokeLater(() -> panel.handle("SN-QUICK-77"));
    eventually(
        "serial typed",
        () -> "SN-QUICK-77".equals(GuiActionRunner.execute(() -> serial.getText())));
    assertThat(openCode()).isEqualTo(c.get(3));
    // Undo from the log row
    click("fillUndo_" + c.get(1));
    eventually("undone", () -> pool.find(c.get(1)).orElseThrow().state() == State.PENDING);
    // Stop: the summary
    GuiActionRunner.execute(panel::stop);
    assertThat(summaries).containsExactly("0 filled, 1 saved as draft, 1 skipped");
  }
}
