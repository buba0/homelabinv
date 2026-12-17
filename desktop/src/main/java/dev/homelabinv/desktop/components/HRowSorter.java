package dev.homelabinv.desktop.components;

import dev.homelabinv.desktop.util.UiState;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import javax.swing.RowSorter;
import javax.swing.SortOrder;
import javax.swing.table.TableModel;
import javax.swing.table.TableRowSorter;

/**
 * The sorter every {@link HTable} gets (FIXES F-12). A header click cycles ascending → descending →
 * original order; Shift+click adds the column as a further sort key. Cells compare with {@link
 * ValueOrder}, empty values always last. With a state key the sort is kept in ui-state.json.
 */
public final class HRowSorter<M extends TableModel> extends TableRowSorter<M> {
  private boolean adding;
  private String stateKey;

  /** Stands in for null cells: DefaultRowSorter would put nulls first before our comparator. */
  private static final Object EMPTY = new Object();

  public HRowSorter(M model) {
    super(model);
    setMaxSortKeys(3);
    setSortsOnUpdates(true);
    ModelWrapper<M, Integer> inner = getModelWrapper();
    setModelWrapper(
        new ModelWrapper<M, Integer>() {
          @Override
          public M getModel() {
            return inner.getModel();
          }

          @Override
          public int getColumnCount() {
            return inner.getColumnCount();
          }

          @Override
          public int getRowCount() {
            return inner.getRowCount();
          }

          @Override
          public Object getValueAt(int row, int column) {
            Object v = inner.getValueAt(row, column);
            return v == null ? EMPTY : v;
          }

          @Override
          public String getStringValueAt(int row, int column) {
            return inner.getStringValueAt(row, column);
          }

          @Override
          public Integer getIdentifier(int row) {
            return inner.getIdentifier(row);
          }
        });
  }

  /** The next {@link #toggleSortOrder} adds a sort key instead of replacing them (Shift+click). */
  public void setAdding(boolean adding) {
    this.adding = adding;
  }

  @Override
  public void toggleSortOrder(int column) {
    List<SortKey> keys = new ArrayList<>(getSortKeys());
    int at = -1;
    for (int i = 0; i < keys.size(); i++) {
      if (keys.get(i).getColumn() == column) {
        at = i;
      }
    }
    boolean add = adding;
    adding = false;
    if (at < 0) {
      if (!add) {
        keys.clear();
      }
      keys.add(new SortKey(column, SortOrder.ASCENDING));
    } else {
      SortOrder o = keys.get(at).getSortOrder();
      if (o == SortOrder.ASCENDING) {
        keys.set(at, new SortKey(column, SortOrder.DESCENDING));
      } else {
        keys.remove(at); // descending → original order
      }
      if (!add) {
        keys.removeIf(k -> k.getColumn() != column);
      }
    }
    while (keys.size() > getMaxSortKeys()) {
      keys.remove(0);
    }
    setSortKeys(keys);
  }

  @Override
  public void setSortKeys(List<? extends SortKey> keys) {
    super.setSortKeys(keys);
    if (stateKey != null) {
      StringBuilder b = new StringBuilder();
      for (RowSorter.SortKey k : getSortKeys()) {
        if (b.length() > 0) {
          b.append(',');
        }
        b.append(k.getColumn()).append(k.getSortOrder() == SortOrder.DESCENDING ? ":d" : ":a");
      }
      UiState.putString(stateKey, b.toString());
    }
  }

  /** Restores the sort saved under {@code key} and keeps saving it there. */
  public void remember(String key) {
    stateKey = null;
    String saved = UiState.getString(key, "");
    List<SortKey> keys = new ArrayList<>();
    for (String part : saved.split(",")) {
      String[] p = part.split(":");
      if (p.length == 2) {
        try {
          int c = Integer.parseInt(p[0]);
          if (c >= 0 && c < getModel().getColumnCount()) {
            keys.add(new SortKey(c, "d".equals(p[1]) ? SortOrder.DESCENDING : SortOrder.ASCENDING));
          }
        } catch (NumberFormatException e) {
          // ignore a damaged entry
        }
      }
    }
    if (!keys.isEmpty()) {
      super.setSortKeys(keys);
    }
    stateKey = key;
  }

  @Override
  protected boolean useToString(int column) {
    return false; // compare the values themselves (enums, numbers, dates)
  }

  @Override
  public Comparator<?> getComparator(int column) {
    return (a, b) -> {
      boolean ea = a == EMPTY || ValueOrder.isEmpty(a);
      boolean eb = b == EMPTY || ValueOrder.isEmpty(b);
      if (ea || eb) {
        if (ea && eb) {
          return 0;
        }
        // empty last; the sorter reverses the result for a descending column, so undo that
        int last = ea ? 1 : -1;
        return descending(column) ? -last : last;
      }
      return ValueOrder.INSTANCE.compare(a, b);
    };
  }

  private boolean descending(int column) {
    for (RowSorter.SortKey k : getSortKeys()) {
      if (k.getColumn() == column) {
        return k.getSortOrder() == SortOrder.DESCENDING;
      }
    }
    return false;
  }
}
