package dev.homelabinv.desktop.components;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.event.KeyEvent;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/** FIXES F-05: the shared picker, on in-memory data. */
class PickerTest {
  record Thing(UUID id, String tag, String name, boolean consumable) {}

  static final List<Thing> ALL = new ArrayList<>();

  static {
    for (int i = 1; i <= 12; i++) {
      ALL.add(new Thing(UUID.randomUUID(), String.format("HL-%06d", i), "Disk " + i, i % 4 == 0));
    }
  }

  static Picker.Spec<Thing> spec() {
    return new Picker.Spec<Thing>()
        .noun("item")
        .search(
            q ->
                ALL.stream()
                    .filter(
                        t ->
                            (t.tag() + " " + t.name())
                                .toLowerCase(Locale.ROOT)
                                .contains(q.toLowerCase(Locale.ROOT)))
                    .toList())
        .exact(q -> ALL.stream().filter(t -> t.tag().equalsIgnoreCase(q)).findFirst().orElse(null))
        .id(Thing::id)
        .token(t -> t.tag() + "  " + t.name())
        .second(t -> "SH2 · In stock");
  }

  static Picker<Thing> picker(Picker.Spec<Thing> s) throws Exception {
    java.util.concurrent.atomic.AtomicReference<Picker<Thing>> out =
        new java.util.concurrent.atomic.AtomicReference<>();
    SwingUtilities.invokeAndWait(() -> out.set(new Picker<>("test", s)));
    return out.get();
  }

  @Test
  void atMostEightSuggestionsAndANoteForWhatIsHidden() throws Exception {
    Picker<Thing> p = picker(spec().allow(t -> !t.consumable(), "not consumables"));
    List<Object> rows = p.suggestionsFor("disk");
    // 12 disks, 3 consumable: 8 shown, then "3 not shown"
    assertThat(rows).hasSize(9);
    assertThat(rows.get(8)).isEqualTo(new Picker.Hidden("3 not shown: not consumables"));
    assertThat(rows.subList(0, 8)).allMatch(o -> o instanceof Thing t && !t.consumable());
  }

  @Test
  void typedTextResolvesExactlyOrShowsWhatIsWrong() throws Exception {
    Picker<Thing> p = picker(spec().allow(t -> !t.consumable(), "not consumables"));
    SwingUtilities.invokeAndWait(
        () -> {
          p.field().setText("hl-000002");
          assertThat(p.valid()).isFalse();
          assertThat(p.resolveTyped()).isTrue();
          assertThat(p.value().name()).isEqualTo("Disk 2");
          assertThat(p.field().getText()).isEqualTo("HL-000002  Disk 2");
          // typing over the token clears the value
          p.field().setText("HL-000999");
          assertThat(p.value()).isNull();
          assertThat(p.resolveTyped()).isFalse();
          assertThat(p.errorText()).isEqualTo("No item HL-000999");
          // a restricted value is refused with the reason
          p.field().setText("HL-000004");
          assertThat(p.resolveTyped()).isFalse();
          assertThat(p.errorText()).contains("can't be picked here").contains("not consumables");
          p.clearValue();
          assertThat(p.valid()).isTrue();
          assertThat(p.errorText()).isNull();
        });
  }

  private static KeyEvent enter(Picker<?> p) {
    return new KeyEvent(
        p.field(), KeyEvent.KEY_PRESSED, System.currentTimeMillis(), 0, KeyEvent.VK_ENTER, '\n');
  }

  @Test
  void enterOnAScanPicksAndOnlyGoesOnToSaveWhenAsked() throws Exception {
    Picker<Thing> p = picker(spec());
    List<Thing> changes = new ArrayList<>();
    p.onChange(changes::add);
    SwingUtilities.invokeAndWait(
        () -> {
          p.field().setText("HL-000007");
          KeyEvent e = enter(p);
          p.key(e);
          assertThat(p.value().tag()).isEqualTo("HL-000007");
          assertThat(e.isConsumed()).as("Enter only picks").isTrue();
          // with a token in place Enter belongs to the dialog (default button)
          KeyEvent again = enter(p);
          p.key(again);
          assertThat(again.isConsumed()).isFalse();
          p.setEnterSubmits(true);
          p.field().setText("HL-000008");
          KeyEvent submit = enter(p);
          p.key(submit);
          assertThat(p.value().tag()).isEqualTo("HL-000008");
          assertThat(submit.isConsumed()).as("Move dialog: pick, then Save").isFalse();
        });
    assertThat(changes)
        .extracting(t -> t == null ? null : t.tag())
        .contains("HL-000007", "HL-000008");
  }

  @Test
  void pickedListCollectsScansWithQuantities() throws Exception {
    Picker<Thing> p = picker(spec());
    SwingUtilities.invokeAndWait(
        () -> {
          PickedList<Thing> l = new PickedList<>(p, Thing::id, Thing::tag, true);
          for (String tag : List.of("HL-000001", "HL-000003", "HL-000001")) {
            p.field().setText(tag);
            assertThat(l.resolveTyped()).isTrue();
          }
          assertThat(l.values()).extracting(Thing::tag).containsExactly("HL-000001", "HL-000003");
          assertThat(l.quantities().get(ALL.get(0).id())).isEqualByComparingTo(new BigDecimal("2"));
          assertThat(p.value()).isNull();
          assertThat(p.field().getText()).isEmpty();
        });
  }

