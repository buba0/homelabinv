package dev.homelabinv.desktop.transfer;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Items on the clipboard or in a drag (SPEC-MENUS 6.1/6.3): the visible rows as text and an HTML
 * table for other apps, plus the item ids in a JVM-local flavor that never leaves HomelabInv.
 */
public final class ItemSelection extends TextAndHtml {
  /** The ids of the items. */
  public record Ids(List<UUID> ids) {}

  public static final DataFlavor FLAVOR;

  static {
    try {
      FLAVOR =
          new DataFlavor(DataFlavor.javaJVMLocalObjectMimeType + ";class=" + Ids.class.getName());
    } catch (ClassNotFoundException e) {
      throw new IllegalStateException(e);
    }
  }

  private final Ids ids;

  public ItemSelection(TextAndHtml shown, List<UUID> ids) {
    super(shown.text(), shown.html());
    this.ids = new Ids(List.copyOf(ids));
  }

  public List<UUID> ids() {
    return ids.ids();
  }

  /** The item ids in {@code t}, or an empty list. */
  public static List<UUID> idsOf(Transferable t) {
    if (t == null || !t.isDataFlavorSupported(FLAVOR)) {
      return List.of();
    }
    try {
      return ((Ids) t.getTransferData(FLAVOR)).ids();
    } catch (UnsupportedFlavorException | java.io.IOException e) {
      return List.of();
    }
  }

  @Override
  public DataFlavor[] getTransferDataFlavors() {
    List<DataFlavor> out = new ArrayList<>();
    out.add(FLAVOR);
    out.addAll(List.of(super.getTransferDataFlavors()));
    return out.toArray(DataFlavor[]::new);
  }

  @Override
  public boolean isDataFlavorSupported(DataFlavor f) {
    return FLAVOR.equals(f) || super.isDataFlavorSupported(f);
  }

  @Override
  public Object getTransferData(DataFlavor f) throws UnsupportedFlavorException {
    return FLAVOR.equals(f) ? ids : super.getTransferData(f);
  }
}
