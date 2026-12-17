package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.PurchaseService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import net.miginfocom.swing.MigLayout;

/**
 * New purchase (SPEC 8.1): vendor (created when new), order number, dates, currency, shipping, URL;
 * lines from existing items (asset tags) and "Create N items" batches.
 */
public final class PurchaseDialog extends JDialog {
  private boolean saved;

  private PurchaseDialog(Window owner, AppContext ctx, List<Category> cats) {
    super(owner, "New purchase", ModalityType.APPLICATION_MODAL);
    // FIXES F-07: vendors typed before; a new one is created on save
    JTextField vendor =
        new dev.homelabinv.desktop.components.CompletionField(
            "vendors", () -> new dev.homelabinv.core.service.SuggestionService(ctx.db()).vendors());
    vendor.setName("purchaseVendor");
    JTextField order = new JTextField();
    JTextField orderDate = new JTextField(LocalDate.now().toString());
    JTextField received = new JTextField();
    JTextField currency = new JTextField("", 4);
    JTextField shipping = new JTextField("0");
    JTextField url = new JTextField();
    // FIXES F-05: existing items are picked or scanned; only items without a purchase line
    var lines = new PurchaseService(ctx.db());
    var existing =
        new dev.homelabinv.desktop.components.PickedList<>(
            dev.homelabinv.desktop.components.Pickers.item(
                ctx,
                "purchaseExisting",
                i -> lines.itemsWithLines(List.of(i.id())).isEmpty(),
                "already on a purchase"),
            Item::id,
            i -> i.assetTag() + "  " + i.name(),
            false);
    // batch editor
    JSpinner count = new JSpinner(new SpinnerNumberModel(1, 1, 500, 1));
    count.setName("batchCount");
    var cat = dev.homelabinv.desktop.components.Pickers.category(ctx, "batchCategory", cats);
    JTextField pattern = new JTextField("WD Red 8TB #{n}");
    pattern.setName("batchName");
    JTextField price = new JTextField("0");
    price.setName("batchPrice");
    JSpinner months = new JSpinner(new SpinnerNumberModel(24, 0, 240, 1));
    DefaultListModel<PurchaseService.NewItems> batches = new DefaultListModel<>();
    JList<PurchaseService.NewItems> blist = new dev.homelabinv.desktop.components.HList<>(batches);
    blist.setCellRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof PurchaseService.NewItems b) {
              setText(
                  b.count()
                      + " × "
                      + b.namePattern()
                      + " ("
                      + b.category()
                      + ") at "
                      + b.priceEach().toPlainString()
                      + ", "
                      + b.warrantyMonths()
                      + " months");
            }
            return this;
          }
        });
    JLabel err = new JLabel(" ");
    err.setName("purchaseError");
    err.setForeground(new java.awt.Color(0xB91C1C));
    JPanel p =
        new JPanel(
            new MigLayout("insets 12, wrap 4", "[right][grow,fill,200][right][grow,fill,200]"));
    p.add(new JLabel("Vendor"));
    p.add(vendor);
    p.add(new JLabel("Order no."));
    p.add(order);
    p.add(new JLabel("Order date"));
    p.add(orderDate);
    p.add(new JLabel("Received"));
    p.add(received);
    p.add(new JLabel("Currency"));
    p.add(currency);
    p.add(new JLabel("Shipping"));
    p.add(shipping);
    p.add(new JLabel("URL"));
    p.add(url, "span 3");
    p.add(new JLabel("Existing items"));
    p.add(existing, "span 3");
    p.add(new JLabel("<html><b>Create N items</b></html>"), "span 4, gaptop 8");
    p.add(new JLabel("Count"));
    p.add(count, "growx 0, " + Ui.w(70));
    p.add(new JLabel("Category"));
    p.add(cat);
    p.add(new JLabel("Name"));
    p.add(pattern);
    p.add(new JLabel("Price each"));
    p.add(price);
    p.add(new JLabel("Warranty (months)"));
    p.add(months, "growx 0, " + Ui.w(70));
    JButton addBatch = new JButton("Add batch");
    addBatch.setName("addBatch");
    p.add(addBatch, "skip 1, growx 0, right");
    p.add(new JScrollPane(blist), "span 4, grow, push, " + Ui.minH(80));
    p.add(err, "span 4");
    addBatch.addActionListener(
        a -> {
          if (!cat.resolveTyped() || cat.value() == null) {
            err.setText("Pick a category for the batch.");
            return;
          }
          try {
            Category c = cat.value();
            batches.addElement(
                new PurchaseService.NewItems(
                    (Integer) count.getValue(),
                    c.name(),
                    pattern.getText().trim(),
                    new BigDecimal(price.getText().trim().replace(',', '.')),
                    (Integer) months.getValue(),
                    null,
                    null));
          } catch (NumberFormatException ex) {
            err.setText("Price: a number.");
          }
        });
    JButton save = new JButton("Save");
    save.setName("purchaseSave");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(a -> dispose());
    save.addActionListener(
        a -> {
          if (!existing.resolveTyped()) {
            return;
          }
          try {
            List<PurchaseService.ExistingLine> ex = new ArrayList<>();
            for (Item i : existing.values()) {
              ex.add(new PurchaseService.ExistingLine(i.id(), BigDecimal.ZERO, null, null));
            }
            List<PurchaseService.NewItems> bs = new ArrayList<>();
            for (int i = 0; i < batches.size(); i++) {
              bs.add(batches.get(i));
            }
            new PurchaseService(ctx.db())
                .create(
                    ctx.actor(),
                    new PurchaseService.PurchaseInput(
                        vendor.getText(),
                        order.getText(),
                        orderDate.getText().isBlank()
                            ? null
                            : LocalDate.parse(orderDate.getText().trim()),
                        received.getText().isBlank()
                            ? null
                            : LocalDate.parse(received.getText().trim()),
                        currency.getText(),
                        new BigDecimal(shipping.getText().trim().replace(',', '.')),
                        url.getText(),
                        null),
                    ex,
                    bs);
            saved = true;
            dispose();
          } catch (java.time.format.DateTimeParseException ex) {
            err.setText("Dates: YYYY-MM-DD.");
          } catch (NumberFormatException ex) {
            err.setText("Shipping: a number.");
          } catch (dev.homelabinv.core.error.HomelabInvException ex) {
            err.setText(ex.getMessage());
          } catch (RuntimeException ex) {
            ErrorDialog.show(this, ex);
          }
        });
    p.add(save, "span 4, split 2, tag ok");
    p.add(cancel, "tag cancel");
    setContentPane(p);
    pack();
    setLocationRelativeTo(owner);
  }

  public static boolean create(Window owner, AppContext ctx) {
    PurchaseDialog d = new PurchaseDialog(owner, ctx, new CategoryService(ctx.db()).list());
    d.setVisible(true);
    return d.saved;
  }
}
