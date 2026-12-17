package dev.homelabinv.desktop.components;

import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Cursor;
import dev.homelabinv.core.search.ItemSearchDao.Page;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.desktop.components.ItemColumns.Col;
import dev.homelabinv.desktop.util.Background;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.table.AbstractTableModel;

/**
 * Items table model loading pages of 200 rows with keyset paging as the user scrolls (SPEC 10.3).
 * Sorting happens in SQL.
 */
public final class PagedItemTableModel extends AbstractTableModel {
  public static final int PAGE = 200;

  private final SearchService search;
  private List<Col> cols = new ArrayList<>();
  private final List<ItemRow> rows = new ArrayList<>();
  private String filter = "";
  private dev.homelabinv.core.filter.FilterSpec spec;
  private int totalAll = -1;
  private Sort sort = Sort.parse("asset_tag");
  private Cursor next;
  private boolean loading;
  private int generation;
  private dev.homelabinv.core.db.QueryCancel running = new dev.homelabinv.core.db.QueryCancel();
  private int total = -1;
  private Consumer<Throwable> onError = e -> {};
  private Runnable onLoaded = () -> {};

  public PagedItemTableModel(SearchService search) {
    this.search = search;
  }

  public void onError(Consumer<Throwable> c) {
    onError = c;
  }

  public void onLoaded(Runnable r) {
    onLoaded = r;
  }

  public void setColumns(List<Col> c) {
    cols = new ArrayList<>(c);
    fireTableStructureChanged();
  }

  public List<Col> columns() {
    return cols;
  }

  public Sort sort() {
    return sort;
  }

  public String filter() {
    return filter;
  }

  public int total() {
    return total;
  }

  /** Items without any filter (the "of 1 204" in the count line), or -1 before the first load. */
  public int totalAll() {
    return totalAll;
  }

  /** The filter tree in use, or null when a typed filter string is in use. */
  public dev.homelabinv.core.filter.FilterSpec spec() {
    return spec;
  }

  public boolean hasMore() {
    return next != null;
  }

  /** Starts over with a new filter and sort. */
  public void load(String f, Sort s) {
    filter = f == null ? "" : f;
    spec = null;
    start(s);
  }

  /** Starts over with a filter tree (FILTERS.md 8.1) and sort. */
  public void load(dev.homelabinv.core.filter.FilterSpec f, Sort s) {
    spec = f;
    filter = "";
    start(s);
  }

  /** Sets the sort for the next load without loading now. */
  public void resortQuietly(Sort s) {
    sort = s;
  }

  /** Sorts again, keeping the filter (header click, FIXES F-12). */
  public void resort(Sort s) {
    start(s);
  }

  private void start(Sort s) {
    sort = s;
    int gen = ++generation;
    loading = true;
    // FILTERS 8.6: the older load's statement is cancelled, not left to finish in the background
    running.cancel();
    dev.homelabinv.core.db.QueryCancel q = new dev.homelabinv.core.db.QueryCancel();
    running = q;
    dev.homelabinv.core.filter.FilterSpec sp = spec;
    String fl = filter;
    boolean needAll = totalAll < 0;
    Sort so = s;
    Background.run(
        () ->
            q.run(
                () -> {
                  Page p =
                      sp != null
                          ? search.page(sp, so, null, PAGE)
                          : search.page(fl, so, null, PAGE);
                  int n = sp != null ? search.count(sp) : search.count(fl);
                  int all =
                      sp != null && sp.isEmpty()
                          ? n
                          : needAll
                              ? search.count(dev.homelabinv.core.filter.FilterSpec.empty("items"))
                              : -1;
                  return new Object[] {p, n, all};
                }),
        r -> {
          if (gen != generation) {
            return;
          }
          Page p = (Page) r[0];
          rows.clear();
          rows.addAll(p.rows());
          next = p.next();
          total = (Integer) r[1];
          if ((Integer) r[2] >= 0) {
            totalAll = (Integer) r[2];
          }
          loading = false;
          fireTableDataChanged();
          onLoaded.run();
        },
        e -> {
          if (gen == generation && !dev.homelabinv.core.db.QueryCancel.isCancel(e)) {
            loading = false;
            onError.accept(e);
          }
        });
  }

  /** The token of the newest load (tests). */
  public dev.homelabinv.core.db.QueryCancel running() {
    return running;
  }

  public void reload() {
    totalAll = -1;
    start(sort);
  }

  /** Fetches the next page; no-op while one is loading or at the end. */
  public void loadMore() {
    if (loading || next == null) {
      return;
    }
    loading = true;
    int gen = generation;
    Cursor c = next;
    dev.homelabinv.core.filter.FilterSpec sp = spec;
    String fl = filter;
    Sort so = sort;
    dev.homelabinv.core.db.QueryCancel q = running;
    Background.run(
        () -> q.run(() -> sp != null ? search.page(sp, so, c, PAGE) : search.page(fl, so, c, PAGE)),
        p -> {
          if (gen != generation) {
            return;
          }
          int first = rows.size();
          rows.addAll(p.rows());
          next = p.next();
          loading = false;
          if (!p.rows().isEmpty()) {
            fireTableRowsInserted(first, rows.size() - 1);
          }
          onLoaded.run();
        },
        e -> {
          if (gen != generation) {
            return; // a newer load started (and cancelled this page): it owns "loading"
          }
          loading = false;
          if (!dev.homelabinv.core.db.QueryCancel.isCancel(e)) {
            onError.accept(e);
          }
        });
  }

  public ItemRow row(int i) {
    return rows.get(i);
  }

  public List<ItemRow> rows() {
    return rows;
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
    return cols.get(c).title();
  }

  @Override
  public Class<?> getColumnClass(int c) {
    return cols.get(c).type();
  }

  @Override
  public Object getValueAt(int r, int c) {
    return cols.get(c).value().apply(rows.get(r));
  }
}
