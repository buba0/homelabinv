package dev.homelabinv.desktop.tags;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.scan.Beeper;
import java.awt.GraphicsEnvironment;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** LABEL-REASSIGN.md 5.3 / 10.2 GUI: the two-step flow, error beeps on a repeated code, Finish. */
class ReassignScanPanelGuiTest {
  static TestDb t;
  static Location home;
  static final List<String> beeps = new CopyOnWriteArrayList<>();
  static final List<String> decided = new CopyOnWriteArrayList<>();
  static final List<Integer> finished = new CopyOnWriteArrayList<>();
  static final List<List<Item>> printed = new CopyOnWriteArrayList<>();
  static ReassignScanPanel panel;
  static JFrame window;

  @BeforeAll
  static void start() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    t = TestDb.fresh("rscangui");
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
    if (window != null) {
      SwingUtilities.invokeAndWait(window::dispose);
    }
    if (t != null) {
      t.close();
    }
  }

  @BeforeEach
  void freshPanel() throws Exception {
    beeps.clear();
    decided.clear();
    finished.clear();
    printed.clear();
    SwingUtilities.invokeAndWait(
        () -> {
          if (window != null) {
            window.dispose();
          }
          panel = new ReassignScanPanel(ctx(t.editor), hooks());
          window = new JFrame("Reassign test");
          window.setContentPane(panel);
          window.setSize(1100, 400);
          window.setVisible(true);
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

  static ReassignScanPanel.Hooks hooks() {
    return new ReassignScanPanel.Hooks() {
      @Override
      public void decide(String code, Item to, Runnable onDone) {
        decided.add(code + "->" + (to == null ? "?" : to.name()));
      }

      @Override
      public void pick(Consumer<Item> picked) {}

      @Override
      public void newItem(
          String code, Function<Map<String, Object>, Item> create, Consumer<Item> done) {}

      @Override
      public void claimNew(String code, Consumer<Item> done) {}

      @Override
      public void finished(int moved, List<Item> toPrint) {
        finished.add(moved);
        printed.add(toPrint);
      }
    };
  }

  static Item item(String name) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Tool");
    f.put("location_id", home.id());
    return new ItemService(t.db).create(t.editor, f, Map.of(), List.of());
  }

  static void eventually(String what, BooleanSupplier ok) throws InterruptedException {
    long end = System.currentTimeMillis() + 20_000;
    while (!ok.getAsBoolean() && System.currentTimeMillis() < end) {
      Thread.sleep(100);
    }
    assertThat(ok.getAsBoolean()).as(what).isTrue();
  }

  static String banner() {
    return GuiActionRunner.execute(panel::bannerText);
  }

  static void scan(String code) {
    SwingUtilities.invokeLater(() -> panel.handle(code));
  }

  static String owner(String code) {
    return ((TagService.Owned) new TagService(t.db).stateOf(code)).item().name();
  }

  @Test
  void twoStepsWithAnErrorOnARepeatedCode() throws Exception {
    Item a = item("Mouse A");
    Item b = item("Mouse B");
    assertThat(banner()).isEqualTo("Step 1 of 2 · Scan the label to move");
    scan(a.assetTag());
    eventually("step 2", () -> banner().startsWith("Step 2 of 2"));
    assertThat(banner())
        .isEqualTo("Step 2 of 2 · Scan the device's current label, or press F4 to pick it");
    assertThat(beeps).containsExactly("high");
    // the same code again: low error beep, the banner stays on step 2
    scan(a.assetTag());
    eventually("error beep", () -> beeps.contains("error"));
    assertThat(banner()).startsWith("Step 2 of 2");
    assertThat(GuiActionRunner.execute(panel::messageText)).contains("same label");
    assertThat(owner(a.assetTag())).isEqualTo("Mouse A");
    // the device: rising beep, the pair is done, back to step 1, a row with Undo
    scan(b.assetTag());
    eventually("rising beep", () -> beeps.contains("rising"));
    eventually("step 1", () -> banner().startsWith("Step 1 of 2"));
    assertThat(owner(a.assetTag())).isEqualTo("Mouse B");
    JButton undo = find(JButton.class, "reassignUndo0");
    assertThat(undo).isNotNull();
    assertThat(find(javax.swing.JLabel.class, "reassignPair0").getText())
        .startsWith(a.assetTag() + " → Mouse B · " + b.assetTag() + " retired");
    // Undo the row
    SwingUtilities.invokeLater(undo::doClick);
    eventually("undone", () -> "Mouse A".equals(owner(a.assetTag())));
    // Esc (cancel) forgets a half pair
    Item x = item("Esc X");
    scan(x.assetTag());
    eventually("step 2 again", () -> banner().startsWith("Step 2 of 2"));
    assertThat(GuiActionRunner.execute(panel::cancel)).isTrue();
    assertThat(banner()).startsWith("Step 1 of 2");
  }

  @Test
  void decisionsOpenTheDialogAndFinishPrints() throws Exception {
    Item a = item("Sold A");
    Item b = item("Next B");
    t.sql("UPDATE items SET status = 'sold' WHERE asset_tag = '" + a.assetTag() + "'");
    scan(a.assetTag());
    eventually("step 2", () -> banner().startsWith("Step 2 of 2"));
    scan(b.assetTag());
    eventually("dialog asked", () -> !decided.isEmpty());
    assertThat(decided).containsExactly(a.assetTag() + "->Next B");
    assertThat(owner(a.assetTag())).isEqualTo("Sold A");
    assertThat(banner()).startsWith("Step 1 of 2");
    // Mod+N with the sold label at step 2: the dialog too, not a failed Add Item
    decided.clear();
    scan(a.assetTag());
    eventually("step 2 again", () -> banner().startsWith("Step 2 of 2"));
    SwingUtilities.invokeLater(panel::newItem);
    eventually("dialog asked again", () -> !decided.isEmpty());
    assertThat(decided).containsExactly(a.assetTag() + "->?");
    assertThat(banner()).startsWith("Step 1 of 2");

    // a normal pair, then Finish: "1 label moved" and both items need a label
    Item c = item("Fin C");
    Item d = item("Fin D");
    scan(c.assetTag());
    eventually("step 2", () -> banner().startsWith("Step 2 of 2"));
    scan(d.assetTag());
    eventually("done", () -> beeps.contains("rising"));
    SwingUtilities.invokeLater(panel::finish);
    eventually("finished", () -> !finished.isEmpty());
    assertThat(finished).containsExactly(1);
    assertThat(printed.get(0)).extracting(Item::name).containsExactlyInAnyOrder("Fin C", "Fin D");
    assertThat(GuiActionRunner.execute(panel::messageText)).isEqualTo("1 label moved");
  }

  static <T extends java.awt.Component> T find(Class<T> type, String name) {
    return GuiActionRunner.execute(() -> find(panel, type, name));
  }

  private static <T extends java.awt.Component> T find(
      java.awt.Container c, Class<T> type, String name) {
    for (java.awt.Component k : c.getComponents()) {
      if (type.isInstance(k) && name.equals(k.getName())) {
        return type.cast(k);
      }
      if (k instanceof java.awt.Container cc) {
        T f = find(cc, type, name);
        if (f != null) {
          return f;
        }
      }
    }
    return null;
  }
}
