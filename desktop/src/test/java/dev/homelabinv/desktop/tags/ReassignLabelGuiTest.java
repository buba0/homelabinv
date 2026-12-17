package dev.homelabinv.desktop.tags;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.AppContext;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.AbstractButton;
import javax.swing.JCheckBox;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * LABEL-REASSIGN.md 10.2 GUI: the steps unlock in order, the sold-item warning blocks Reassign
 * until ticked, the summary is the plan's, and a full move through the window changes the codes.
 * Also Swap Labels and Code History.
 */
class ReassignLabelGuiTest {
  static TestDb t;
  static ItemService items;
  static TagService tags;
  static Location home;

  /** Windows that existed before the test (other GUI tests' main windows): never disposed. */
  final java.util.Set<Window> before =
      java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

  @BeforeAll
  static void start() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    t = TestDb.fresh("reassigngui");
    items = new ItemService(t.db);
    tags = new TagService(t.db);
    home =
        new LocationService(t.db)
            .create(
                t.editor,
                new LocationInput(
                    "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
  }

  @AfterAll
  static void stop() {
    if (t != null) {
      t.close();
    }
  }

  @org.junit.jupiter.api.BeforeEach
  void remember() {
    before.addAll(java.util.Arrays.asList(edt(Window::getWindows)));
  }

  @AfterEach
  void close() {
    // disposing another test's MainFrame would end the JVM (it exits when closed)
    GuiActionRunner.execute(
        () -> {
          for (Window w : Window.getWindows()) {
            if (!before.contains(w) && !(w instanceof javax.swing.JFrame)) {
              w.dispose();
            }
          }
          return null;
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

  static Item item(String name) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Tool");
    f.put("location_id", home.id());
    return items.create(t.editor, f, Map.of(), List.of());
  }

  static void setStatus(Item i, Status s) {
    t.db.useTransaction(
        h ->
            h.createUpdate("UPDATE items SET status = :s, version = version + 1 WHERE id = :i")
                .bind("s", s.db())
                .bind("i", i.id())
                .execute());
  }

  static Item reload(Item i) {
    return t.db
        .jdbi()
        .withHandle(h -> new dev.homelabinv.core.repo.ItemDao(h).findAnyById(i.id()).orElseThrow());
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

  static <T> T edt(Supplier<T> s) {
    return GuiActionRunner.execute(s::get);
  }

  static void click(Window w, String name) {
    GuiActionRunner.execute(
        () -> {
          find(w, name, AbstractButton.class).doClick();
          return null;
        });
  }

  static boolean enabled(Window w, String name) {
    return edt(
        () -> {
          AbstractButton b = find(w, name, AbstractButton.class);
          return b != null && b.isEnabled();
        });
  }

  static String summary(Window w) {
    return edt(() -> find(w, "reassignSummary", JTextArea.class).getText());
  }

  ReassignLabelWindow open(Actor a, String code, Item to) {
    return edt(() -> ReassignLabelWindow.show(null, ctx(a), code, to, () -> {}));
  }

  @Test
  void stepsUnlockInOrder() throws Exception {
    Item a = item("Mouse A1");
    Item b = item("Mouse B1");
    ReassignLabelWindow w = open(t.editor, null, null);
    Thread.sleep(400);
    assertThat(edt(() -> w.stepEnabled(2))).isFalse();
    assertThat(edt(() -> w.stepEnabled(3))).isFalse();
    assertThat(enabled(w, "reassignButton")).isFalse();
    GuiActionRunner.execute(
        () -> {
          JTextField f = find(w, "reassignCode", JTextField.class);
          f.setText(a.assetTag());
          f.postActionEvent();
          return null;
        });
    assertThat(eventually(() -> edt(() -> w.stepEnabled(2)), x -> x)).isTrue();
    assertThat(edt(() -> w.stepEnabled(3))).isFalse();
    assertThat(edt(() -> find(w, "reassignBlocked", javax.swing.JLabel.class).getText()))
        .isEqualTo("Choose who gets this label.");
    assertThat(edt(() -> find(w, "labelCard", javax.swing.JLabel.class).getText()))
        .contains("Mouse A1")
        .contains("Label print not recorded");
    // the picker's value: step 3 unlocks, Reassign enables
    GuiActionRunner.execute(
        () -> {
          w.setTarget(b);
          return null;
        });
    assertThat(eventually(() -> edt(() -> w.stepEnabled(3)), x -> x)).isTrue();
    assertThat(eventually(() -> enabled(w, "reassignButton"), x -> x)).isTrue();
  }

  @Test
  void aLocationCodeIsRefusedAtStepOne() throws Exception {
    ReassignLabelWindow w = open(t.editor, "HOME", null);
    String msg =
        eventually(
            () ->
                edt(
                    () -> {
                      var m = find(w, "labelRefusal", javax.swing.JPanel.class);
                      return m.isVisible() ? "shown" : "";
                    }),
            s -> !s.isEmpty());
    assertThat(msg).isEqualTo("shown");
    assertThat(edt(() -> w.stepEnabled(2))).isFalse();
  }

  @Test
  void soldItemWarningBlocksReassignUntilTicked() throws Exception {
    Item a = item("Mouse A2");
    Item b = item("Mouse B2");
    setStatus(a, Status.SOLD);
    ReassignLabelWindow w = open(t.editor, a.assetTag(), reload(b));
    assertThat(
            eventually(() -> edt(() -> find(w, "understand", JCheckBox.class).isVisible()), x -> x))
        .isTrue();
    assertThat(enabled(w, "reassignButton")).isFalse();
    assertThat(edt(() -> find(w, "reassignBlocked", javax.swing.JLabel.class).getText()))
        .contains("I understand");
    click(w, "understand");
    assertThat(eventually(() -> enabled(w, "reassignButton"), x -> x)).isTrue();
    // the sold owner gets a new code without a choice
    assertThat(edt(() -> find(w, "ownerNewCode", AbstractButton.class).isVisible())).isFalse();
    assertThat(edt(() -> find(w, "ownerLine", javax.swing.JLabel.class).getText()))
        .contains("will get a new code");
  }

  @Test
  void summaryMatchesThePlan() throws Exception {
    Item a = item("Mouse A3");
    Item b = item("Mouse B3");
    ReassignLabelWindow w = open(t.editor, a.assetTag(), b);
    String expected = tags.plan(t.editor, ReassignRequest.move(a.assetTag(), b.id())).summary();
    assertThat(eventually(() -> summary(w), s -> s.equals(expected))).isEqualTo(expected);
    // choosing "keep as a blank tag" re-plans
    click(w, "fatePool");
    String pooled =
        tags.plan(
                t.editor,
                ReassignRequest.move(a.assetTag(), b.id())
                    .withFate(ReassignRequest.OldCodeFate.POOL))
            .summary();
    assertThat(pooled).isNotEqualTo(expected);
    assertThat(eventually(() -> summary(w), s -> s.equals(pooled))).isEqualTo(pooled);
  }

  @Test
  void aFullMoveChangesTheCodes() throws Exception {
    Item a = item("Mouse A4");
    Item b = item("Mouse B4");
    String code = a.assetTag();
    ReassignLabelWindow w = open(t.editor, code, b);
    assertThat(eventually(() -> enabled(w, "reassignButton"), x -> x)).isTrue();
    GuiActionRunner.execute(
        () -> {
          for (int i = 0; ; i++) {
            JCheckBox cb = find(w, "print." + i, JCheckBox.class);
            if (cb == null) {
              break;
            }
            cb.setSelected(false);
          }
          return null;
        });
    click(w, "reassignButton");
    assertThat(eventually(() -> reload(b).assetTag(), c -> c.equals(code))).isEqualTo(code);
    assertThat(reload(a).assetTag()).isNotEqualTo(code);
    assertThat(eventually(() -> edt(() -> find(w, "todoPanel", Container.class) != null), x -> x))
        .isTrue();
    assertThat(dev.homelabinv.desktop.ui.Toast.last()).isEqualTo(code + " now belongs to Mouse B4");
    Thread.sleep(1000);
    assertThat(showing("Print labels")).as("unticked prints don't open the print dialog").isEmpty();
    assertThat(dev.homelabinv.desktop.actions.AppUndoStack.SESSION.undoName())
        .isEqualTo("Undo Reassign Label");
    // Reassign another clears the window
    click(w, "reassignAnother");
    assertThat(eventually(() -> edt(() -> w.stepEnabled(2)), x -> !x)).isFalse();
  }

  @Test
  void swapLabelsSwapsTwoActiveItems() throws Exception {
    Item a = item("Mouse A5");
    Item b = item("Mouse B5");
    String ca = a.assetTag();
    String cb = b.assetTag();
    SwapLabelsDialog d = edt(() -> SwapLabelsDialog.show(null, ctx(t.editor), () -> {}, null));
    GuiActionRunner.execute(
        () -> {
          find(d, "swapCode1", JTextField.class).setText(ca);
          JTextField f = find(d, "swapCode2", JTextField.class);
          f.setText(cb);
          f.postActionEvent();
          return null;
        });
    assertThat(eventually(() -> enabled(d, "swapButton"), x -> x)).isTrue();
    assertThat(edt(() -> find(d, "stickersInPlace", AbstractButton.class).isSelected())).isTrue();
    assertThat(edt(() -> find(d, "swapSummary", JTextArea.class).getText()))
        .isEqualTo(tags.plan(t.editor, ReassignRequest.swap(ca, b.id(), true)).summary());
    GuiActionRunner.execute(
        () -> {
          for (int i = 0; ; i++) {
            JCheckBox cbx = find(d, "swapPrint." + i, JCheckBox.class);
            if (cbx == null) {
              break;
            }
            cbx.setSelected(false);
          }
          return null;
        });
    click(d, "swapButton");
    assertThat(eventually(() -> reload(a).assetTag(), c -> c.equals(cb))).isEqualTo(cb);
    assertThat(reload(b).assetTag()).isEqualTo(ca);
  }

  @Test
  void swapRefusesASoldOwnerAndPointsToReassign() throws Exception {
    Item a = item("Mouse A6");
    Item b = item("Mouse B6");
    setStatus(b, Status.SOLD);
    boolean[] reassignOpened = {false};
    SwapLabelsDialog d =
        edt(
            () ->
                SwapLabelsDialog.show(
                    null, ctx(t.editor), () -> {}, () -> reassignOpened[0] = true));
    GuiActionRunner.execute(
        () -> {
          find(d, "swapCode1", JTextField.class).setText(a.assetTag());
          JTextField f = find(d, "swapCode2", JTextField.class);
          f.setText(b.assetTag());
          f.postActionEvent();
          return null;
        });
    assertThat(
            eventually(
                () -> edt(() -> find(d, "toReassign", AbstractButton.class).isVisible()), x -> x))
        .isTrue();
    assertThat(enabled(d, "swapButton")).isFalse();
    click(d, "toReassign");
    assertThat(reassignOpened[0]).isTrue();
  }

  @Test
  void codeHistoryShowsTheMoveWithUndo() throws Exception {
    Item a = item("Mouse A7");
    Item b = item("Mouse B7");
    String code = a.assetTag();
    tags.reassign(t.editor, ReassignRequest.move(code, b.id()).withReason("wrong mouse"));
    CodeHistoryWindow w =
        edt(() -> CodeHistoryWindow.show(null, ctx(t.editor), code, () -> {}, id -> {}));
    List<String> lines = eventually(() -> edt(w::lines), l -> l.size() >= 2);
    assertThat(lines).hasSize(2);
    assertThat(lines.get(0)).contains("Created on Mouse A7");
    assertThat(lines.get(1))
        .contains("Moved to Mouse B7")
        .contains("\"wrong mouse\"")
        .contains("Mouse A7 got ")
        .contains("Mouse B7's old " + b.assetTag() + " retired");
    assertThat(enabled(w, "undoReassignment")).isTrue();
    click(w, "undoReassignment");
    assertThat(eventually(() -> reload(a).assetTag(), c -> c.equals(code))).isEqualTo(code);
    assertThat(eventually(() -> edt(w::lines), l -> l.stream().anyMatch(x -> x.contains("undone"))))
        .anyMatch(x -> x.contains("undone"));
    // a viewer sees the history but no Undo
    CodeHistoryWindow v =
        edt(() -> CodeHistoryWindow.show(null, ctx(t.viewer), code, () -> {}, id -> {}));
    eventually(() -> edt(v::lines), l -> !l.isEmpty());
    assertThat(enabled(v, "undoReassignment")).isFalse();
  }

  static java.util.Optional<Window> labelPrompt() {
    return edt(
        () ->
            java.util.Arrays.stream(Window.getWindows())
                .filter(w -> w.isShowing() && "labelPrompt".equals(w.getName()))
                .findFirst());
  }

  @Test
  void oneTimeLabelPromptForAdminsMarksAllAndIsNotShownAgain() throws Exception {
    item("Unlabelled U1");
    assertThat(tags.unlabelledActive()).isPositive();
    // editors never see it
    GuiActionRunner.execute(
        () -> {
          LabelPrompt.check(null, ctx(t.editor), () -> {}, q -> {});
          return null;
        });
    Thread.sleep(1500);
    assertThat(labelPrompt()).isEmpty();
    GuiActionRunner.execute(
        () -> {
          LabelPrompt.check(null, ctx(t.admin), () -> {}, q -> {});
          return null;
        });
    Window w = eventually(ReassignLabelGuiTest::labelPrompt, o -> o.isPresent()).orElseThrow();
    assertThat(edt(() -> find(w, "labelPromptText", javax.swing.JLabel.class).getText()))
        .contains("active item")
        .contains("Mark them all as labelled?");
    click(w, "markAll");
    assertThat(eventually(() -> tags.unlabelledActive(), n -> n == 0)).isZero();
    Supplier<Boolean> remembered =
        () ->
            t.db
                .jdbi()
                .withHandle(
                    h ->
                        dev.homelabinv.core.service.SettingsService.getBool(
                            h, LabelPrompt.SETTING, false));
    boolean done = eventually(remembered, b -> b);
    assertThat(done).isTrue();
    item("Unlabelled U2");
    GuiActionRunner.execute(
        () -> {
          LabelPrompt.check(null, ctx(t.admin), () -> {}, q -> {});
          return null;
        });
    Thread.sleep(1500);
    assertThat(labelPrompt()).isEmpty();
  }

  static java.util.Optional<Window> showing(String title) {
    return edt(
        () ->
            java.util.Arrays.stream(Window.getWindows())
                .filter(
                    w ->
                        w.isShowing()
                            && w instanceof java.awt.Dialog d
                            && d.getTitle().startsWith(title))
                .findFirst());
  }

  @Test
  void aNewItemTakesTheLabelWhenItsFormIsSaved() throws Exception {
    Item a = item("Mouse A8");
    String code = a.assetTag();
    ReassignLabelWindow w = open(t.editor, code, null);
    assertThat(eventually(() -> edt(() -> w.stepEnabled(2)), x -> x)).isTrue();
    click(w, "targetNew");
    assertThat(
            eventually(
                () -> edt(() -> find(w, "reassignButton", AbstractButton.class).getText()),
                x -> x.equals("Add the New Item…")))
        .isEqualTo("Add the New Item…");
    assertThat(eventually(() -> enabled(w, "reassignButton"), x -> x)).isTrue();
    String sum = summary(w);
    assertThat(sum).contains(code).doesNotContain("you add next"); // the dry run worked
    click(w, "reassignButton");
    Window form =
        eventually(() -> showing("New item · from label " + code), o -> o.isPresent())
            .orElseThrow();
    assertThat(edt(() -> find(form, "fromLabel", javax.swing.JLabel.class).getText()))
        .contains(code);
    assertThat(edt(() -> find(form, "saveNewButton", AbstractButton.class).isVisible())).isFalse();
    assertThat(edt(() -> find(form, "savePrintButton", AbstractButton.class)))
        .matches(b -> b == null || !b.isVisible());
    // typed picker text is resolved on Save (FIXES F-05), so plain setText is enough
    GuiActionRunner.execute(
        () -> {
          find(form, "categoryPick", JTextField.class).setText("Tool");
          find(form, "name", JTextField.class).setText("Mouse N8");
          find(form, "locationPick", JTextField.class).setText("HOME");
          return null;
        });
    Thread.sleep(500);
    click(form, "saveButton");
    String owner = eventually(() -> items.resolve(code).name(), n -> n.equals("Mouse N8"));
    assertThat(owner).isEqualTo("Mouse N8");
    assertThat(reload(a).assetTag()).isNotEqualTo(code);
    assertThat(eventually(() -> edt(() -> find(w, "todoPanel", Container.class) != null), x -> x))
        .isTrue();
  }
}
