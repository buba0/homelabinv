package dev.homelabinv.desktop.transfer;

import java.awt.Toolkit;
import java.awt.datatransfer.Transferable;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.TransferHandler;
import javax.swing.table.TableCellRenderer;

/**
 * Copy from any table (SPEC-MENUS 6.1): tab-separated text with a header line of the visible column
 * names, in on-screen order, plus the same cells as an HTML table so spreadsheets keep the columns.
 * Values are copied as shown on screen; numbers use the system locale's decimal separator.
 */
public class RowTransferHandler extends TransferHandler {
  private static final long serialVersionUID = 1L;

  @Override
  public int getSourceActions(JComponent c) {
    return COPY;
  }

  @Override
  protected Transferable createTransferable(JComponent c) {
    return c instanceof JTable t && t.getSelectedRowCount() > 0
        ? rows(t, t.getSelectedRows())
        : null;
  }

  /** Puts the selected rows of {@code t} on the system clipboard (Edit → Copy Special → Rows). */
  public static void copyRows(JTable t) {
    TextAndHtml rows = rows(t, t.getSelectedRows());
    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(rows, null);
  }

  /** The cell under the context menu (Copy Cell, SPEC-MENUS 6.1): plain text only. */
  public static void copyCell(JTable t, int viewRow, int viewCol) {
    String s = shown(t, viewRow, viewCol);
    Toolkit.getDefaultToolkit()
        .getSystemClipboard()
        .setContents(new java.awt.datatransfer.StringSelection(s), null);
  }

  /** TSV + HTML of {@code viewRows}. */
  public static TextAndHtml rows(JTable t, int[] viewRows) {
    List<String> header = new ArrayList<>();
    for (int c = 0; c < t.getColumnCount(); c++) {
      header.add(t.getColumnName(c));
    }
    List<List<String>> rows = new ArrayList<>();
    for (int r : viewRows) {
      List<String> row = new ArrayList<>();
      for (int c = 0; c < t.getColumnCount(); c++) {
        row.add(shown(t, r, c));
      }
      rows.add(row);
    }
    return TextAndHtml.table(header, rows);
  }

  /** What the cell shows: the renderer's text when it is a label, else a formatted value. */
  public static String shown(JTable t, int viewRow, int viewCol) {
    Object v = t.getValueAt(viewRow, viewCol);
    TableCellRenderer r = t.getCellRenderer(viewRow, viewCol);
    java.awt.Component comp = r.getTableCellRendererComponent(t, v, false, false, viewRow, viewCol);
    if (comp instanceof javax.swing.JLabel l && l.getText() != null && !(v instanceof Number)) {
      String s = l.getText();
      return s.startsWith("<html>") ? s.replaceAll("<[^>]*>", "").trim() : s;
    }
    return format(v);
  }

  static String format(Object v) {
    if (v == null) {
      return "";
    }
    if (v instanceof Number n && !(v instanceof Integer || v instanceof Long)) {
      NumberFormat nf = NumberFormat.getNumberInstance(Locale.getDefault());
      nf.setGroupingUsed(false);
      nf.setMaximumFractionDigits(6);
      return nf.format(n);
    }
    if (v instanceof LocalDate d) {
      return d.toString();
    }
    if (v instanceof TemporalAccessor ta) {
      return ta.toString();
    }
    return v.toString();
  }
}
