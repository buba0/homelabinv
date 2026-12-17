package dev.homelabinv.desktop.frame;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.filter.Cmp;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterSpec;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * FILTERS.md 7.3: Back / Forward include filter changes on a list. A fake list screen applies the
 * filter of the place it is opened with, as Items does, and reports its chips to {@link
 * FilterHistory}.
 */
class FilterHistoryTest {
  static final FilterSpec NONE = FilterSpec.empty("items");
  static final FilterSpec A = FilterSpec.of("items", Cond.of("name", Cmp.CONTAINS, "a"));
  static final FilterSpec AB = A.and(Cond.of("name", Cmp.CONTAINS, "b"));
  static final FilterSpec ABC = AB.and(Cond.of("name", Cmp.CONTAINS, "c"));

  final long[] now = {100_000};
  Navigator nav;
  FilterHistory history;
  FakeList items;

  /** A list screen: open(FilterSpec) applies it; open(null) keeps the filter. */
  final class FakeList implements Screen {
    final JPanel panel = new JPanel();
    final List<Object> opened = new ArrayList<>();
    FilterSpec chips;

    @Override
    public String id() {
      return "items";
    }

    @Override
    public JComponent component() {
      return panel;
    }

    @Override
    public void open(Object arg) {
      opened.add(arg);
      if (arg == null && chips == null) {
        user(NONE); // the first open restores the last state
      } else if (arg instanceof FilterSpec s) {
        user(s);
      }
    }

    @Override
    public void refresh() {}

    /** The chips changed (by the user, or by opening a place). */
    void user(FilterSpec s) {
      boolean changed = !s.equals(chips);
      chips = s;
      if (changed) {
        history.changed("items", s);
      }
    }
  }

  /** Another screen (an item). */
  static Screen other(String id) {
    JPanel p = new JPanel();
    return new Screen() {
      @Override
      public String id() {
        return id;
      }

      @Override
      public JComponent component() {
        return p;
      }

      @Override
      public void open(Object arg) {}

      @Override
      public void refresh() {}
    };
  }

  @BeforeEach
  void setUp() {
    nav = new Navigator();
    history = new FilterHistory(nav, () -> now[0]);
    items = new FakeList();
    nav.register(items);
    nav.register(other("item"));
    nav.register(other("dashboard"));
    nav.go("dashboard", null);
    nav.go("items", null);
    later();
  }

  /** Time passes: the place has settled. */
  void later() {
    now[0] = nav.shownAt() + FilterHistory.SETTLE_MS + 1;
  }

  @Test
  void backUndoesTheLastFilterChangeAndForwardRedoesIt() {
    items.user(A);
    items.user(AB);
    assertThat(nav.current().arg()).isEqualTo(AB);
    nav.back();
    assertThat(items.chips).isEqualTo(A);
    later();
    nav.back();
    assertThat(items.chips).isEqualTo(NONE);
    later();
    nav.back(); // before Items: the dashboard
    assertThat(nav.current().screen()).isEqualTo("dashboard");
    nav.forward();
    later();
    nav.forward();
    later();
    nav.forward();
    assertThat(nav.current().screen()).isEqualTo("items");
    assertThat(items.chips).isEqualTo(AB);
    assertThat(nav.canForward()).isFalse();
  }

  @Test
  void aNewChangeAfterBackDropsForward() {
    items.user(A);
    items.user(AB);
    nav.back();
    later();
    items.user(ABC);
    assertThat(nav.canForward()).isFalse();
    nav.back();
    assertThat(items.chips).isEqualTo(A);
  }

  @Test
  void openingAPlaceIsNotAStep() {
    // go("items", filter): Clear and then the typed filter's chips, both part of opening it
    nav.go("item", null);
    later();
    nav.go("items", "name:a name:b");
    items.user(NONE);
    items.user(AB); // within the settle time
    nav.back();
    assertThat(nav.current().screen()).isEqualTo("item");
  }

  @Test
  void backFromAnItemKeepsTheFilterAndTheNextChangeIsAStep() {
    items.user(A);
    nav.go("item", null);
    later();
    nav.back(); // Items with A, nothing to apply
    later();
    assertThat(items.chips).isEqualTo(A);
    items.user(AB);
    nav.back();
    assertThat(items.chips).isEqualTo(A);
  }

  @Test
  void anotherListsFilterIsIgnored() {
    // a second list on a tab (Batches on Pending Labels) reports another screen key
    history.changed("items", FilterSpec.empty("batches"));
    history.changed("item", A);
    assertThat(nav.canBack()).isTrue(); // only the dashboard
    nav.back();
    assertThat(nav.current().screen()).isEqualTo("dashboard");
  }
}
