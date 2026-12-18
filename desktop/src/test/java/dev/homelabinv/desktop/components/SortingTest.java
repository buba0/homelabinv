package dev.homelabinv.desktop.components;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Status;
import dev.homelabinv.desktop.util.UiState;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.swing.SortOrder;
import javax.swing.table.DefaultTableModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** FIXES F-12: sorting by meaning, the three-step header cycle, empty values last. */
class SortingTest {
  @TempDir Path dir;

  private static List<Object> sorted(Object... values) {
    List<Object> l = new ArrayList<>(Arrays.asList(values));
    l.sort(ValueOrder.INSTANCE);
    return l;
  }

  @Test
  void textSortsNaturallyCaseInsensitiveAndInPolishOrder() {
    assertThat(sorted("Disk 10", "disk 2", "Disk 1"))
        .containsExactly("Disk 1", "disk 2", "Disk 10");
    assertThat(sorted("Żarówka", "Lampa", "Łącznik", "Zasilacz"))
        .containsExactly("Lampa", "Łącznik", "Zasilacz", "Żarówka");
  }

  @Test
  void sizesSortByBytes() {
    assertThat(sorted("8 TB", "960 GB", "1.5 TB", "512 MiB"))
        .containsExactly("512 MiB", "960 GB", "1.5 TB", "8 TB");
    assertThat(ValueOrder.bytes("2 KiB")).isEqualByComparingTo("2048");
  }

  @Test
  void numbersDatesAndStatusesSortByValue() {
    assertThat(sorted(new BigDecimal("1200"), 99, new BigDecimal("300.5")))
        .containsExactly(99, new BigDecimal("300.5"), new BigDecimal("1200"));
    assertThat(sorted(LocalDate.of(2026, 3, 1), LocalDate.of(2025, 12, 31)))
        .containsExactly(LocalDate.of(2025, 12, 31), LocalDate.of(2026, 3, 1));
    // lifecycle order (SPEC 5.1), not alphabetical
    assertThat(sorted(Status.RETIRED, Status.ORDERED, Status.DEPLOYED))
        .containsExactly(Status.ORDERED, Status.DEPLOYED, Status.RETIRED);
  }

  private static HTable table() {
    DefaultTableModel m =
        new DefaultTableModel(
            new Object[][] {
              {"b", new BigDecimal("50")},
              {"a", null},
              {"c", new BigDecimal("1200")},
              {"a", new BigDecimal("300")}
            },
            new Object[] {"Name", "Price"});
    HTable t = onEdt(() -> new HTable(m));
    t.installLook();
    return t;
  }

  private static List<Object> column(HTable t, int c) {
    List<Object> out = new ArrayList<>();
    for (int r = 0; r < t.getRowCount(); r++) {
      out.add(t.getValueAt(r, c));
    }
    return out;
  }

  @Test
  void headerCyclesAscendingDescendingOriginalWithEmptyLast() {
    HTable t = table();
    HRowSorter<?> s = (HRowSorter<?>) t.getRowSorter();
    s.toggleSortOrder(1);
    assertThat(column(t, 1))
        .containsExactly(new BigDecimal("50"), new BigDecimal("300"), new BigDecimal("1200"), null);
    s.toggleSortOrder(1);
    assertThat(s.getSortKeys().get(0).getSortOrder()).isEqualTo(SortOrder.DESCENDING);
    assertThat(column(t, 1))
        .containsExactly(new BigDecimal("1200"), new BigDecimal("300"), new BigDecimal("50"), null);
    s.toggleSortOrder(1);
    assertThat(s.getSortKeys()).isEmpty();
    assertThat(column(t, 0)).containsExactly("b", "a", "c", "a");
  }

  @Test
  void shiftClickAddsASecondSortColumn() {
    HTable t = table();
    HRowSorter<?> s = (HRowSorter<?>) t.getRowSorter();
    s.toggleSortOrder(0);
    s.setAdding(true);
    s.toggleSortOrder(1);
    assertThat(s.getSortKeys()).hasSize(2);
    assertThat(column(t, 0)).containsExactly("a", "a", "b", "c");
    assertThat(column(t, 1).subList(0, 2)).containsExactly(new BigDecimal("300"), null);
    s.toggleSortOrder(0); // a plain click: only this column
    assertThat(s.getSortKeys()).hasSize(1);
  }

  @Test
  void selectionMapsToTheModelRowAfterSorting() {
    HTable t = table();
    t.getRowSorter().toggleSortOrder(1);
    t.getRowSorter().toggleSortOrder(1); // descending: "c" (model row 2) on top
    t.setRowSelectionInterval(0, 0);
    assertThat(t.selectedModelRow()).isEqualTo(2);
  }

  @Test
  void theSortIsRemembered() {
    UiState.useFile(dir.resolve("ui-state.json"));
    HTable t = table();
    t.setName("sortDemo");
    HRowSorter<?> s = new HRowSorter<>(t.getModel());
    s.remember("sort.sortDemo");
    s.toggleSortOrder(1);
    s.toggleSortOrder(1);
    HRowSorter<?> again = new HRowSorter<>(t.getModel());
    again.remember("sort.sortDemo");
    assertThat(again.getSortKeys()).hasSize(1);
    assertThat(again.getSortKeys().get(0).getColumn()).isEqualTo(1);
    assertThat(again.getSortKeys().get(0).getSortOrder()).isEqualTo(SortOrder.DESCENDING);
  }

  @Test
  void itemsTableCanOptOut() {
    HTable t = onEdt(() -> new HTable(new DefaultTableModel(1, 1)));
    t.setSortable(false);
    t.installLook();
    assertThat(t.getRowSorter()).isNull();
  }

  /**
   * Swing objects are built on the event thread: the table queues work there from its constructor.
   */
  private static HTable onEdt(java.util.function.Supplier<HTable> make) {
    HTable[] out = new HTable[1];
    try {
      javax.swing.SwingUtilities.invokeAndWait(() -> out[0] = make.get());
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    return out[0];
  }
}
