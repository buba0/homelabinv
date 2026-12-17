package dev.homelabinv.desktop.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.secrets.FileSecretStore;
import dev.homelabinv.core.testing.TestDb;
import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assertj.swing.core.BasicRobot;
import org.assertj.swing.core.Robot;
import org.assertj.swing.edt.GuiActionRunner;
import org.assertj.swing.finder.WindowFinder;
import org.assertj.swing.fixture.DialogFixture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * RELEASE-PREP 4.3: the setup wizard page by page, on an empty database (create schema, first
 * admin, prefix) and on an existing one (detected as is, external users table, prefix kept).
 * Skipped when there is no display.
 */
class SetupWizardGuiTest {
  static Robot robot;
  @TempDir Path dir;

  @BeforeAll
  static void start() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    TestDb.container();
    robot = BasicRobot.robotWithNewAwtHierarchy();
    robot.settings().delayBetweenEvents(20);
  }

  @AfterAll
  static void stop() {
    if (robot != null) {
      robot.cleanUp();
    }
  }

  /** A failed test must not leave its wizard open for the next one (only wizards are closed). */
  @org.junit.jupiter.api.AfterEach
  void closeWizards() {
    GuiActionRunner.execute(
        () -> {
          for (java.awt.Window win : java.awt.Window.getWindows()) {
            if (win instanceof SetupWizard && win.isDisplayable()) {
              win.dispose();
            }
          }
        });
  }

  AtomicReference<Boolean> open(Path cfg) {
    FileSecretStore store = new FileSecretStore(cfg.resolveSibling("secrets.properties"));
    UnaryOperator<AppConfig> prepare = c -> c.withSecretStore(store);
    AtomicReference<Boolean> result = new AtomicReference<>();
    SwingUtilities.invokeLater(() -> result.set(SetupWizard.show(null, cfg, prepare)));
    return result;
  }

  static DialogFixture wizard() {
    return WindowFinder.findDialog("setupWizard").withTimeout(15_000).using(robot);
  }

  static <T extends Component> T get(DialogFixture w, String name, Class<T> type) {
    return GuiActionRunner.execute(
        () ->
            robot
                .finder()
                .findAll(w.target(), c -> type.isInstance(c) && name.equals(c.getName()))
                .stream()
                .findFirst()
                .map(type::cast)
                .orElseThrow(() -> new AssertionError("no component " + name)));
  }

  static boolean showing(DialogFixture w, String name) {
    return GuiActionRunner.execute(
        () ->
            robot.finder().findAll(w.target(), c -> name.equals(c.getName())).stream()
                .anyMatch(Component::isShowing));
  }

  static void type(DialogFixture w, String name, String text) {
    JTextComponent t = get(w, name, JTextComponent.class);
    GuiActionRunner.execute(() -> t.setText(text));
  }

  static void click(DialogFixture w, String name) {
    AbstractButton b = get(w, name, AbstractButton.class);
    eventually(() -> GuiActionRunner.execute(() -> b.isShowing() && b.isEnabled()), x -> x);
    // doClick, not a mouse click: in the shared test JVM other tests' windows may lie on top
    GuiActionRunner.execute(() -> b.doClick(0));
    robot.waitForIdle();
  }

  static String label(DialogFixture w, String name) {
    JLabel l = get(w, name, JLabel.class);
    return GuiActionRunner.execute(l::getText);
  }

  static <T> T eventually(Supplier<T> s, Predicate<T> ok) {
    long end = System.nanoTime() + Duration.ofSeconds(30).toNanos();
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

  static void connection(DialogFixture w, String db, boolean withMigrate) {
    var c = TestDb.container();
    type(w, "setup.db.host", c.getHost());
    type(w, "setup.db.port", String.valueOf(c.getMappedPort(3306)));
    type(w, "setup.db.name", db);
    type(w, "setup.db.user", "homelabinv_app");
    type(w, "setup.db.password", "app-pw");
    @SuppressWarnings("unchecked")
    JComboBox<String> tls = get(w, "setup.db.tls", JComboBox.class);
    GuiActionRunner.execute(() -> tls.setSelectedItem("required"));
    if (withMigrate) {
      type(w, "setup.db.migrate_user", "root");
      type(w, "setup.db.migrate_password", c.getPassword());
    }
    click(w, "setup.db.test");
  }

  @Test
  void emptyDatabaseToFirstAdmin() throws Exception {
    TestDb.root("CREATE DATABASE hl_wiz_new");
    Path cfg = dir.resolve("new/config.toml");
    AtomicReference<Boolean> result = open(cfg);
    DialogFixture w = wizard();

    // 1 language
    @SuppressWarnings("unchecked")
    JComboBox<String> lang = get(w, "setup.language", JComboBox.class);
    GuiActionRunner.execute(() -> lang.setSelectedItem("en"));
    click(w, "setup.next");

    // 2 database: test, create schema, next
    assertThat(
            GuiActionRunner.execute(() -> get(w, "setup.next", AbstractButton.class).isEnabled()))
        .isFalse();
    connection(w, "hl_wiz_new", true);
    assertThat(eventually(() -> label(w, "setup.db.status"), s -> s.contains("empty")))
        .contains("empty");
    click(w, "setup.db.schema");
    assertThat(eventually(() -> label(w, "setup.db.status"), s -> s.contains("Schema ready")))
        .contains("Schema ready");
    click(w, "setup.next");

    // 3 logins: built-in, first admin
    assertThat(
            GuiActionRunner.execute(
                () -> get(w, "setup.logins.builtin", AbstractButton.class).isSelected()))
        .isTrue();
    type(w, "setup.admin.user", "alice");
    type(w, "setup.admin.password", "alice-password");
    type(w, "setup.admin.repeat", "alice-passwordX");
    click(w, "setup.next");
    assertThat(label(w, "setup.logins.status")).contains("differ");
    type(w, "setup.admin.repeat", "alice-password");
    click(w, "setup.next");

    // 4 labels: INV by default for a new database
    assertThat(
            GuiActionRunner.execute(
                () -> get(w, "setup.labels.prefix", JTextComponent.class).getText()))
        .isEqualTo("INV");
    type(w, "setup.labels.prefix", "LAB");
    click(w, "setup.next");

    // 5 updates: off
    click(w, "setup.updates.enabled");
    click(w, "setup.next");

    // 6 summary, finish
    String summary =
        GuiActionRunner.execute(() -> get(w, "setup.summary", JTextComponent.class).getText());
    assertThat(summary)
        .contains("alice")
        .contains("LAB")
        .contains("hl_wiz_new")
        .contains("secrets.properties");
    click(w, "setup.next");
    assertThat(eventually(result::get, r -> r != null)).isTrue();

    String text = Files.readString(cfg);
    assertThat(text)
        .contains("name = \"hl_wiz_new\"")
        .contains("mode = \"builtin\"")
        .contains("language = \"en\"")
        .contains("enabled = false")
        .doesNotContain("app-pw");
    assertThat(Files.readString(cfg.resolveSibling("secrets.properties"))).contains("app-pw");
    try (var t =
        dev.homelabinv.core.db.Database.open(
            TestDb.config("hl_wiz_new", "homelabinv_app", "app-pw"),
            dev.homelabinv.core.config.PoolPurpose.CLI)) {
      String prefix =
          t.jdbi()
              .withHandle(
                  h ->
                      h.createQuery(
                              "SELECT value->>'$' FROM settings WHERE setting_key = 'tag.prefix'")
                          .mapTo(String.class)
                          .one());
      assertThat(prefix).isEqualTo("LAB");
      Integer admins =
          t.jdbi()
              .withHandle(
                  h ->
                      h.createQuery(
                              "SELECT COUNT(*) FROM app_users a JOIN local_users l"
                                  + " ON l.id = a.auth_user_id WHERE a.auth_source = 'builtin'"
                                  + " AND a.role = 'admin' AND l.username = 'alice'")
                          .mapTo(Integer.class)
                          .one());
      assertThat(admins).isEqualTo(1);
    }
  }

  @Test
  void existingDatabaseIsKeptWithItsUsersTable() throws Exception {
    try (TestDb t = TestDb.fresh("wizold")) {
      Path cfg = dir.resolve("old/config.toml");
      AtomicReference<Boolean> result = open(cfg);
      DialogFixture w = wizard();
      click(w, "setup.next"); // language: system
      connection(w, t.name, false);
      assertThat(eventually(() -> label(w, "setup.db.status"), s -> s.contains("schema")))
          .containsIgnoringCase("schema");
      click(w, "setup.next");

      // the database's users are linked to an external table: preselected and prefilled from
      // the database's own old settings
      assertThat(
              GuiActionRunner.execute(
                  () -> get(w, "setup.logins.external", AbstractButton.class).isSelected()))
          .isTrue();
      assertThat(
              GuiActionRunner.execute(() -> get(w, "setup.ext.db", JTextComponent.class).getText()))
          .isEqualTo("auth");
      click(w, "setup.next");
      assertThat(label(w, "setup.logins.status")).isNotBlank();
      type(w, "setup.ext.test_user", "admin");
      type(w, "setup.ext.test_password", "admin-pw");
      click(w, "setup.ext.test");
      assertThat(eventually(() -> label(w, "setup.logins.status"), s -> s.contains("works")))
          .contains("Login works");
      click(w, "setup.next");

      // labels: the existing prefix is kept, no field
      assertThat(showing(w, "setup.labels.prefix")).isFalse();
      click(w, "setup.next");
      click(w, "setup.next");
      click(w, "setup.next"); // finish
      assertThat(eventually(result::get, r -> r != null)).isTrue();
      assertThat(Files.readString(cfg))
          .contains("mode = \"external-table\"")
          .contains("db = \"auth\"")
          .contains("table = \"users\"")
          .contains("col_username = \"username\"");
      // nothing in the database changed
      assertThat(t.count("SELECT COUNT(*) FROM app_users")).isEqualTo(3);
      assertThat(t.count("SELECT COUNT(*) FROM printers")).isEqualTo(3);
    }
  }
}
