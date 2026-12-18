package dev.homelabinv.desktop.components;

import java.awt.event.MouseEvent;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.table.TableModel;

/** The app's table: Mac mouse rules (SPEC-MENUS 5.6). Use it instead of {@link JTable}. */
public class HTable extends JTable {
  private static final long serialVersionUID = 1L;

  public HTable() {
    super();
  }

  public HTable(TableModel model) {
    super(model);
  }

  public HTable(Object[][] rows, Object[] columns) {
    super(rows, columns);
  }

  /** Enum values in Object columns show their readable names (FIXES F-16). */
  private static final javax.swing.table.TableCellRenderer CODES =
      dev.homelabinv.desktop.theme.Codes.cell(null);

  @Override
  public javax.swing.table.TableCellRenderer getDefaultRenderer(Class<?> columnClass) {
    if (columnClass == Object.class || (columnClass != null && columnClass.isEnum())) {
      return CODES;
    }
    return super.getDefaultRenderer(columnClass);
  }

  // FIXES F-18a: shared table look. Set up in addNotify, not the constructor (no this-escape).
  private boolean styled;
  private int hoverRow = -1;
  private String emptyText = "Nothing here yet";

  /** Text drawn in the middle of the table when it has no rows (e.g. "No items here yet"). */
  public void setEmptyText(String text) {
    emptyText = text;
    repaint();
  }

  public String emptyText() {
    return emptyText;
  }

  // FIXES F-18b pass 2: short columns (tags, codes, dates, statuses) are never cut off. After
  // the rows change, each column's minimum width becomes what its header and first rows need,
  // capped at 180 px (scaled), so long text still shrinks with an ellipsis. When those minimums
  // don't fit, the columns shrink to them and the table scrolls sideways.
  private boolean fitQueued;

  @Override
  public void tableChanged(javax.swing.event.TableModelEvent e) {
    super.tableChanged(e);
    if (!fitQueued) {
      fitQueued = true;
      javax.swing.SwingUtilities.invokeLater(this::fitColumns);
    }
  }

  /** Sets every column's minimum width from its content (see above). */
  public void fitColumns() {
    fitQueued = false;
    if (getAutoResizeMode() == AUTO_RESIZE_OFF || getColumnModel() == null) {
      return;
    }
    int cap = dev.homelabinv.desktop.ui.Ui.px(180);
    int pad = dev.homelabinv.desktop.ui.Ui.S8;
    int rows = Math.min(getRowCount(), 50);
    javax.swing.table.TableColumnModel cm = getColumnModel();
    for (int v = 0; v < cm.getColumnCount(); v++) {
      javax.swing.table.TableColumn tc = cm.getColumn(v);
      int need = 0;
      javax.swing.table.TableCellRenderer hr =
          tc.getHeaderRenderer() != null
              ? tc.getHeaderRenderer()
              : getTableHeader() == null ? null : getTableHeader().getDefaultRenderer();
      if (hr != null) {
        need =
            hr.getTableCellRendererComponent(this, tc.getHeaderValue(), false, false, -1, v)
                .getPreferredSize()
                .width;
      }
      for (int r = 0; r < rows; r++) {
        need =
            Math.max(need, prepareRenderer(getCellRenderer(r, v), r, v).getPreferredSize().width);
      }
      int min = Math.min(need + pad, cap);
      if (min <= tc.getMaxWidth()) {
        tc.setMinWidth(min);
      }
    }
    revalidate();
  }

  @Override
  public boolean getScrollableTracksViewportWidth() {
    if (getAutoResizeMode() == AUTO_RESIZE_OFF) {
      return false;
    }
    if (!(getParent() instanceof javax.swing.JViewport vp)) {
      return super.getScrollableTracksViewportWidth();
    }
    int min = 0;
    for (int v = 0; v < getColumnModel().getColumnCount(); v++) {
      min += getColumnModel().getColumn(v).getMinWidth();
    }
    return min <= vp.getWidth();
  }

