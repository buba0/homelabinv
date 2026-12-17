package dev.homelabinv.desktop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.fasterxml.jackson.databind.JsonNode;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.dialogs.SettingsWindow;
import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assertj.swing.core.BasicRobot;
import org.assertj.swing.core.Robot;
import org.assertj.swing.edt.GuiActionRunner;
import org.assertj.swing.finder.WindowFinder;
import org.assertj.swing.fixture.DialogFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Issue #1 / FIXES F-17: the Settings window's Printers page (inline Test print, Detect…) and
 * Notifications page (channel cards with Send test, the event × channel grid), as an admin and as
 * an editor (read-only). Skipped when there is no display.
 */
class SettingsWindowGuiTest {
  static TestDb t;
  static Robot robot;

  @BeforeAll
  static void start() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    t = TestDb.fresh("settingsgui");
    new PrintService(t.db)
        .savePrinter(
            t.admin,
            new Printer(
                null, "Desk PDF", "pdf", "file", null, "40x25", 203, "", true, Map.of(), 0));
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

  static DialogFixture open(Actor a, String page) {
    SwingUtilities.invokeLater(() -> SettingsWindow.open(null, ctx(a), page));
    DialogFixture w = WindowFinder.findDialog("settingsWindow").withTimeout(15_000).using(robot);
    eventually(() -> find(w, "page." + page, Component.class).isPresent(), b -> b);
    return w;
  }

  static <T extends Component> Optional<T> find(DialogFixture w, String name, Class<T> type) {
    return GuiActionRunner.execute(
        () ->
            robot
                .finder()
                .findAll(w.target(), c -> type.isInstance(c) && name.equals(c.getName()))
                .stream()
                .findFirst()
                .map(type::cast));
  }

  static <T extends Component> T get(DialogFixture w, String name, Class<T> type) {
    return find(w, name, type).orElseThrow(() -> new AssertionError("no component " + name));
  }

  static <T> T eventually(Supplier<T> s, Predicate<T> ok) {
    long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    T v = s.get();
    while (!ok.test(v) && System.nanoTime() < end) {
      try {
        Thread.sleep(150);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      }
      v = s.get();
    }
    return v;
  }

  static JsonNode setting(String key) {
    return t.db.jdbi().withHandle(h -> SettingsService.get(h, key).orElse(null));
  }

  /** Scrolls a control of the long Notifications page into view before the robot clicks it. */
  static void reveal(DialogFixture w, String name) {
    GuiActionRunner.execute(
        () -> {
          javax.swing.JComponent c = get(w, name, javax.swing.JComponent.class);
          c.scrollRectToVisible(new java.awt.Rectangle(c.getSize()));
        });
    robot.waitForIdle();
  }

  static String text(DialogFixture w, String name) {
    return GuiActionRunner.execute(() -> get(w, name, JLabel.class).getText());
  }

  static void close(DialogFixture w) {
    GuiActionRunner.execute(() -> w.target().dispose());
  }

  @Test
  void adminSetsUpAChannelTogglesTheMatrixAndTestPrints() {
    DialogFixture w = open(t.admin, "Notifications");
    w.button("settingsSave").requireDisabled(); // nothing set up: opening changes nothing

    // Send test on an empty card says what's missing, inline
    reveal(w, "notifyTest.ntfy");
    w.button("notifyTest.ntfy").click();
    assertThat(text(w, "notifyResult.ntfy")).contains("Fill in the fields first");

    // filling in a channel switches it on; the token is masked until Show
    w.textBox("notify.ntfy.url").setText("http://127.0.0.1:9");
    w.textBox("notify.ntfy.topic").setText("homelab");
    JPasswordField token = get(w, "notify.ntfy.token", JPasswordField.class);
    w.textBox("notify.ntfy.token").setText("s3cret");
    assertThat(GuiActionRunner.execute(() -> (int) token.getEchoChar())).isNotZero();
    reveal(w, "show.notify.ntfy.token");
    w.toggleButton("show.notify.ntfy.token").click();
    assertThat(GuiActionRunner.execute(() -> (int) token.getEchoChar())).isZero();
    w.checkBox("notifyOn.ntfy").requireSelected();

    // one matrix cell off
    reveal(w, "matrix.low_stock.email");
    w.checkBox("matrix.low_stock.email").requireSelected().click();
    assertThat(text(w, "settingsStatus")).contains("2 changes not saved");
    w.button("settingsSave").requireEnabled().click();
    JsonNode ntfy = eventually(() -> setting("notify.ntfy"), n -> n != null && n.isObject());
    assertThat(ntfy.get("url").asText()).isEqualTo("http://127.0.0.1:9");
    assertThat(ntfy.get("topic").asText()).isEqualTo("homelab");
    assertThat(ntfy.get("token").asText()).isEqualTo("s3cret");
    assertThat(ntfy.has("enabled")).isFalse();
    JsonNode matrix = eventually(() -> setting("notify.matrix"), n -> n != null && n.isObject());
    assertThat(matrix.get("low_stock").get("email").asBoolean(true)).isFalse();
    eventually(() -> text(w, "settingsStatus"), s -> s.startsWith("Saved"));
    w.button("settingsSave").requireDisabled();

    // switching it off keeps the fields; Discard puts it back
    reveal(w, "notifyOn.ntfy");
    w.checkBox("notifyOn.ntfy").click();
    assertThat(text(w, "settingsStatus")).contains("1 change not saved");
    w.button("settingsDiscard").click();
    w.checkBox("notifyOn.ntfy").requireSelected();
    w.button("settingsSave").requireDisabled();
    // off and saved: stored with "enabled": false, fields kept
    w.checkBox("notifyOn.ntfy").click();
    w.button("settingsSave").click();
    JsonNode off =
        eventually(
            () -> setting("notify.ntfy"),
            n -> n != null && n.has("enabled") && !n.get("enabled").asBoolean());
    assertThat(off.get("topic").asText()).isEqualTo("homelab");

    // Printers: inline Test print reports in the row; Detect… is there and enabled
    w.list("settingsPages").clickItem("Printers");
    w.button("printerDetect.Desk PDF").requireEnabled();
    w.button("printerTest.Desk PDF").requireEnabled().click();
    assertThat(eventually(() -> text(w, "printerResult.Desk PDF"), s -> s.startsWith("Test label")))
        .startsWith("Test label saved as PDF");
    close(w);
  }

  @Test
  void editorSeesBothPagesReadOnly() {
    DialogFixture w = open(t.editor, "Notifications");
    assertThat(
            GuiActionRunner.execute(() -> get(w, "notify.ntfy.url", JTextField.class).isEnabled()))
        .isFalse();
    assertThat(GuiActionRunner.execute(() -> get(w, "notifyTest.ntfy", JButton.class).isEnabled()))
        .isFalse();
    assertThat(
            GuiActionRunner.execute(
                () -> get(w, "matrix.digest.discord", JCheckBox.class).isEnabled()))
        .isFalse();
    assertThat(
            GuiActionRunner.execute(
                () ->
                    get(w, "show.notify.discord.webhook", javax.swing.JToggleButton.class)
                        .isEnabled()))
        .isFalse();
    w.list("settingsPages").clickItem("Printers");
    w.button("printerDetect.Desk PDF").requireDisabled();
    w.button("printerTest.Desk PDF").requireEnabled(); // printing a test label changes no setting
    w.button("settingsSave").requireDisabled();
    close(w);
  }
}
