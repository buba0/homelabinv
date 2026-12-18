package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.service.PurchaseService;
import dev.homelabinv.core.service.PurchaseService.Purchase;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Rows;
import dev.homelabinv.desktop.dialogs.PurchaseDialog;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.time.LocalDate;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import net.miginfocom.swing.MigLayout;

/** Purchases (SPEC 8.1): date, vendor, order no., items, total, received; filters; new purchase. */
public final class PurchasesScreen implements Screen {
  private final AppContext ctx;
  private final PurchaseService ps;
  private final JPanel panel =
      new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow,fill][]"));
  private final Rows<Purchase> rows =
      new Rows<>(
          List.of("Date", "Vendor", "Order no.", "Items", "Total", "Received"),
          p ->
              new Object[] {
                p.orderDate(),
                p.vendorName() == null ? "" : p.vendorName(),
                p.orderNumber() == null ? "" : p.orderNumber(),
                p.lineCount(),
                p.total().stripTrailingZeros().toPlainString() + " " + p.currency(),
                p.receivedDate() == null ? "no" : p.receivedDate().toString()
              });
  private final JTable table = rows.table("purchasesTable", false);
  private final JTextField vendor = new JTextField(12);
  private final JTextField year = new JTextField(5);
  private final JCheckBox unreceived = new JCheckBox("Not received");

  public PurchasesScreen(AppContext ctx) {
    this.ctx = ctx;
    this.ps = new PurchaseService(ctx.db());
    JButton filter = new JButton("Filter");
    filter.addActionListener(e -> refresh());
    unreceived.addActionListener(e -> refresh());
    JButton clear =
        dev.homelabinv.desktop.components.ClearFilters.button(
            "purchasesClearFilters",
            () -> {
              vendor.setText("");
              year.setText("");
              unreceived.setSelected(false);
              refresh();
            });
    dev.homelabinv.desktop.components.ClearFilters.showWhen(
        clear,
        () -> !vendor.getText().isBlank() || !year.getText().isBlank() || unreceived.isSelected(),
        vendor,
        year,
        unreceived);
    panel.add(new JLabel("Vendor"), "split 7, growx 0");
    panel.add(vendor, "growx 0");
    panel.add(new JLabel("Year"), "growx 0");
    panel.add(year, "growx 0");
    panel.add(unreceived, "growx 0");
    panel.add(filter, "growx 0");
    panel.add(clear, "growx 0, hidemode 2");
    panel.add(new JScrollPane(table));
    JButton add = new JButton("New purchase…");
    add.setName("newPurchase");
    add.setEnabled(ctx.can(Action.EDIT_PURCHASES));
    add.addActionListener(
        e -> {
          if (PurchaseDialog.create(SwingUtilities.getWindowAncestor(panel), ctx)) {
            refresh();
          }
        });
    JButton recv = new JButton("Mark received…");
    recv.setEnabled(ctx.can(Action.EDIT_PURCHASES));
    recv.addActionListener(e -> receive());
    JButton open = new JButton("Lines…");
    open.addActionListener(e -> showLines());
    table.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            if (e.getClickCount() == 2) {
              showLines();
            }
          }
        });
    panel.add(add, "split 3, growx 0");
    panel.add(recv, "growx 0");
    panel.add(open, "growx 0");
  }

  private void receive() {
    Purchase p = rows.at(table);
    if (p == null) {
      return;
    }
    String d =
        JOptionPane.showInputDialog(panel, "Received on (YYYY-MM-DD):", LocalDate.now().toString());
    if (d == null) {
      return;
    }
    LocalDate date;
    try {
      date = LocalDate.parse(d.trim());
    } catch (java.time.format.DateTimeParseException ex) {
      JOptionPane.showMessageDialog(panel, "Use YYYY-MM-DD.");
      return;
    }
    boolean items =
        JOptionPane.showConfirmDialog(
                panel, "Move its ordered items to received?", "Received", JOptionPane.YES_NO_OPTION)
            == JOptionPane.YES_OPTION;
    Background.run(
        () -> ps.receive(ctx.actor(), p.id(), date, items),
        list -> {
          refresh();
          if (items) {
            JOptionPane.showMessageDialog(panel, list.size() + " item(s) now received.");
          }
        },
        e -> ErrorDialog.show(panel, e));
  }

  private void showLines() {
    Purchase p = rows.at(table);
    if (p == null) {
      return;
    }
    Background.run(
        () -> ps.lines(p.id()),
        lines -> {
          StringBuilder sb = new StringBuilder();
          for (PurchaseService.Line l : lines) {
            sb.append(l.assetTag())
                .append("  ")
                .append(l.itemName())
                .append("  ")
                .append(l.unitPrice().stripTrailingZeros().toPlainString())
                .append(' ')
                .append(p.currency())
                .append(l.warrantyEnd() == null ? "" : "  warranty to " + l.warrantyEnd())
                .append('\n');
          }
          sb.append("Shipping: ")
              .append(p.shipping().stripTrailingZeros().toPlainString())
              .append(' ')
              .append(p.currency());
          if (p.url() != null) {
            sb.append("\n").append(p.url());
          }
          javax.swing.JTextArea ta =
              new javax.swing.JTextArea(sb.toString(), Math.min(20, lines.size() + 3), 60);
          ta.setEditable(false);
          JOptionPane.showMessageDialog(
              panel,
              new JScrollPane(ta),
              "Purchase " + (p.orderNumber() == null ? "" : p.orderNumber()),
              JOptionPane.PLAIN_MESSAGE);
        },
        e -> ErrorDialog.show(panel, e));
  }

  @Override
  public String id() {
    return "purchases";
  }

  @Override
  public String title() {
    return "Purchases";
  }

  @Override
  public JComponent component() {
    return panel;
  }

  @Override
  public void open(Object arg) {
    refresh();
  }

  @Override
  public void refresh() {
    Integer y = null;
    try {
      y = year.getText().isBlank() ? null : Integer.valueOf(year.getText().trim());
    } catch (NumberFormatException ignored) {
      // no year filter
    }
    Integer fy = y;
    String v = vendor.getText().isBlank() ? null : vendor.getText().trim();
    Background.run(
        () -> ps.list(v, fy, unreceived.isSelected()), rows::set, e -> ErrorDialog.show(panel, e));
  }
}