  @Override
  public java.awt.Dimension getPreferredSize() {
    java.awt.Dimension d = super.getPreferredSize();
    if (getAutoResizeMode() != AUTO_RESIZE_OFF
        && getParent() instanceof javax.swing.JViewport vp
        && !getScrollableTracksViewportWidth()) {
      // scrolling sideways: as wide as the minimums, not the (wider) preferred widths
      int min = 0;
      for (int v = 0; v < getColumnModel().getColumnCount(); v++) {
        min += getColumnModel().getColumn(v).getMinWidth();
      }
      d.width = Math.max(min, vp.getWidth());
    }
    return d;
  }

  /** The row height: 28 px at the default font size, scaled with the font. */
  public static int defaultRowHeight() {
    return Math.round(28 * dev.homelabinv.desktop.ui.Ui.bodySize() / 13f);
  }

  @Override
  public void addNotify() {
    super.addNotify();
    installLook();
  }

  // FIXES F-12: every table sorts by header click unless it sorts in SQL or its order is content
  private boolean sortable = true;

  /**
   * Turns off the built-in sorter: for the Items table (sorted in SQL, SPEC 10.3) and lists whose
   * order is the content (category fields with Up/Down). Call before the table is shown.
   */
  public void setSortable(boolean on) {
    sortable = on;
    if (!on && getRowSorter() instanceof HRowSorter) {
      setRowSorter(null);
    }
  }

  public boolean isSortable() {
    return sortable;
  }

  private java.util.function.IntPredicate cutRows = r -> false;

  /** SPEC-MENUS 6.3: model rows shown dimmed and in italics (cut, waiting for a paste). */
  public void setCutRows(java.util.function.IntPredicate modelRowCut) {
    cutRows = modelRowCut == null ? r -> false : modelRowCut;
    repaint();
  }

  /** The selected row in model coordinates, or -1. Use this, never getSelectedRow, for data. */
  public int selectedModelRow() {
    int r = getSelectedRow();
    return r < 0 ? -1 : convertRowIndexToModel(r);
  }

  /** The selected rows in model coordinates. */
  public int[] selectedModelRows() {
    int[] v = getSelectedRows();
    int[] m = new int[v.length];
    for (int i = 0; i < v.length; i++) {
      m[i] = convertRowIndexToModel(v[i]);
    }
    return m;
  }

  /** Installs the sorter (once shown, or from tests). */
  public final void installSorter() {
    if (!sortable) {
      return;
    }
    if (!(getRowSorter() instanceof HRowSorter)
        && (getRowSorter() == null
            || getRowSorter().getClass() == javax.swing.table.TableRowSorter.class)) {
      setAutoCreateRowSorter(false);
      HRowSorter<javax.swing.table.TableModel> s = new HRowSorter<>(getModel());
      setRowSorter(s);
      if (getName() != null) {
        s.remember("sort." + getName());
      }
    }
  }

  @Override
  public void setModel(javax.swing.table.TableModel model) {
    boolean had = getRowSorter() instanceof HRowSorter;
    super.setModel(model);
    if (had && sortable) {
      HRowSorter<javax.swing.table.TableModel> s = new HRowSorter<>(model);
      setRowSorter(s);
      if (getName() != null) {
        s.remember("sort." + getName());
      }
    }
  }

