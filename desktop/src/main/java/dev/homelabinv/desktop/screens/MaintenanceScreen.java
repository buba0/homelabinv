package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.service.MaintenanceService;
import dev.homelabinv.core.service.MaintenanceService.Due;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Rows;
import dev.homelabinv.desktop.dialogs.MaintenanceDialogs;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Component;
import java.time.LocalDate;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableCellRenderer;
import net.miginfocom.swing.MigLayout;

/** Maintenance due list (SPEC 8.3): overdue red, due in 7 days amber, upcoming 30 days. */
public final class MaintenanceScreen implements Screen {

  private final AppContext ctx;
  private final MaintenanceService ms;
  private final JPanel panel =
      new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[grow,fill][]"));
  private final Rows<Due> rows =
      new Rows<>(
          List.of("Due", "Task", "Item", "Name", "Every"),
          d ->
              new Object[] {
                d.dueOn(), d.title(), d.assetTag(), d.itemName(), d.intervalDays() + " d"
              });
  private final JTable table = rows.table("dueTable", false);

  public MaintenanceScreen(AppContext ctx) {
    this.ctx = ctx;
    this.ms = new MaintenanceService(ctx.db());
    table.setDefaultRenderer(
        Object.class,
        new DefaultTableCellRenderer() {
          @Override
          public Component getTableCellRendererComponent(
              JTable t, Object v, boolean sel, boolean f, int row, int col) {
            Component c = super.getTableCellRendererComponent(t, v, sel, f, row, col);
            if (!sel) {
              LocalDate d = rows.row(t.convertRowIndexToModel(row)).dueOn();
              LocalDate today = LocalDate.now();
              c.setForeground(
                  d.isBefore(today)
                      ? dev.homelabinv.desktop.ui.Tokens.DANGER.color()
                      : !d.isAfter(today.plusDays(7))
                          ? dev.homelabinv.desktop.ui.Tokens.WARNING.color()
                          : t.getForeground());
            }
            return c;
          }
        });
    panel.add(new JScrollPane(table));
    JButton log = new JButton("Log done…");
    log.setName("logDone");
    log.setEnabled(ctx.can(Action.EDIT_MAINTENANCE));
    log.addActionListener(
        e -> {
          Due d = rows.at(table);
          if (d != null
              && MaintenanceDialogs.logDone(
                  SwingUtilities.getWindowAncestor(panel),
                  ctx,
                  d.itemId(),
                  d.planId(),
                  d.title())) {
            refresh();
          }
        });
    JButton plans = new JButton("Plans…");
    plans.addActionListener(
        e -> {
          MaintenanceDialogs.plans(SwingUtilities.getWindowAncestor(panel), ctx);
          refresh();
        });
    JButton examples = new JButton("Add example plans");
    examples.setEnabled(ctx.can(Action.EDIT_MAINTENANCE));
    examples.addActionListener(
        e ->
            Background.run(
                () -> ms.addExamples(ctx.actor()),
                n ->
                    JOptionPane.showMessageDialog(
                        panel, n + " example plan(s) added, switched off. Turn them on in Plans…"),
                ex -> ErrorDialog.show(panel, ex)));
    panel.add(log, "split 3, growx 0");
    panel.add(plans, "growx 0");
    panel.add(examples, "growx 0");
  }

  @Override
  public String id() {
    return "maintenance";
  }

  @Override
  public String title() {
    return "Maintenance";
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
    Background.run(() -> ms.due(30), rows::set, e -> ErrorDialog.show(panel, e));
  }
}
