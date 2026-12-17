package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.service.StockService;
import dev.homelabinv.core.service.StockService.Consumable;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Rows;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Color;
import java.awt.Component;
import java.math.BigDecimal;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;
import net.miginfocom.swing.MigLayout;

/**
 * Stock (SPEC 8.5): consumables with quantity and minimum, low stock in red; + Add, − Use, Adjust,
 * Transfer, and the shopping list as CSV or Markdown.
 */
public final class StockScreen implements Screen {
  private final AppContext ctx;
  private final StockService ss;
  private final Consumer<Item> openItem;
  private final JPanel panel =
      new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow,fill][]"));
  private final Rows<Consumable> rows =
      new Rows<>(
          List.of("Tag", "Name", "Location", "Quantity", "Min", "Last vendor", "Last price"),
          c ->
              new Object[] {
                c.assetTag(),
                c.name(),
                c.locationCode() == null ? "" : c.locationCode(),
                plain(c.quantity()) + (c.unit() == null ? "" : " " + c.unit()),
                c.minQuantity() == null ? "" : plain(c.minQuantity()),
                c.lastVendor() == null ? "" : c.lastVendor(),
                c.lastPrice() == null ? "" : plain(c.lastPrice())
              });
  private final JTable table = rows.table("stockTable", false);
  private final JCheckBox lowOnly = new JCheckBox("Low stock only (shopping list)");

  static String plain(BigDecimal b) {
    return b == null ? "0" : b.stripTrailingZeros().toPlainString();
  }

  public StockScreen(AppContext ctx, Consumer<Item> openItem) {
    this.ctx = ctx;
    this.ss = new StockService(ctx.db());
    this.openItem = openItem;
    lowOnly.setName("lowOnly");
    lowOnly.addActionListener(e -> refresh());
    panel.add(lowOnly);
    table.setDefaultRenderer(
        Object.class,
        new DefaultTableCellRenderer() {
          @Override
          public Component getTableCellRendererComponent(
              JTable t, Object v, boolean sel, boolean f, int row, int col) {
            Component c = super.getTableCellRendererComponent(t, v, sel, f, row, col);
            if (!sel) {
              c.setForeground(
                  rows.row(t.convertRowIndexToModel(row)).low()
                      ? new Color(0xdc2626)
                      : t.getForeground());
            }
            return c;
          }
        });
    table.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            Consumable c = rows.at(table);
            if (e.getClickCount() == 2 && c != null) {
              Background.run(
                  () -> new dev.homelabinv.core.service.ItemService(ctx.db()).get(c.id()),
                  openItem,
                  ex -> ErrorDialog.show(panel, ex));
            }
          }
        });
    panel.add(new JScrollPane(table));
    boolean can = ctx.can(Action.EDIT_STOCK);
    JButton add = new JButton("+ Add stock");
    add.setName("stockAdd");
    JButton use = new JButton("− Use");
    use.setName("stockUse");
    JButton adjust = new JButton("Adjust…");
    JButton transfer = new JButton("Transfer…");
    for (JButton b : List.of(add, use, adjust, transfer)) {
      b.setEnabled(can);
    }
    add.addActionListener(e -> move(1, "purchase", false));
    use.addActionListener(e -> move(-1, "used", false));
    adjust.addActionListener(e -> move(0, "adjustment", true));
    transfer.addActionListener(e -> transfer());
    JButton csv = new JButton("Shopping list CSV");
    JButton md = new JButton("Shopping list Markdown");
    csv.addActionListener(e -> export(true));
    md.addActionListener(e -> export(false));
    panel.add(add, "split 6, growx 0");
    panel.add(use, "growx 0");
    panel.add(adjust, "growx 0");
    panel.add(transfer, "growx 0");
    panel.add(csv, "growx 0, gapleft push");
    panel.add(md, "growx 0");
  }

  private void move(int sign, String reason, boolean needsNote) {
    Consumable c = rows.at(table);
    if (c == null) {
      return;
    }
    String q =
        JOptionPane.showInputDialog(
            panel,
            sign == 0
                ? "Change (e.g. -3 or 5) for " + c.name() + ":"
                : (sign > 0 ? "Add" : "Use")
                    + " how many "
                    + (c.unit() == null ? "" : c.unit())
                    + "?",
            sign == 0 ? "" : "1");
    if (q == null || q.isBlank()) {
      return;
    }
    String note = null;
    if (needsNote) {
      note = JOptionPane.showInputDialog(panel, "Why? (required for an adjustment)");
      if (note == null || note.isBlank()) {
        return;
      }
    }
    BigDecimal d;
    try {
      d = new BigDecimal(q.trim().replace(',', '.'));
    } catch (NumberFormatException ex) {
      JOptionPane.showMessageDialog(panel, "Not a number: " + q);
      return;
    }
    BigDecimal delta = sign == 0 ? d : d.abs().multiply(BigDecimal.valueOf(sign));
    String n = note;
    Background.run(
        () -> ss.move(ctx.actor(), c.id(), delta, reason, n),
        i -> refresh(),
        ex -> ErrorDialog.show(panel, ex));
  }

  private void transfer() {
    Consumable from = rows.at(table);
    if (from == null) {
      return;
    }
    List<Consumable> others = rows.rows().stream().filter(x -> !x.id().equals(from.id())).toList();
    Object to =
        JOptionPane.showInputDialog(
            panel,
            "Move stock of " + from.name() + " to:",
            "Transfer",
            JOptionPane.QUESTION_MESSAGE,
            null,
            others.stream()
                .map(
                    x ->
                        x.assetTag()
                            + "  "
                            + x.name()
                            + "  "
                            + (x.locationCode() == null ? "" : x.locationCode()))
                .toArray(),
            null);
    if (to == null) {
      return;
    }
    String tag = to.toString().split("\\s+")[0];
    Consumable target =
        others.stream().filter(x -> x.assetTag().equals(tag)).findFirst().orElseThrow();
    String q = JOptionPane.showInputDialog(panel, "How many?", "1");
    if (q == null || q.isBlank()) {
      return;
    }
    try {
      BigDecimal n = new BigDecimal(q.trim().replace(',', '.'));
      Background.run(
          () -> {
            ss.transfer(ctx.actor(), from.id(), target.id(), n);
            return true;
          },
          x -> refresh(),
          ex -> ErrorDialog.show(panel, ex));
    } catch (NumberFormatException ex) {
      JOptionPane.showMessageDialog(panel, "Not a number: " + q);
    }
  }

  private void export(boolean csv) {
    Background.run(
        () -> csv ? ss.shoppingListCsv() : ss.shoppingListMarkdown(),
        text -> {
          javax.swing.JFileChooser fc = new javax.swing.JFileChooser();
          fc.setSelectedFile(new java.io.File(csv ? "shopping-list.csv" : "shopping-list.md"));
          if (fc.showSaveDialog(panel) == javax.swing.JFileChooser.APPROVE_OPTION) {
            try {
              java.nio.file.Files.writeString(fc.getSelectedFile().toPath(), text);
            } catch (java.io.IOException ex) {
              ErrorDialog.show(panel, ex);
            }
          }
        },
        ex -> ErrorDialog.show(panel, ex));
  }

  @Override
  public String id() {
    return "stock";
  }

  @Override
  public String title() {
    return "Stock";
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
    Background.run(
        () -> ss.consumables(lowOnly.isSelected()), rows::set, e -> ErrorDialog.show(panel, e));
  }
}