  /** Applies the shared look once; called when the table is first shown. */
  public final void installLook() {
    if (styled) {
      return;
    }
    styled = true;
    installSorter();
    if (getTableHeader() != null) {
      getTableHeader()
          .addMouseListener(
              new java.awt.event.MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                  // Shift+click adds a sort column; the header's own handler sorts on click
                  if (getRowSorter() instanceof HRowSorter<?> s) {
                    s.setAdding(e.isShiftDown());
                  }
                  headerMenu(e);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                  headerMenu(e);
                }
              });
    }
    if (getRowHeight() < defaultRowHeight()) {
      setRowHeight(defaultRowHeight());
    }
    setShowGrid(false);
    setIntercellSpacing(new java.awt.Dimension(0, 0));
    setFillsViewportHeight(true);
    java.awt.event.MouseAdapter hover =
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseMoved(MouseEvent e) {
            setHover(rowAtPoint(e.getPoint()));
          }

          @Override
          public void mouseExited(MouseEvent e) {
            setHover(-1);
          }
        };
    addMouseMotionListener(hover);
    addMouseListener(hover);
  }

  /** Columns hidden from the header menu, by model index, to put back in order. */
  private final java.util.Map<Integer, javax.swing.table.TableColumn> hiddenColumns =
      new java.util.TreeMap<>();

  /**
   * SPEC-MENUS 7.6: right-click on the header gives Columns ▸ (checkboxes) and Reset Columns.
   * Tables with their own column picker (the Items table) set the client property {@code
   * hlinv.ownHeaderMenu}.
   */
  private void headerMenu(MouseEvent e) {
    if (!e.isPopupTrigger() || Boolean.TRUE.equals(getClientProperty("hlinv.ownHeaderMenu"))) {
      return;
    }
    javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
    m.setName("headerPopup");
    javax.swing.JMenu cols = new javax.swing.JMenu("Columns");
    for (int mi = 0; mi < getModel().getColumnCount(); mi++) {
      int modelIndex = mi;
      boolean shown = !hiddenColumns.containsKey(mi);
      javax.swing.JCheckBoxMenuItem it =
          new javax.swing.JCheckBoxMenuItem(getModel().getColumnName(mi), shown);
      it.setEnabled(!shown || getColumnCount() > 1);
      it.addActionListener(a -> setColumnShown(modelIndex, it.isSelected()));
      cols.add(it);
    }
    m.add(cols);
    javax.swing.JMenuItem reset = new javax.swing.JMenuItem("Reset Columns");
    reset.addActionListener(a -> resetColumns());
    m.add(reset);
    m.show(e.getComponent(), e.getX(), e.getY());
  }

  /** Hides or shows the column with this model index. */
  public void setColumnShown(int modelIndex, boolean shown) {
    javax.swing.table.TableColumnModel cm = getColumnModel();
    if (!shown) {
      for (int v = 0; v < cm.getColumnCount(); v++) {
        if (cm.getColumn(v).getModelIndex() == modelIndex && cm.getColumnCount() > 1) {
          hiddenColumns.put(modelIndex, cm.getColumn(v));
          cm.removeColumn(cm.getColumn(v));
          return;
        }
      }
    } else if (hiddenColumns.containsKey(modelIndex)) {
      cm.addColumn(hiddenColumns.remove(modelIndex));
      int at = 0;
      for (int v = 0; v < cm.getColumnCount() - 1; v++) {
        if (cm.getColumn(v).getModelIndex() < modelIndex) {
          at = v + 1;
        }
      }
      cm.moveColumn(cm.getColumnCount() - 1, at);
    }
  }

  /** Every column back, in the model's order. */
  public void resetColumns() {
    for (Integer mi : new java.util.ArrayList<>(hiddenColumns.keySet())) {
      setColumnShown(mi, true);
    }
    javax.swing.table.TableColumnModel cm = getColumnModel();
    for (int target = 0; target < cm.getColumnCount(); target++) {
      int smallest = target;
      for (int v = target; v < cm.getColumnCount(); v++) {
        if (cm.getColumn(v).getModelIndex() < cm.getColumn(smallest).getModelIndex()) {
          smallest = v;
        }
      }
      if (smallest != target) {
        cm.moveColumn(smallest, target);
      }
    }
  }

  private void setHover(int row) {
    if (row != hoverRow) {
      hoverRow = row;
      repaint();
    }
  }

  int hoverRow() {
    return hoverRow;
  }

  @Override
  public java.awt.Component prepareRenderer(
      javax.swing.table.TableCellRenderer renderer, int row, int column) {
    java.awt.Component c = super.prepareRenderer(renderer, row, column);
    if (!isRowSelected(row)) {
      java.awt.Color bg =
          row == hoverRow
              ? dev.homelabinv.desktop.ui.Tokens.HOVER.color()
              : row % 2 == 1
                  ? dev.homelabinv.desktop.ui.Tokens.SURFACE_ALT.color()
                  : dev.homelabinv.desktop.ui.Tokens.SURFACE.color();
      c.setBackground(bg);
      if (c instanceof javax.swing.JComponent jc) {
        jc.setOpaque(true);
      }
    }
    // null until this class's fields are set: the renderer can run first (fitColumns is queued
    // from the constructor, and a table built off the event thread races it)
    if (cutRows != null && cutRows.test(convertRowIndexToModel(row))) {
      c.setFont(c.getFont().deriveFont(java.awt.Font.ITALIC));
      c.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
    } else if (!isRowSelected(row) && c.getFont() != null && c.getFont().isItalic()) {
      c.setFont(getFont());
    }
    if (c instanceof javax.swing.JLabel l) {
      Object v = getValueAt(row, column);
      // the default renderer is shared by all cells: numbers right, everything else back to
      // leading (a renderer that wants its own alignment sets client property hlinv.align)
      if (v instanceof Number) {
        l.setHorizontalAlignment(javax.swing.SwingConstants.RIGHT);
      } else if (l.getClientProperty("hlinv.align") == null
          && l.getHorizontalAlignment() != javax.swing.SwingConstants.LEADING) {
        l.setHorizontalAlignment(javax.swing.SwingConstants.LEADING);
      }
      if (l.getBorder() == null
          || l.getBorder() instanceof javax.swing.border.EmptyBorder
          || l.getBorder() instanceof javax.swing.plaf.UIResource) {
        l.setBorder(javax.swing.BorderFactory.createEmptyBorder(0, 8, 0, 8));
      }
    }
    return c;
  }

  /** Cells whose text does not fit show the whole text as a tooltip. */
  @Override
  public String getToolTipText(MouseEvent e) {
    String own = super.getToolTipText(e);
    if (own != null) {
      return own;
    }
    int row = rowAtPoint(e.getPoint());
    int col = columnAtPoint(e.getPoint());
    if (row < 0 || col < 0) {
      return null;
    }
    java.awt.Component c = prepareRenderer(getCellRenderer(row, col), row, col);
    if (c instanceof javax.swing.JLabel l && l.getText() != null && !l.getText().isEmpty()) {
      int width = getCellRect(row, col, false).width;
      if (l.getPreferredSize().width > width) {
        return l.getText();
      }
    }
    return null;
  }

  @Override
  protected void paintComponent(java.awt.Graphics g) {
    super.paintComponent(g);
    if (getRowCount() == 0 && emptyText != null && !emptyText.isEmpty()) {
      java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
      g2.setRenderingHint(
          java.awt.RenderingHints.KEY_TEXT_ANTIALIASING,
          java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g2.setColor(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
      g2.setFont(getFont());
      java.awt.FontMetrics fm = g2.getFontMetrics();
      java.awt.Rectangle r = getVisibleRect();
      g2.drawString(
          emptyText,
          r.x + (r.width - fm.stringWidth(emptyText)) / 2,
          r.y + Math.max(48, r.height / 3));
      g2.dispose();
    }
  }

  /**
   * A right-click on a row outside the selection selects that row first and focuses the table, so
   * the context menu acts on the clicked row (FIXES F-12) on every platform.
   */
  private void selectUnderPopup(MouseEvent e) {
    if (e.getID() != MouseEvent.MOUSE_PRESSED
        || !(e.isPopupTrigger() || javax.swing.SwingUtilities.isRightMouseButton(e))) {
      return;
    }
    int row = rowAtPoint(e.getPoint());
    if (row >= 0 && !isRowSelected(row)) {
      setRowSelectionInterval(row, row);
    }
    requestFocusInWindow();
  }

  /** Swing asks this right before it shows the component popup menu: select the row first. */
  @Override
  public java.awt.Point getPopupLocation(MouseEvent e) {
    if (e != null) {
      int row = rowAtPoint(e.getPoint());
      if (row >= 0 && !isRowSelected(row)) {
        setRowSelectionInterval(row, row);
      }
      requestFocusInWindow();
    }
    return super.getPopupLocation(e);
  }

  @Override
  protected void processMouseEvent(MouseEvent e) {
    selectUnderPopup(e);
    if (!MacMouse.isMacCtrlClick(e)) {
      super.processMouseEvent(e);
      return;
    }
    int row = rowAtPoint(e.getPoint());
    MacMouse.handle(
        row,
        getSelectedRows(),
        () -> super.processMouseEvent(e),
        rows -> {
          ListSelectionModel sm = getSelectionModel();
          sm.setValueIsAdjusting(true);
          try {
            clearSelection();
            for (int r : rows) {
              if (r >= 0 && r < getRowCount()) {
                addRowSelectionInterval(r, r);
              }
            }
          } finally {
            sm.setValueIsAdjusting(false);
          }
        });
  }
}
