package dev.homelabinv.desktop.components;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;

/** A read-only table model from a row function, for the simple list screens. */
public final class Rows<T> extends AbstractTableModel {
  private final List<String> cols;
  private final Function<T, Object[]> f;
  private List<T> rows = new ArrayList<>();

  public Rows(List<String> cols, Function<T, Object[]> f) {
    this.cols = cols;
    this.f = f;
  }

  public void set(List<T> r) {
    rows = new ArrayList<>(r);
    fireTableDataChanged();
  }

  public List<T> rows() {
    return rows;
  }

  public T row(int modelRow) {
    return rows.get(modelRow);
  }

  /** The selected row of {@code t}, or null. */
  public T at(JTable t) {
    int r = t.getSelectedRow();
    return r < 0 ? null : rows.get(t.convertRowIndexToModel(r));
  }

  /** All selected rows of {@code t}. */
  public List<T> selected(JTable t) {
    List<T> out = new ArrayList<>();
    for (int r : t.getSelectedRows()) {
      out.add(rows.get(t.convertRowIndexToModel(r)));
    }
    return out;
  }

  @Override
  public int getRowCount() {
    return rows.size();
  }

  @Override
  public int getColumnCount() {
    return cols.size();
  }

  @Override
  public String getColumnName(int c) {
    return cols.get(c);
  }

  @Override
  public Object getValueAt(int r, int c) {
    return f.apply(rows.get(r))[c];
  }

  /** A sortable table on this model. */
  public JTable table(String name, boolean multi) {
    JTable t = new dev.homelabinv.desktop.components.HTable(this);
    t.setName(name);
    t.setAutoCreateRowSorter(true);
    t.setSelectionMode(
        multi
            ? ListSelectionModel.MULTIPLE_INTERVAL_SELECTION
            : ListSelectionModel.SINGLE_SELECTION);
    t.setFillsViewportHeight(true);
    // FIXES F-18b: a designed empty state per list
    String empty =
        switch (name) {
          case "dueTable" -> "No maintenance due · Plans… sets up recurring tasks";
          case "purchasesTable" -> "No purchases yet · File › New Purchase…";
          case "stockTable" -> "No consumables yet · add an item in a consumable category";
          case "portsTable" -> "No interfaces · add them in Edit…";
          case "connectionsTable" -> "No cables connected";
          default -> "Nothing here yet";
        };
    ((dev.homelabinv.desktop.components.HTable) t).setEmptyText(empty);
    return t;
  }
}
