package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.MaintenanceService;
import dev.homelabinv.core.service.MaintenanceService.Plan;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Rows;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import net.miginfocom.swing.MigLayout;

/** Maintenance dialogs (SPEC 8.3): Log done, and the plans list with add / edit. */
public final class MaintenanceDialogs {
  private MaintenanceDialogs() {}

  /** "Log done": date = today, action, summary, cost, parts used (asset tags with quantities). */
  public static boolean logDone(
      Window owner, AppContext ctx, UUID itemId, UUID planId, String planTitle) {
    JDialog d =
        new JDialog(
            owner,
            "Log maintenance" + (planTitle == null ? "" : " – " + planTitle),
            JDialog.ModalityType.APPLICATION_MODAL);
    JTextField date = new JTextField(LocalDate.now().toString());
    JComboBox<String> action = new JComboBox<>(MaintenanceService.ACTIONS.toArray(new String[0]));
    dev.homelabinv.desktop.theme.Codes.labels(action, "maintenance_action");
    if (planTitle != null) {
      String t = planTitle.toLowerCase(java.util.Locale.ROOT);
      action.setSelectedItem(
          t.contains("battery")
              ? "battery_replaced"
              : t.contains("firmware")
                  ? "firmware_update"
                  : t.contains("clean") ? "cleaning" : t.contains("test") ? "test" : "inspection");
    }
    JTextField summary = new JTextField(planTitle == null ? "" : planTitle);
    summary.setName("logSummary");
    JTextField cost = new JTextField();
    // FIXES F-05: parts are picked (or scanned) one by one, each with a quantity
    var parts =
        new dev.homelabinv.desktop.components.PickedList<>(
            dev.homelabinv.desktop.components.Pickers.item(ctx, "parts"),
            Item::id,
            i -> i.assetTag() + "  " + i.name(),
            true);
    parts.setToolTipText("Consumables get a stock movement");
    JLabel err = new JLabel(" ");
    err.setForeground(new java.awt.Color(0xB91C1C));
    boolean[] saved = {false};
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 2", "[right][grow,fill,320]"));
    p.add(new JLabel("Date"));
    p.add(date);
    p.add(new JLabel("Action"));
    p.add(action);
    p.add(new JLabel("Summary"));
    p.add(summary);
    p.add(new JLabel("Cost"));
    p.add(cost);
    p.add(new JLabel("Parts used"));
    p.add(parts);
    p.add(err, "span 2");
    JButton save = new JButton("Save");
    save.setName("logSave");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(a -> d.dispose());
    save.addActionListener(
        a -> {
          if (!parts.resolveTyped()) {
            return;
          }
          try {
            List<MaintenanceService.Part> ps = new ArrayList<>();
            parts.quantities().forEach((id, q) -> ps.add(new MaintenanceService.Part(id, q)));
            new MaintenanceService(ctx.db())
                .log(
                    ctx.actor(),
                    itemId,
                    planId,
                    LocalDate.parse(date.getText().trim()),
                    (String) action.getSelectedItem(),
                    summary.getText(),
                    cost.getText().isBlank()
                        ? null
                        : new BigDecimal(cost.getText().trim().replace(',', '.')),
                    null,
                    ps,
                    null);
            saved[0] = true;
            d.dispose();
          } catch (java.time.format.DateTimeParseException ex) {
            err.setText("Date: YYYY-MM-DD.");
          } catch (NumberFormatException ex) {
            err.setText("Cost and quantities are numbers.");
          } catch (dev.homelabinv.core.error.HomelabInvException ex) {
            err.setText(ex.getMessage());
          } catch (RuntimeException ex) {
            ErrorDialog.show(d, ex);
          }
        });
    p.add(save, "span 2, split 2, tag ok");
    p.add(cancel, "tag cancel");
    d.setContentPane(p);
    d.getRootPane().setDefaultButton(save);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
    return saved[0];
  }

