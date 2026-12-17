package dev.homelabinv.desktop.transfer;

import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.IntFunction;
import javax.swing.JComponent;
import javax.swing.JTable;

/**
 * The one transfer handler of item lists (SPEC-MENUS 6.1, 6.3): Copy and Cut put the visible rows
 * (text + HTML) and the item ids on the clipboard; Cut marks the items instead of removing them.
 * Paste and drops are handed to the list's {@link Target}: items onto a row (Put Into) or onto the
 * list's location, text onto the list (codes to filter, a table to import).
 */
public class ItemTransferHandler extends RowTransferHandler {
  private static final long serialVersionUID = 1L;

  /** What the list does with pasted or dropped things. */
  public interface Target {
    /**
     * Items pasted or dropped. {@code row} is the view row dropped on or the selected row for a
     * paste (-1 = the list itself); {@code cut} is true after Cut or for a drag.
     */
    boolean items(JTable table, List<UUID> ids, int row, boolean cut, boolean drop);

    /** Plain text pasted into the list (not a field). False = not handled. */
    default boolean text(JTable table, String text) {
      return false;
    }
  }

  private final IntFunction<UUID> idAtModelRow;
  private final Target target;
  private boolean toClipboard;

  public ItemTransferHandler(IntFunction<UUID> idAtModelRow, Target target) {
    this.idAtModelRow = idAtModelRow;
    this.target = target;
  }

  @Override
  public int getSourceActions(JComponent c) {
    return COPY_OR_MOVE;
  }

  /** The ids of the selected rows, in view order. */
  public List<UUID> selectedIds(JTable t) {
    List<UUID> ids = new ArrayList<>();
    for (int r : t.getSelectedRows()) {
      UUID id = idAtModelRow.apply(t.convertRowIndexToModel(r));
      if (id != null) {
        ids.add(id);
      }
    }
    return ids;
  }

  @Override
  protected Transferable createTransferable(JComponent c) {
    if (!(c instanceof JTable t) || t.getSelectedRowCount() == 0) {
      return null;
    }
    List<UUID> ids = selectedIds(t);
    return ids.isEmpty() ? null : new ItemSelection(rows(t, t.getSelectedRows()), ids);
  }

  @Override
  public void exportToClipboard(JComponent comp, Clipboard clip, int action) {
    toClipboard = true;
    try {
      super.exportToClipboard(comp, clip, action);
    } finally {
      toClipboard = false;
    }
  }

  @Override
  protected void exportDone(JComponent source, Transferable data, int action) {
    if (toClipboard && data instanceof ItemSelection s) {
      ItemClipboard.set(s.ids(), action == MOVE);
    }
  }

  @Override
  public boolean canImport(TransferSupport s) {
    if (target == null) {
      return false;
    }
    if (s.isDataFlavorSupported(ItemSelection.FLAVOR)) {
      return true;
    }
    return !s.isDrop() && s.isDataFlavorSupported(DataFlavor.stringFlavor);
  }

  @Override
  public boolean importData(TransferSupport s) {
    if (!canImport(s) || !(s.getComponent() instanceof JTable t)) {
      return false;
    }
    List<UUID> ids = ItemSelection.idsOf(s.getTransferable());
    if (!ids.isEmpty()) {
      int row;
      if (s.isDrop()) {
        row = ((JTable.DropLocation) s.getDropLocation()).getRow();
        if (row >= 0 && ids.contains(idAtModelRow.apply(t.convertRowIndexToModel(row)))) {
          return false; // dropped onto itself
        }
      } else {
        row = t.getSelectedRowCount() == 1 ? t.getSelectedRow() : -1;
      }
      boolean cut = s.isDrop() || ItemClipboard.cut();
      return target.items(t, ids, row, cut, s.isDrop());
    }
    try {
      String text = (String) s.getTransferable().getTransferData(DataFlavor.stringFlavor);
      return text != null && target.text(t, text);
    } catch (java.awt.datatransfer.UnsupportedFlavorException | java.io.IOException e) {
      return false;
    }
  }

  /** The item id of a model row (for menus that act on the clicked row). */
  public UUID idAt(int modelRow) {
    return idAtModelRow.apply(modelRow);
  }
}