  @Test
  void freeTextModeHandsUnknownTextOnInsteadOfRefusingIt() throws Exception {
    List<String> raw = new ArrayList<>();
    List<Thing> picked = new ArrayList<>();
    Picker<Thing> p = picker(spec().code(Thing::tag).freeText(raw::add));
    p.onChange(
        v -> {
          if (v != null) {
            picked.add(v);
          }
        });
    SwingUtilities.invokeAndWait(
        () -> {
          // a scan of an unknown tag (to claim it): no error, Enter hands the raw text over
          p.field().setText("HL-777777");
          assertThat(p.resolveTyped()).isTrue();
          assertThat(p.errorText()).isNull();
          KeyEvent enter =
              new KeyEvent(
                  p.field(),
                  KeyEvent.KEY_PRESSED,
                  0,
                  0,
                  KeyEvent.VK_ENTER,
                  KeyEvent.CHAR_UNDEFINED);
          p.key(enter);
          assertThat(enter.isConsumed()).isTrue();
          assertThat(raw).containsExactly("HL-777777");
          assertThat(picked).isEmpty();
        });
  }

  @Test
  void downInAnEmptyFieldOffersTheStartingRowsThatAreAllowed() throws Exception {
    Picker<Thing> p = picker(spec().allow(t -> !t.consumable(), "not consumables"));
    SwingUtilities.invokeAndWait(() -> p.offerWhenEmpty(() -> ALL.subList(0, 5)));
    // HL-000004 is consumable: four of the first five are offered
    assertThat(p.emptyRows())
        .extracting(o -> ((Thing) o).tag())
        .containsExactly("HL-000001", "HL-000002", "HL-000003", "HL-000005");
    Picker<Thing> none = picker(spec());
    assertThat(none.emptyRows()).isEmpty();
  }

  @Test
  void freeTextEnterWithTheListOpenSendsTheTextUnlessARowWasChosen() throws Exception {
    org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
    List<String> raw = new ArrayList<>();
    List<Thing> picked = new ArrayList<>();
    Picker<Thing> p = picker(spec().code(Thing::tag).freeText(raw::add));
    p.onChange(
        v -> {
          if (v != null) {
            picked.add(v);
          }
        });
    javax.swing.JFrame[] f = {null};
    SwingUtilities.invokeAndWait(
        () -> {
          f[0] = new javax.swing.JFrame("picker");
          f[0].add(p);
          f[0].pack();
          f[0].setVisible(true);
        });
    try {
      SwingUtilities.invokeAndWait(
          () -> {
            // an unknown tag typed slowly: suggestions are showing, nothing chosen → raw text
            p.field().setText("HL-00050");
            p.showRowsForTest(new ArrayList<>(ALL.subList(0, 3)));
            assertThat(p.popupShowing()).isTrue();
            p.key(enter(p));
            assertThat(raw).containsExactly("HL-00050");
            assertThat(picked).isEmpty();
            // an exact code among the rows wins without ↑/↓
            p.field().setText("HL-000002");
            p.showRowsForTest(new ArrayList<>(ALL.subList(0, 3)));
            p.key(enter(p));
            assertThat(picked).extracting(Thing::tag).containsExactly("HL-000002");
            // ↓ chooses a row; Enter then takes it
            p.setValue(null);
            p.field().setText("disk");
            p.showRowsForTest(new ArrayList<>(ALL.subList(0, 3)));
            p.stepForTest();
            p.key(enter(p));
            assertThat(picked).extracting(Thing::tag).containsExactly("HL-000002", "HL-000001");
            assertThat(raw).containsExactly("HL-00050");
          });
    } finally {
      SwingUtilities.invokeAndWait(() -> f[0].dispose());
    }
  }

  @Test
  void tabPicksTheFirstSuggestionAndMovesToTheNextField() throws Exception {
    org.junit.jupiter.api.Assumptions.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
    Picker<Thing> p = picker(spec());
    javax.swing.JTextField next = new javax.swing.JTextField(10);
    javax.swing.JFrame[] f = {null};
    SwingUtilities.invokeAndWait(
        () -> {
          f[0] = new javax.swing.JFrame("tab");
          javax.swing.JPanel c = new javax.swing.JPanel();
          c.add(p);
          c.add(next);
          f[0].add(c);
          f[0].pack();
          f[0].setVisible(true);
        });
    try {
      SwingUtilities.invokeAndWait(
          () -> {
            // suggestions showing, nothing highlighted: Tab takes the first one
            p.field().setText("disk 1");
            p.showRowsForTest(new ArrayList<>(ALL.subList(1, 4)));
            p.suggestions().clearSelection();
            KeyEvent tab =
                new KeyEvent(p.field(), KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_TAB, '\t');
            p.key(tab);
            assertThat(tab.isConsumed()).isTrue();
            assertThat(p.value().tag()).isEqualTo("HL-000002");
            assertThat(p.popupShowing()).isFalse();
          });
      // typed fast, before the list appeared: the search runs and its first row is picked
      SwingUtilities.invokeAndWait(
          () -> {
            p.setValue(null);
            p.field().setText("Disk 7");
            p.tabPick(false);
          });
      long end = System.currentTimeMillis() + 5_000;
      while (p.value() == null && System.currentTimeMillis() < end) {
        Thread.sleep(50);
      }
      assertThat(p.value()).isNotNull();
      assertThat(p.value().name()).startsWith("Disk 7");
      // the exact code wins over the first suggestion
      SwingUtilities.invokeAndWait(
          () -> {
            p.setValue(null);
            p.field().setText("HL-000003");
            p.showRowsForTest(new ArrayList<>(ALL.subList(1, 4)));
            p.tabPick(true);
            assertThat(p.value().tag()).isEqualTo("HL-000003");
          });
    } finally {
      SwingUtilities.invokeAndWait(() -> f[0].dispose());
    }
  }
}
