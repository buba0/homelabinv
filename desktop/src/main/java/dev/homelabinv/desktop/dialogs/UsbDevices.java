package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.print.DymoDeviceFinder.HidInfo;
import dev.homelabinv.core.print.DymoNotFoundException;
import dev.homelabinv.core.print.DymoUsb;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.desktop.components.HTable;
import dev.homelabinv.desktop.text.ValueArea;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Component;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import net.miginfocom.swing.MigLayout;

/**
 * FIXES B-01: the USB HID devices this machine can see (Printers → Detect…), and the "no DYMO
 * found" message with Show USB devices / Copy details instead of a stack trace.
 */
public final class UsbDevices {
  private UsbDevices() {}

  /**
   * Lists the HID devices; with {@code onPick}, a "Use this printer" button hands back the
   * connection string for the selected device.
   */
  public static void show(Component parent, Consumer<String> onPick) {
    Window owner = parent instanceof Window w ? w : SwingUtilities.getWindowAncestor(parent);
    Background.run(
        DymoUsb::list,
        list -> table(owner, list, onPick),
        e ->
            ErrorDialog.show(
                owner,
                new IllegalStateException(
                    "Can't list USB devices on this computer: " + e.getMessage(), e)));
  }

  static void table(Window owner, List<HidInfo> list, Consumer<String> onPick) {
    DefaultTableModel m =
        new DefaultTableModel(new Object[] {"Device", "Maker", "Vendor:Product", "Path"}, 0) {
          private static final long serialVersionUID = 1L;

          @Override
          public boolean isCellEditable(int r, int c) {
            return false;
          }
        };
    List<HidInfo> sorted =
        list.stream().sorted((a, b) -> Boolean.compare(b.dymo(), a.dymo())).toList();
    for (HidInfo d : sorted) {
      m.addRow(
          new Object[] {
            d.displayName(),
            d.manufacturer() == null ? "" : d.manufacturer(),
            String.format(Locale.ROOT, "%04x:%04x", d.vendorId(), d.productId()),
            d.path()
          });
    }
    HTable t = new HTable(m);
    t.setName("usbDevices");
    t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    JDialog d =
        new JDialog(
            owner, "USB devices on " + Actor.localHost(), JDialog.ModalityType.APPLICATION_MODAL);
    JPanel p = new JPanel(new MigLayout("insets 16, wrap 1", "[grow,fill]", "[][grow,fill][]"));
    long dymos = sorted.stream().filter(HidInfo::dymo).count();
    p.add(
        new JLabel(
            sorted.size()
                + " HID device(s), "
                + (dymos == 0 ? "no DYMO." : dymos + " from DYMO (listed first).")));
    p.add(new JScrollPane(t));
    JButton use = new JButton("Use this printer");
    JButton copy = new JButton("Copy details");
    JButton close = new JButton("Close");
    use.setVisible(onPick != null);
    use.setEnabled(false);
    t.getSelectionModel()
        .addListSelectionListener(
            e -> {
              int r = t.getSelectedRow();
              use.setEnabled(r >= 0 && sorted.get(t.convertRowIndexToModel(r)).dymo());
            });
    use.addActionListener(
        e -> {
          HidInfo h = sorted.get(t.convertRowIndexToModel(t.getSelectedRow()));
          onPick.accept(connectionFor(h, sorted));
          d.dispose();
        });
    copy.addActionListener(e -> copy(describe(sorted)));
    close.addActionListener(e -> d.dispose());
    p.add(use, "split 3, right, growx 0");
    p.add(copy, "growx 0");
    p.add(close, "growx 0");
    if (!sorted.isEmpty() && sorted.get(0).dymo()) {
      t.setRowSelectionInterval(0, 0);
    }
    d.setContentPane(p);
    d.setSize(Ui.size(760, 380));
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
  }

  /**
   * The connection for a picked device: {@code hid:auto} when it is the only DYMO, the model when
   * it is the only one of its model, else its exact path.
   */
  static String connectionFor(HidInfo h, List<HidInfo> all) {
    List<String> dymoDevices =
        all.stream().filter(HidInfo::dymo).map(UsbDevices::deviceKey).distinct().toList();
    if (dymoDevices.size() == 1) {
      return "hid:auto";
    }
    long sameModel =
        all.stream()
            .filter(x -> x.dymo() && x.productId() == h.productId())
            .map(UsbDevices::deviceKey)
            .distinct()
            .count();
    return sameModel <= 1 ? h.modelConnection() : h.pathConnection();
  }

  /**
   * One physical device can report several interfaces; its serial-less key is vendor:product + path
   * root.
   */
  static String deviceKey(HidInfo h) {
    String path = h.path() == null ? "" : h.path();
    return h.vendorId()
        + ":"
        + h.productId()
        + ":"
        + path.replaceAll("[:/&#]?(if|IF|mi_|MI_)[0-9a-fA-F]+.*$", "");
  }

  static String describe(List<HidInfo> list) {
    StringBuilder b = new StringBuilder("USB HID devices on " + Actor.localHost() + ":\n");
    for (HidInfo h : list) {
      b.append("  ").append(h).append('\n');
    }
    return b.toString();
  }

  static void copy(String s) {
    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null);
  }

  /** The "no DYMO found" message (FIXES B-01). */
  public static void notFound(Component parent, DymoNotFoundException e) {
    Window owner = parent instanceof Window w ? w : SwingUtilities.getWindowAncestor(parent);
    JDialog d = new JDialog(owner, "Label maker not found", JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("dymoNotFound");
    JPanel p = new JPanel(new MigLayout("insets 16, wrap 1", "[grow,fill,460]", "[grow,fill][]"));
    ValueArea text = new ValueArea(e.getMessage());
    p.add(text);
    JButton devices = new JButton("Show USB devices");
    JButton copy = new JButton("Copy details");
    JButton close = new JButton("Close");
    devices.addActionListener(a -> table(d, e.devices(), null));
    copy.addActionListener(a -> copy(e.getMessage() + "\n\n" + describe(e.devices())));
    close.addActionListener(a -> d.dispose());
    p.add(devices, "split 3, right, growx 0");
    p.add(copy, "growx 0");
    p.add(close, "growx 0");
    d.setContentPane(p);
    d.getRootPane().setDefaultButton(close);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
  }
}