  /** The plans list: add, edit (title, interval, next due, reminder, active), delete. */
  public static void plans(Window owner, AppContext ctx) {
    MaintenanceService ms = new MaintenanceService(ctx.db());
    JDialog d = new JDialog(owner, "Maintenance plans", JDialog.ModalityType.APPLICATION_MODAL);
    Rows<Plan> rows =
        new Rows<>(
            List.of("Title", "For", "Every", "Next due", "Remind", "Active"),
            pl ->
                new Object[] {
                  pl.title(),
                  pl.itemTag() != null ? pl.itemTag() : "category " + pl.categoryName(),
                  pl.intervalDays() + " d",
                  pl.nextDue(),
                  pl.remindDays() + " d before",
                  pl.active() ? "yes" : "no"
                });
    JTable t = rows.table("plansTable", false);
    Runnable reload = () -> rows.set(ms.plans());
    reload.run();
    JPanel p =
        new JPanel(new MigLayout("insets 10, wrap 1", "[grow,fill,640]", "[grow,fill,300][]"));
    p.add(new JScrollPane(t));
    JButton add = new JButton("Add…");
    JButton edit = new JButton("Edit…");
    JButton del = new JButton("Delete");
    JButton close = new JButton("Close");
    add.addActionListener(
        a -> {
          if (editPlan(d, ctx, null)) {
            reload.run();
          }
        });
    edit.addActionListener(
        a -> {
          Plan pl = rows.at(t);
          if (pl != null && editPlan(d, ctx, pl)) {
            reload.run();
          }
        });
    del.addActionListener(
        a -> {
          Plan pl = rows.at(t);
          if (pl != null) {
            try {
              ms.delete(ctx.actor(), pl.id());
              reload.run();
            } catch (RuntimeException ex) {
              ErrorDialog.show(d, ex);
            }
          }
        });
    close.addActionListener(a -> d.dispose());
    p.add(add, "split 4, growx 0");
    p.add(edit, "growx 0");
    p.add(del, "growx 0");
    p.add(close, "growx 0, gapleft push");
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
  }

  static boolean editPlan(Window owner, AppContext ctx, Plan pl) {
    JDialog d =
        new JDialog(
            owner, pl == null ? "New plan" : "Edit plan", JDialog.ModalityType.APPLICATION_MODAL);
    JTextField title = new JTextField(pl == null ? "" : pl.title());
    // FIXES F-05: an item picker and a category picker instead of a typed tag and a combo
    var item = dev.homelabinv.desktop.components.Pickers.item(ctx, "planItem");
    if (pl != null && pl.itemId() != null) {
      try {
        item.setValue(new ItemService(ctx.db()).get(pl.itemId()));
      } catch (dev.homelabinv.core.error.NotFoundException e) {
        // the item is gone; leave the picker empty
      }
    }
    List<Category> cats = new CategoryService(ctx.db()).list();
    var cat = dev.homelabinv.desktop.components.Pickers.category(ctx, "planCategory", cats);
    if (pl != null && pl.categoryId() != null) {
      cats.stream()
          .filter(c -> c.id().equals(pl.categoryId()))
          .findFirst()
          .ifPresent(cat::setValue);
    }
    JSpinner every =
        new JSpinner(new SpinnerNumberModel(pl == null ? 90 : pl.intervalDays(), 1, 3650, 1));
    JTextField next =
        new JTextField(
            pl == null ? LocalDate.now().plusDays(90).toString() : pl.nextDue().toString());
    JSpinner remind =
        new JSpinner(new SpinnerNumberModel(pl == null ? 7 : pl.remindDays(), 0, 365, 1));
    JCheckBox active = new JCheckBox("Active", pl == null || pl.active());
    JLabel err = new JLabel(" ");
    err.setForeground(new java.awt.Color(0xB91C1C));
    boolean[] saved = {false};
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 2", "[right][grow,fill,300]"));
    p.add(new JLabel("Title"));
    p.add(title);
    p.add(new JLabel("Item"));
    p.add(item);
    p.add(new JLabel("or category"));
    p.add(cat);
    p.add(new JLabel("Every (days)"));
    p.add(every, "growx 0, " + Ui.w(80));
    p.add(new JLabel("Next due"));
    p.add(next);
    p.add(new JLabel("Remind (days before)"));
    p.add(remind, "growx 0, " + Ui.w(80));
    p.add(new JLabel(""));
    p.add(active);
    p.add(err, "span 2");
    JButton save = new JButton("Save");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(a -> d.dispose());
    save.addActionListener(
        a -> {
          if (!item.resolveTyped() | !cat.resolveTyped()) {
            return;
          }
          try {
            UUID itemId = item.valueId();
            UUID catId = cat.valueId();
            new MaintenanceService(ctx.db())
                .save(
                    ctx.actor(),
                    new Plan(
                        pl == null ? null : pl.id(),
                        itemId,
                        null,
                        catId,
                        null,
                        title.getText(),
                        (Integer) every.getValue(),
                        LocalDate.parse(next.getText().trim()),
                        (Integer) remind.getValue(),
                        active.isSelected(),
                        pl == null ? 0 : pl.version()));
            saved[0] = true;
            d.dispose();
          } catch (java.time.format.DateTimeParseException ex) {
            err.setText("Next due: YYYY-MM-DD.");
          } catch (dev.homelabinv.core.error.HomelabInvException ex) {
            err.setText(ex.getMessage());
          }
        });
    p.add(save, "span 2, split 2, tag ok");
    p.add(cancel, "tag cancel");
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
    return saved[0];
  }
}
