package dev.homelabinv.desktop.components;

import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.desktop.components.ItemColumns.Col;
import dev.homelabinv.desktop.theme.StatusChipRenderer;
import dev.homelabinv.desktop.util.UiState;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.JTableHeader;
import javax.swing.table.TableColumn;

/**
 * The Items table (SPEC 10.3): SQL sort on header click, column picker on header right-click,
 * columns and widths remembered in ui-state.json, more rows loaded near the bottom.
 */
public final class ItemTable extends JScrollPane {
  private final dev.homelabinv.desktop.components.HTable table;
  private final PagedItemTableModel model;
  private final String stateKey;
  private Map<String, Col> available;

  public ItemTable(PagedItemTableModel model, String stateKey) {
    this.model = model;
    this.stateKey = stateKey;
    this.table = new dev.homelabinv.desktop.components.HTable(model);
    table.setSortable(false); // sorted in SQL (SPEC 10.3, FIXES F-12)
    table.setFillsViewportHeight(true);
    table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
    table.setDefaultRenderer(Status.class, new StatusChipRenderer());
    table.setName("itemsTable");
    table.putClientProperty("hlinv.ownHeaderMenu", Boolean.TRUE);
    setViewportView(table);
    JTableHeader header = table.getTableHeader();
    header.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            int vc = header.columnAtPoint(e.getPoint());
            if (vc < 0) {
              return;
            }
            if (e.getButton() == MouseEvent.BUTTON1 && !e.isPopupTrigger()) {
              Col c = model.columns().get(table.convertColumnIndexToModel(vc));
              if (c.sortKey() != null) {
                Sort cur = model.sort();
                boolean desc = cur.column().equals(c.sortKey()) && !cur.descending();
                model.resort(new Sort(c.sortKey(), desc));
              }
            }
          }

          @Override
          public void mousePressed(MouseEvent e) {
            popup(e);
          }

          @Override
          public void mouseReleased(MouseEvent e) {
            popup(e);
          }

