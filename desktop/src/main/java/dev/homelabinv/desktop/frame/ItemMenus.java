package dev.homelabinv.desktop.frame;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.service.ItemFacts;
import dev.homelabinv.desktop.actions.ActionRegistry;
import dev.homelabinv.desktop.actions.Selection;
import dev.homelabinv.desktop.actions.SelectionBus;
import dev.homelabinv.desktop.transfer.RowTransferHandler;
import dev.homelabinv.desktop.transfer.TextAndHtml;
import dev.homelabinv.desktop.util.Background;
import java.awt.Component;
import java.awt.Point;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTable;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

/**
 * The item context menu (SPEC-MENUS 7.3) with the Copy ▸ submenu (FIXES F-13). Every entry but the
 * Copy ▸ fields is the shared action from the registry, so shortcuts and enabled rules match the
 * menu bar. Installed on every item list: the Items table, a location's items, the rack view, the
 * item screen's title.
 */
public final class ItemMenus {
  private static final int PREVIEW = 40;

  private ItemMenus() {}

  /**
   * Installs the menu on an item table. Right-clicking an unselected row selects only it; inside
   * the selection keeps it. Shift+F10 and the Menu key open it at the selected row.
   */
  public static void install(JTable t, Supplier<List<Item>> selected) {
    t.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent e) {
            if (t.rowAtPoint(e.getPoint()) < 0) {
              t.clearSelection(); // the empty area: a paste goes to the list's location
              t.requestFocusInWindow();
            }
            maybe(e);
          }

          @Override
          public void mouseReleased(MouseEvent e) {
            maybe(e);
          }

