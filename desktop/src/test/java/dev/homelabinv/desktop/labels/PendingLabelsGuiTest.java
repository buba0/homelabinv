package dev.homelabinv.desktop.labels;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.BatchRequest;
import dev.homelabinv.core.service.LabelPoolService.State;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.actions.AppUndoStack;
import dev.homelabinv.desktop.dialogs.ItemFormDialog;
import dev.homelabinv.desktop.ui.Toast;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.AbstractButton;
import javax.swing.JFrame;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assertj.swing.core.BasicRobot;
import org.assertj.swing.core.Robot;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * PENDING-LABELS.md 10.2 UI: the Fill window keyboard flow (5.5), Fill &amp; Next, Undo after a
 * fill, the DYMO one-by-one window (Next disabled until printed, Esc leaves the rest reserved), the
 * Print New Labels summary and the Pending Labels screen's list and filters.
 */
class PendingLabelsGuiTest {
  static TestDb t;
  static Robot robot;
  static LabelPoolService pool;
  static Location shelf;
  static Category tool;

  final java.util.Set<Window> before =
      java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

  @BeforeAll
  static void start() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    t = TestDb.fresh("pendinggui");
    pool = new LabelPoolService(t.db);
    Location home =
        new LocationService(t.db)
            .create(
                t.editor,
                new LocationInput(
                    "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    Location room =
        new LocationService(t.db)
            .create(
                t.editor,
                new LocationInput(
                    "Store", null, LocationType.ROOM, home.id(), null, null, null, false, null));
    shelf =
        new LocationService(t.db)
            .create(
                t.editor,
                new LocationInput(
                    "Shelf 9",
                    "SHNINE",
                    LocationType.SHELF,
                    room.id(),
                    null,
                    null,
                    null,
                    false,
                    null));
    tool =
        new CategoryService(t.db)
            .list().stream().filter(c -> c.name().equals("Tool")).findFirst().orElseThrow();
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

  @BeforeEach
  void remember() {
    before.addAll(java.util.Arrays.asList(edt(Window::getWindows)));
  }

  @AfterEach
  void close() {
    // disposing another test's MainFrame would end the JVM: only our own windows go
    GuiActionRunner.execute(
        () -> {
          for (Window w : Window.getWindows()) {
            if (!before.contains(w) && !(w instanceof dev.homelabinv.desktop.frame.MainFrame)) {
              w.dispose();
            }
          }
          return null;
        });
    FillWindow.OPEN.clear();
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

  /** A batch marked as printed, with a draft of Tool on Shelf 9. */
  static List<String> pendingBatch(int n) {
    LabelDraft d =
        LabelDraft.empty()
            .with(LabelDraft.CATEGORY, tool.id())
            .with(LabelDraft.LOCATION, shelf.id());
    return pool.reserve(t.editor, new BatchRequest(n, "HL", 1, null, null, d, "gui", true)).codes();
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

  static Window titled(String title) throws InterruptedException {
    return window(w -> w instanceof java.awt.Dialog d && title.equals(d.getTitle()));
  }

  static JFrame owner() {
    return edt(
        () -> {
          JFrame f = new JFrame("pending owner");
          f.setSize(800, 600);
          f.setVisible(true);
          return f;
        });
  }

  static String number(String code) {
    return code.substring(code.indexOf('-') + 1).replaceFirst("^0+", "");
  }

  static void ctrl(int key, boolean shift) {
    robot.pressKey(KeyEvent.VK_CONTROL);
    if (shift) {
      robot.pressKey(KeyEvent.VK_SHIFT);
    }
    robot.pressAndReleaseKey(key);
    if (shift) {
      robot.releaseKey(KeyEvent.VK_SHIFT);
    }
    robot.releaseKey(KeyEvent.VK_CONTROL);
    robot.waitForIdle();
  }

  // ---------------------------------------------------------------- 5.5 keyboard flow

  @Test
  void keyboardOnlyFillFromTheFillLabelBox() throws Exception {
    String code = pendingBatch(1).get(0);
    // auto-print on, with a default printer: a fill must still not print (the label is printed)
    java.nio.file.Path out = java.nio.file.Files.createTempFile("pending-autoprint", ".zpl");
    java.nio.file.Files.delete(out);
    new PrintService(t.db)
        .savePrinter(
            t.admin,
            new Printer(
                null,
                "Auto Zebra",
                "zpl",
                "file:" + out,
                null,
                "40x25",
                203,
                "",
                true,
                Map.of(),
                0));
    t.db.useTransaction(
        h ->
            dev.homelabinv.core.service.SettingsService.put(
                h,
                t.admin,
                "labels.auto_print",
                com.fasterxml.jackson.databind.node.BooleanNode.TRUE));
    JFrame f = owner();
    SwingUtilities.invokeLater(() -> FillLabelBox.open(f, ctx(t.editor)));
    Window box = titled("Fill Label");
    assertThat(box).isNotNull();
    robot.waitForIdle();
    robot.enterText(number(code)); // just the number: 612
    robot.pressAndReleaseKey(KeyEvent.VK_ENTER);
    Window fill = titled("Fill " + code);
    assertThat(fill).isNotNull();
    ItemFormDialog form = (ItemFormDialog) fill;
    assertThat(edt(() -> find(fill, "fillCode", javax.swing.JLabel.class).getText()))
        .isEqualTo(code);
    assertThat(edt(() -> find(fill, "fillOrigin", javax.swing.JLabel.class).getText()))
        .startsWith("From a pending label · printed ");
    // the draft gave category and location: the cursor waits in the first empty required field
    Component focused =
        eventually(
            () ->
                edt(
                    () ->
                        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
                            .getFocusOwner()),
            c -> c != null && "name".equals(c.getName()));
    assertThat(focused == null ? null : focused.getName())
        .as(
            "focus owner %s in %s; form focused=%s",
            focused,
            focused == null ? null : SwingUtilities.getWindowAncestor(focused),
            edt(form::isFocused))
        .isEqualTo("name");
    assertThat(edt(() -> form.firstEmpty().getName())).isEqualTo("name");
    robot.enterText("Keyboard drill");
    ctrl(KeyEvent.VK_S, false);
    assertThat(eventually(() -> pool.find(code).orElseThrow().state(), s -> s == State.FILLED))
        .isEqualTo(State.FILLED);
    assertThat(pool.find(code).orElseThrow().filledItemName()).isEqualTo("Keyboard drill");
    assertThat(eventually(Toast::last, x -> x != null && x.startsWith(code)))
        .isEqualTo(code + " is now Keyboard drill");
    assertThat(eventually(() -> edt(fill::isDisplayable), d -> !d)).isFalse();
    Thread.sleep(1500);
    assertThat(java.nio.file.Files.exists(out)).isFalse();
    t.db.useTransaction(
        h ->
            dev.homelabinv.core.service.SettingsService.put(
                h,
                t.admin,
                "labels.auto_print",
                com.fasterxml.jackson.databind.node.BooleanNode.FALSE));
    // never auto-printed: the label is printed already (no print history on the item)
    assertThat(
            t.count(
                "SELECT COUNT(*) FROM history_events WHERE action = 'print' AND entity_id ="
                    + " (SELECT claimed_item_id FROM tag_pool WHERE asset_tag = '"
                    + code
                    + "')"))
        .isZero();
  }

  // ---------------------------------------------------------------- 5.2 Fill & Next, 7.5 undo

  @Test
  void fillAndNextKeepsCategoryAndLocationThenUndoGivesTheLabelBack() throws Exception {
    List<String> codes = pendingBatch(2);
    String a = codes.get(0);
    String b = codes.get(1);
    JFrame f = owner();
    edt(
        () -> {
          FillWindow.open(f, ctx(t.editor), a);
          return null;
        });
    Window fill = titled("Fill " + a);
    ItemFormDialog form = (ItemFormDialog) fill;
    GuiActionRunner.execute(
        () -> {
          JTextField n = find(fill, "name", JTextField.class);
          n.setText("Drill A");
          n.requestFocusInWindow();
          return null;
        });
    robot.waitForIdle();
    ctrl(KeyEvent.VK_ENTER, true); // Mod+Shift+Enter: Fill & Next
    assertThat(eventually(() -> pool.find(a).orElseThrow().state(), s -> s == State.FILLED))
        .isEqualTo(State.FILLED);
    assertThat(
            eventually(
                () -> edt(() -> find(fill, "fillNextRow", javax.swing.JPanel.class).isVisible()),
                v -> v))
        .isTrue();
    assertThat(edt(() -> find(fill, "name", JTextField.class).getText())).isEmpty();
    // waiting for the next label: Mod+S does nothing, Fill stays disabled, no error dialog
    int windows =
        edt(
            () ->
                (int)
                    java.util.Arrays.stream(Window.getWindows()).filter(Window::isShowing).count());
    GuiActionRunner.execute(
        () -> {
          form.toFront();
          return null;
        });
    ctrl(KeyEvent.VK_S, false);
    Thread.sleep(500);
    assertThat(edt(() -> find(fill, "saveButton", AbstractButton.class).isEnabled())).isFalse();
    assertThat(
            edt(
                () ->
                    (int)
                        java.util.Arrays.stream(Window.getWindows())
                            .filter(Window::isShowing)
                            .count()))
        .isEqualTo(windows);
    assertThat(edt(() -> form.category().name())).isEqualTo("Tool"); // kept
    GuiActionRunner.execute(
        () -> {
          JTextField next = find(fill, "fillNextCode", JTextField.class);
          next.setText(number(b));
          next.postActionEvent();
          return null;
        });
    assertThat(eventually(() -> edt(form::getTitle), s -> s.equals("Fill " + b)))
        .isEqualTo("Fill " + b);
    GuiActionRunner.execute(
        () -> {
          find(fill, "name", JTextField.class).setText("Drill B");
          form.submit();
          return null;
        });
    assertThat(eventually(() -> pool.find(b).orElseThrow().state(), s -> s == State.FILLED))
        .isEqualTo(State.FILLED);
    assertThat(pool.find(b).orElseThrow().filledItemName()).isEqualTo("Drill B");

    // Edit → Undo: the last action is "Fill B"; undo gives the label back with its draft
    AppUndoStack.Entry e =
        eventually(AppUndoStack.SESSION::peekUndo, x -> x != null && x.name().equals("Fill " + b));
    assertThat(e.name()).isEqualTo("Fill " + b);
    assertThat(AppUndoStack.SESSION.undoName()).isEqualTo("Undo Fill " + b);
    edt(
        () -> {
          FillWindow.undo(f, ctx(t.editor), b, e);
          return null;
        });
    assertThat(eventually(() -> pool.find(b).orElseThrow().state(), s -> s == State.PENDING))
        .isEqualTo(State.PENDING);
    LabelDraft back = pool.find(b).orElseThrow().draft();
    assertThat(back.text(LabelDraft.NAME)).isEqualTo("Drill B");
    assertThat(back.id(LabelDraft.LOCATION)).isEqualTo(shelf.id());
    assertThat(eventually(Toast::last, x -> x.startsWith("Fill of " + b))).contains("undone");

    // Edit → Redo / Undo run the entry's steps off the EDT; each tells the screens and the
    // sidebar badge at once (FillWindow.CHANGED → MainFrame.refreshBadges), not on the 60 s timer
    java.util.concurrent.atomic.AtomicInteger told =
        new java.util.concurrent.atomic.AtomicInteger();
    Runnable listener = told::incrementAndGet;
    FillWindow.CHANGED.add(listener);
    try {
      e.redo().run();
      assertThat(pool.find(b).orElseThrow().state()).isEqualTo(State.FILLED);
      assertThat(eventually(told::get, n -> n >= 1)).isEqualTo(1);
      e.undo().run();
      assertThat(pool.find(b).orElseThrow().state()).isEqualTo(State.PENDING);
      assertThat(eventually(told::get, n -> n >= 2)).isEqualTo(2);
    } finally {
      FillWindow.CHANGED.remove(listener);
    }
  }

  // ---------------------------------------------------------------- 3.6 DYMO one by one

  @Test
  void dymoNextWaitsForPrintedAndEscLeavesTheRestReserved() throws Exception {
    PrintService ps = new PrintService(t.db);
    Printer dymo =
        ps.savePrinter(
            t.admin,
            new Printer(
                null,
                "DYMO LabelManager 280",
                "dymo_lm",
                "file:/dev/null",
                null,
                "d1_12",
                180,
                "",
                false,
                Map.of(),
                0));
    LabelTemplate tpl =
        PendingSettings.blankTemplates(ps.templates(), dymo).stream().findFirst().orElseThrow();
    List<String> codes =
        pool.reserve(
                t.editor, new BatchRequest(3, "HL", 1, dymo.id(), tpl.id(), null, "dymo", false))
            .codes();
    assertThat(BatchPrinter.oneByOne(dymo, 3, 1)).isTrue();
    Semaphore printer = new Semaphore(0);
    List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
    OneByOneWindow.Sender stub =
        c -> {
          sent.add(c);
          printer.acquire(); // "the job reports printed" when the test says so
          return false;
        };
    JFrame f = owner();
    OneByOneWindow w =
        edt(() -> OneByOneWindow.start(f, ctx(t.editor), dymo, tpl, codes, 1, stub, () -> {}));
    assertThat(w).isNotNull();
    assertThat(eventually(() -> sent.size(), n -> n == 1)).isEqualTo(1); // label 1 at once
    assertThat(edt(() -> find(w, "oboNext", AbstractButton.class).isEnabled())).isFalse();
    Thread.sleep(300);
    assertThat(edt(() -> find(w, "oboNext", AbstractButton.class).isEnabled())).isFalse();
    assertThat(sent).hasSize(1); // nothing more is sent before Next
    // one session per DYMO
    assertThat(OneByOneWindow.SESSIONS.get(dymo.id().toString()).index()).isEqualTo(1);
    printer.release();
    assertThat(
            eventually(
                () -> edt(() -> find(w, "oboNext", AbstractButton.class).isEnabled()), v -> v))
        .isTrue();
    assertThat(pool.find(codes.get(0)).orElseThrow().state()).isEqualTo(State.PENDING);
    assertThat(edt(() -> find(w, "oboStatus", javax.swing.JLabel.class).getText()))
        .contains("Cut it off, then press Next");
    GuiActionRunner.execute(
        () -> {
          find(w, "oboNext", AbstractButton.class).doClick();
          return null;
        });
    assertThat(eventually(() -> sent.size(), n -> n == 2)).isEqualTo(2);
    assertThat(edt(() -> find(w, "oboNext", AbstractButton.class).isEnabled())).isFalse();
    printer.release();
    assertThat(
            eventually(
                () -> edt(() -> find(w, "oboNext", AbstractButton.class).isEnabled()), v -> v))
        .isTrue();
    // Esc stops: label 3 stays reserved, the session ends
    // Esc must go to this window: a click activates it (openbox ignores toFront/requestFocus
    // from a window that isn't active, so they alone left the key with another window)
    robot.click(edt(() -> find(w, "oboStatus", javax.swing.JLabel.class)));
    assertThat(eventually(() -> edt(w::isFocused), focused -> focused)).isTrue();
    robot.waitForIdle();
    robot.pressAndReleaseKey(KeyEvent.VK_ESCAPE);
    assertThat(eventually(() -> edt(w::isDisplayable), d -> !d)).isFalse();
    assertThat(sent).hasSize(2);
    assertThat(pool.find(codes.get(1)).orElseThrow().state()).isEqualTo(State.PENDING);
    assertThat(pool.find(codes.get(2)).orElseThrow().state()).isEqualTo(State.RESERVED);
    assertThat(OneByOneWindow.SESSIONS).doesNotContainKey(dymo.id().toString());
  }

  // ---------------------------------------------------------------- 3.2 summary

  @Test
  void printNewLabelsShowsTheExactRange() throws Exception {
    JFrame f = owner();
    SwingUtilities.invokeLater(() -> PrintNewLabelsDialog.open(f, ctx(t.editor)));
    Window d = titled("Print New Labels");
    String s =
        eventually(
            () -> edt(() -> find(d, "plSummary", javax.swing.JLabel.class).getText()),
            x -> x.startsWith("Reserves "));
    LabelPoolService.Reserved want =
        pool.preview(t.editor, new BatchRequest(50, "HL", 1, null, null, null, null, true));
    assertThat(s)
        .isEqualTo(
            "Reserves 50 numbers: "
                + want.codes().get(0)
                + " to "
                + want.codes().get(49)
                + (want.skipped() == 0
                    ? ""
                    : " (" + want.skipped() + " skipped because already in use)"));
    // copies above 1 warn; nothing was reserved by looking
    GuiActionRunner.execute(
        () -> {
          find(d, "plCopies", javax.swing.JSpinner.class).setValue(2);
          return null;
        });
    assertThat(edt(() -> find(d, "plCopiesWarning", javax.swing.JLabel.class).getText()))
        .startsWith("Each code will exist on 2 stickers");
    assertThat(pool.find(want.codes().get(0))).isEmpty();
  }

  // ---------------------------------------------------------------- 4.2 screen

  @Test
  void screenListsWaitingLabelsAndFilters() throws Exception {
    List<String> waiting = pendingBatch(2);
    List<String> notPrinted =
        pool.reserve(t.editor, new BatchRequest(1, "HL", 1, null, null, null, "np", false)).codes();
    PendingLabelsScreen s = edt(() -> new PendingLabelsScreen(ctx(t.editor), null));
    JFrame f =
        edt(
            () -> {
              JFrame x = new JFrame("pending screen");
              x.setContentPane(s.component());
              x.setSize(1200, 700);
              x.setVisible(true);
              s.open(null);
              return x;
            });
    assertThat(f).isNotNull();
    assertThat(eventually(() -> edt(s::shownCodes), c -> c.containsAll(waiting)))
        .containsAll(waiting)
        .doesNotContain(notPrinted.get(0));
    // the not-printed batch shows its bar
    assertThat(
            edt(
                () ->
                    find(s.component() instanceof Container c ? c : null, "plBars", Container.class)
                        .isVisible()))
        .isTrue();
    // FILTERS.md 7.1: the old toggle chips are the filter bar's quick chips
    s.filterBar().loadQuick();
    AbstractButton np =
        eventually(
            () ->
                edt(
                    () ->
                        find((Container) s.component(), "quick:not_printed", AbstractButton.class)),
            java.util.Objects::nonNull);
    int n = edt(s::shown);
    GuiActionRunner.execute(
        () -> {
          np.doClick();
          return null;
        });
    assertThat(eventually(() -> edt(s::shownCodes), c -> c.contains(notPrinted.get(0))))
        .contains(notPrinted.get(0))
        .doesNotContainAnyElementsOf(waiting);
    assertThat(edt(s::shown)).isGreaterThan(n);
    assertThat(edt(() -> s.filterBar().chipLabels())).containsExactly("Not printed: yes");
    // type a filter: just the number of a code
    GuiActionRunner.execute(
        () -> {
          s.filterBar().clearAll();
          s.filterBar().typeAndCommit(number(waiting.get(1)));
          return null;
        });
    assertThat(eventually(() -> edt(s::shownCodes), c -> c.size() == 1))
        .containsExactly(waiting.get(1));
    // Show Batch: waiting and not printed labels of that batch
    UUID batch = pool.find(notPrinted.get(0)).orElseThrow().batchId();
    GuiActionRunner.execute(
        () -> {
          s.showBatch(batch);
          return null;
        });
    assertThat(eventually(() -> edt(s::shownCodes), c -> c.equals(notPrinted)))
        .containsExactlyElementsOf(notPrinted);
    // Clear filters: back to Waiting to be filled only
    GuiActionRunner.execute(
        () -> {
          find((Container) s.component(), "clearFilters", AbstractButton.class).doClick();
          return null;
        });
    assertThat(
            eventually(
                () -> edt(s::shownCodes),
                c -> c.containsAll(waiting) && !c.contains(notPrinted.get(0))))
        .containsAll(waiting);
  }
}