          private void popup(MouseEvent e) {
            if (e.isPopupTrigger()) {
              int vc = header.columnAtPoint(e.getPoint());
              Col c = vc < 0 ? null : model.columns().get(table.convertColumnIndexToModel(vc));
              columnPicker(c).show(header, e.getX(), e.getY());
            }
          }
        });
    getVerticalScrollBar()
        .addAdjustmentListener(
            e -> {
              var sb = getVerticalScrollBar();
              if (sb.getValue() + sb.getVisibleAmount()
                  >= sb.getMaximum() - 3 * table.getRowHeight() * 10) {
                model.loadMore();
              }
            });
    model.onLoaded(this::loadedMaybeMore);
  }

  private void loadedMaybeMore() {
    // the first page may not fill the viewport on big screens: keep loading until it scrolls
    if (model.hasMore() && table.getPreferredSize().height < getViewport().getHeight()) {
      model.loadMore();
    }
  }

  public JTable table() {
    return table;
  }

  /** Sets the available columns and shows {@code keys} (or the saved ones). */
  public void setAvailable(Map<String, Col> cols, List<String> keys) {
    available = cols;
    List<String> saved = UiState.getList(stateKey + ".columns");
    List<String> use =
        keys != null && !keys.isEmpty() ? keys : saved.isEmpty() ? ItemColumns.DEFAULT : saved;
    List<Col> shown = new ArrayList<>();
    for (String k : use) {
      if (cols.containsKey(k)) {
        shown.add(cols.get(k));
      }
    }
    if (shown.isEmpty()) {
      ItemColumns.DEFAULT.forEach(k -> shown.add(cols.get(k)));
    }
    model.setColumns(shown);
    applyWidths();
  }

  public List<String> shownKeys() {
    List<String> out = new ArrayList<>();
    for (int v = 0; v < table.getColumnCount(); v++) {
      out.add(model.columns().get(table.convertColumnIndexToModel(v)).key());
    }
    return out;
  }

  /**
   * FILTERS 2.3: header right-click adds "Filter by this column…" ({@code hook} gets the menu and
   * the column key) before Sort and the column picker.
   */
  public void onHeaderMenu(java.util.function.BiConsumer<JPopupMenu, String> hook) {
    headerHook = hook;
  }

  private java.util.function.BiConsumer<JPopupMenu, String> headerHook;

  private JPopupMenu columnPicker(Col col) {
    JPopupMenu m = new JPopupMenu();
    m.setName("headerMenu");
    if (col != null) {
      if (headerHook != null) {
        headerHook.accept(m, col.key());
      }
      if (col.sortKey() != null) {
        javax.swing.JMenuItem asc = new javax.swing.JMenuItem("Sort Ascending");
        asc.setName("sortAscending");
        asc.addActionListener(a -> model.resort(new Sort(col.sortKey(), false)));
        javax.swing.JMenuItem desc = new javax.swing.JMenuItem("Sort Descending");
        desc.setName("sortDescending");
        desc.addActionListener(a -> model.resort(new Sort(col.sortKey(), true)));
        m.add(asc);
        m.add(desc);
      }
      List<String> keys0 = shownKeys();
      if (keys0.size() > 1) {
        javax.swing.JMenuItem hide = new javax.swing.JMenuItem("Hide Column");
        hide.setName("hideColumn");
        hide.addActionListener(
            a -> {
              List<String> keys = new ArrayList<>(shownKeys());
              keys.remove(col.key());
              saveState(keys);
              setAvailable(available, keys);
            });
        m.add(hide);
      }
      m.addSeparator();
    }
    javax.swing.JMenuItem reset = new javax.swing.JMenuItem("Reset Columns");
    reset.addActionListener(
        a -> {
          UiState.putList(stateKey + ".columns", List.of());
          setAvailable(available, ItemColumns.DEFAULT);
        });
    m.add(reset);
    m.addSeparator();
    List<String> shown = shownKeys();
    for (Col c : available.values()) {
      JCheckBoxMenuItem it =
          new JCheckBoxMenuItem(c.title().isEmpty() ? "Photo" : c.title(), shown.contains(c.key()));
      it.addActionListener(
          a -> {
            List<String> keys = new ArrayList<>(shownKeys());
            if (it.isSelected()) {
              keys.add(c.key());
            } else if (keys.size() > 1) {
              keys.remove(c.key());
            }
            saveState(keys);
            setAvailable(available, keys);
          });
      m.add(it);
    }
    return m;
  }

  private void applyWidths() {
    for (int v = 0; v < table.getColumnCount(); v++) {
      TableColumn tc = table.getColumnModel().getColumn(v);
      String key = model.columns().get(tc.getModelIndex()).key();
      int w =
          UiState.getInt(
              stateKey + ".width." + key,
              dev.homelabinv.desktop.ui.Ui.px(
                  key.equals("photo") ? 30 : key.equals("name") ? 260 : 120));
      tc.setPreferredWidth(w);
    }
  }

  /** Remembers order and widths (call on screen hide / app exit). */
  public void saveState() {
    saveState(shownKeys());
  }

  private void saveState(List<String> keys) {
    UiState.putList(stateKey + ".columns", keys);
    for (int v = 0; v < table.getColumnCount(); v++) {
      TableColumn tc = table.getColumnModel().getColumn(v);
      UiState.putInt(
          stateKey + ".width." + model.columns().get(tc.getModelIndex()).key(), tc.getWidth());
    }
  }

  public List<ItemRow> selected() {
    List<ItemRow> out = new ArrayList<>();
    for (int r : table.getSelectedRows()) {
      out.add(model.row(table.convertRowIndexToModel(r)));
    }
    return out;
  }

  public void onOpen(Consumer<ItemRow> open) {
    table.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2 && table.getSelectedRow() >= 0) {
              open.accept(model.row(table.convertRowIndexToModel(table.getSelectedRow())));
            }
          }
        });
    table.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("ENTER"), "openItem");
    table
        .getActionMap()
        .put(
            "openItem",
            new javax.swing.AbstractAction() {
              @Override
              public void actionPerformed(java.awt.event.ActionEvent e) {
                if (table.getSelectedRow() >= 0) {
                  open.accept(model.row(table.convertRowIndexToModel(table.getSelectedRow())));
                }
              }
            });
  }
}