          private void maybe(MouseEvent e) {
            if (!e.isPopupTrigger()) {
              return;
            }
            int row = t.rowAtPoint(e.getPoint());
            int col = t.columnAtPoint(e.getPoint());
            if (row >= 0 && !t.isRowSelected(row)) {
              t.setRowSelectionInterval(row, row);
            }
            t.requestFocusInWindow();
            show(t, e.getX(), e.getY(), selected.get(), cell(t, row, col), row, col);
          }
        });
    Runnable fromKeys =
        () -> {
          int row = t.getSelectedRow();
          int col = Math.max(0, t.getSelectedColumn());
          java.awt.Rectangle r =
              row >= 0 ? t.getCellRect(row, col, true) : new java.awt.Rectangle(8, 8, 0, 0);
          show(t, r.x + 8, r.y + r.height, selected.get(), cell(t, row, col), row, col);
        };
    bindMenuKeys(t, fromKeys);
    bindEscClearsCut(t);
  }

  /**
   * SPEC-MENUS 6.3: Esc ends a cut. Disabled (so Esc keeps its usual meaning) when nothing is cut.
   */
  public static void bindEscClearsCut(JComponent c) {
    c.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke("ESCAPE"), "hlinv.uncut");
    c.getActionMap()
        .put(
            "hlinv.uncut",
            new javax.swing.AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public boolean isEnabled() {
                return dev.homelabinv.desktop.transfer.ItemClipboard.cut();
              }

              @Override
              public void actionPerformed(java.awt.event.ActionEvent e) {
                dev.homelabinv.desktop.transfer.ItemClipboard.clear();
              }
            });
  }

  /** Shift+F10 and the Menu key (Windows/Linux) open a context menu from the keyboard. */
  public static void bindMenuKeys(JComponent c, Runnable open) {
    c.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke("shift F10"), "hlinv.menu");
    c.getInputMap(JComponent.WHEN_FOCUSED)
        .put(KeyStroke.getKeyStroke("CONTEXT_MENU"), "hlinv.menu");
    c.getActionMap()
        .put(
            "hlinv.menu",
            new javax.swing.AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(java.awt.event.ActionEvent e) {
                open.run();
              }
            });
  }

  private static String cell(JTable t, int row, int col) {
    return row < 0 || col < 0 ? null : RowTransferHandler.shown(t, row, col);
  }

  /** Client property on a table: a {@link CellMenu} that adds filter entries for a cell. */
  public static final String CELL_MENU = "hlinv.cellMenu";

  /** Adds entries for the cell at model (row, col); true when it added any. */
  @FunctionalInterface
  public interface CellMenu {
    boolean add(JPopupMenu m, int modelRow, int modelCol);
  }

  /** Builds and shows the menu for {@code items} at (x, y) in {@code c}. */
  public static JPopupMenu show(
      Component c, int x, int y, List<Item> items, String cellText, int row, int col) {
    MainFrame f = MainFrame.instance();
    if (f == null) {
      return null;
    }
    if (!items.isEmpty() && !(c instanceof JTable)) {
      SelectionBus.publish(Selection.items(items)); // the rack view and headers have no table
    } else {
      f.publishSelection();
    }
    ActionRegistry r = f.actions();
    r.refreshNow();
    JPopupMenu m = new JPopupMenu();
    m.setName("itemPopup");
    // FILTERS 2.3: the list adds Show only / Hide / Filter by <column>… for the clicked cell
    if (c instanceof JTable t
        && row >= 0
        && col >= 0
        && t.getClientProperty(CELL_MENU) instanceof CellMenu cm) {
      if (cm.add(m, t.convertRowIndexToModel(row), t.convertColumnIndexToModel(col))) {
        m.addSeparator();
      }
    }
    add(m, r, "item.open");
    m.addSeparator();
    for (String id :
        List.of(
            "item.edit",
            "item.duplicate",
            "item.move",
            "item.status",
            "item.putInto",
            "item.takeOut",
            "item.lend",
            "item.stock")) {
      add(m, r, id);
    }
    m.addSeparator();
    add(m, r, "item.note");
    add(m, r, "item.attach");
    JMenu tags = new JMenu("Tags");
    tags.add(new JMenuItem(r.get("item.addTag")));
    tags.add(new JMenuItem(r.get("item.removeTag")));
    m.add(tags);
    add(m, r, "item.link"); // FIXES F-04
    m.addSeparator();
    add(m, r, "edit.cut");
    add(m, r, "edit.copy");
    if (c instanceof JTable t && row >= 0 && col >= 0) {
      JMenuItem cell = new JMenuItem("Copy Cell");
      cell.addActionListener(e -> RowTransferHandler.copyCell(t, row, col));
      m.add(cell);
    }
    m.add(copyMenu(c instanceof JTable t ? t : null, items, cellText));
    add(m, r, "edit.paste");
    m.addSeparator();
    add(m, r, "file.print");
    m.add(labelMenu(r)); // LABEL-REASSIGN.md 4.1, SPEC-MENUS 7.3
    m.addSeparator();
    add(m, r, "item.showLocation");
    add(m, r, "item.history");
    m.addSeparator();
    add(m, r, "edit.delete");
    m.show(c, x, y);
    return m;
  }

  /** The Label ▸ submenu, the same as Item → Label ▸ in the menu bar. */
  static JMenu labelMenu(ActionRegistry r) {
    JMenu label = new JMenu("Label");
    label.setName("labelMenu");
    String[][] groups = {
      {"item.label.give", "item.label.put"},
      {"item.label.print", "item.label.markPrinted", "item.label.markMissing"},
      {"item.label.undoFill", "item.label.history"}
    };
    for (String[] g : groups) {
      if (label.getMenuComponentCount() > 0) {
        label.addSeparator();
      }
      for (String id : g) {
        if (r.has(id)) {
          label.add(new JMenuItem(r.get(id)));
        }
      }
    }
    return label;
  }

  private static void add(JPopupMenu m, ActionRegistry r, String id) {
    if (r.has(id)) {
      m.add(new JMenuItem(r.get(id)));
    }
  }

  // ---- FIXES F-13: Copy ▸ ----

  /**
   * The Copy ▸ submenu: the clicked cell, every field of the item(s) with a preview (loaded in the
   * background), everything as text / JSON / a row, and the list's rows.
   */
  public static JMenu copyMenu(JTable table, List<Item> items, String cellText) {
    JMenu m = new JMenu("Copy Special");
    m.setName("copyMenu");
    if (cellText != null && !cellText.isBlank()) {
      JMenuItem cell = new JMenuItem("Copy \"" + preview(cellText) + "\"");
      cell.setName("copyCellValue");
      cell.addActionListener(e -> put(cellText));
      m.add(cell);
      m.addSeparator();
    }
    if (items.isEmpty()) {
      m.add(disabled("No item selected"));
      return m;
    }
    JMenuItem loading = disabled("Loading fields…");
    m.add(loading);
    int insertAt = m.getMenuComponentCount() - 1;
    if (table != null) {
      m.addSeparator();
      if (table.getSelectedRowCount() > 1) {
        JMenuItem sel = new JMenuItem("Selected rows with header");
        sel.addActionListener(e -> RowTransferHandler.copyRows(table));
        m.add(sel);
      }
      JMenuItem all = new JMenuItem("All rows in this list");
      all.addActionListener(
          e -> {
            int[] rows = new int[table.getRowCount()];
            for (int i = 0; i < rows.length; i++) {
              rows[i] = i;
            }
            put(RowTransferHandler.rows(table, rows));
          });
      m.add(all);
    }
    MainFrame f = MainFrame.instance();
    Background.run(
        () -> new ItemFacts(f.ctx().db()).of(items.stream().map(Item::id).toList()),
        facts -> fill(m, insertAt, loading, table, facts),
        e -> loading.setText("Fields could not be loaded"));
    return m;
  }

  private static void fill(
      JMenu m, int at, JMenuItem loading, JTable table, List<ItemFacts.Facts> facts) {
    m.remove(loading);
    List<JMenuItem> add = new ArrayList<>(); // null = separator
    if (facts.isEmpty()) {
      add.add(disabled("No item"));
    } else {
      ItemFacts.Facts first = facts.get(0);
      boolean many = facts.size() > 1;
      for (ItemFacts.Fact fact : first.facts()) {
        List<String> values =
            facts.stream()
                .map(x -> x.get(fact.key()))
                .map(v -> v == null ? "" : v.display())
                .toList();
        boolean empty = values.stream().allMatch(String::isEmpty);
        String label =
            fact.label()
                + " — "
                + (empty ? "(empty)" : many ? values.size() + " values" : preview(values.get(0)));
        JMenuItem it = new JMenuItem(label);
        it.setName("copy." + fact.key());
        it.setEnabled(!empty);
        it.addActionListener(e -> put(String.join("\n", values)));
        add.add(it);
      }
      List<ItemFacts.Mac> macs = facts.stream().flatMap(x -> x.macs().stream()).toList();
      JMenu mac = new JMenu("MAC addresses");
      if (macs.isEmpty()) {
        mac.setEnabled(false);
        mac.setText("MAC addresses — (empty)");
      }
      for (ItemFacts.Mac x : macs) {
        JMenuItem it = new JMenuItem(x.iface() + " — " + x.mac());
        it.addActionListener(e -> put(x.mac()));
        mac.add(it);
      }
      add.add(mac);
      add.add(null);
      JMenuItem text = new JMenuItem("All fields as text");
      text.setName("copyAllText");
      text.addActionListener(
          e -> put(String.join("\n\n", facts.stream().map(ItemFacts.Facts::asText).toList())));
      add.add(text);
      JMenuItem json = new JMenuItem("All fields as JSON");
      json.addActionListener(
          e ->
              put(
                  facts.size() == 1
                      ? facts.get(0).asJson()
                      : "["
                          + String.join(",", facts.stream().map(ItemFacts.Facts::asJson).toList())
                          + "]"));
      add.add(json);
      if (table != null && table.getSelectedRowCount() > 0) {
        JMenuItem row = new JMenuItem("Row as tab-separated");
        row.addActionListener(
            e -> {
              String tsv = RowTransferHandler.rows(table, table.getSelectedRows()).text();
              int nl = tsv.indexOf('\n');
              put(nl < 0 ? tsv : tsv.substring(nl + 1).stripTrailing());
            });
        add.add(row);
      }
    }
    for (int i = 0; i < add.size(); i++) {
      if (add.get(i) == null) {
        m.insertSeparator(at + i);
      } else {
        m.insert(add.get(i), at + i);
      }
    }
    if (m.isPopupMenuVisible()) {
      m.getPopupMenu().pack();
      m.getPopupMenu().revalidate();
      m.getPopupMenu().repaint();
    }
  }

  private static JMenuItem disabled(String text) {
    JMenuItem it = new JMenuItem(text);
    it.setEnabled(false);
    return it;
  }

  private static String preview(String s) {
    String one = s.replace('\n', ' ').strip();
    return one.length() > PREVIEW ? one.substring(0, PREVIEW - 1) + "…" : one;
  }

  private static void put(String text) {
    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
  }

  private static void put(TextAndHtml t) {
    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(t, null);
  }

  /** Shows the menu for the item screen's title (right-click). */
  public static void installOnHeader(JComponent title, Supplier<Item> item) {
    title.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent e) {
            maybe(e);
          }

          @Override
          public void mouseReleased(MouseEvent e) {
            maybe(e);
          }

          private void maybe(MouseEvent e) {
            Item i = item.get();
            if (e.isPopupTrigger() && i != null) {
              Point p = e.getPoint();
              show(title, p.x, p.y, List.of(i), null, -1, -1);
            }
          }
        });
  }

  static boolean isRightClick(MouseEvent e) {
    return e.isPopupTrigger() || SwingUtilities.isRightMouseButton(e);
  }
}
