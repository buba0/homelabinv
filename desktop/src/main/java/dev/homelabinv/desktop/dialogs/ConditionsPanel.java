package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.ConditionDef;
import dev.homelabinv.core.service.ConditionService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.HTable;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.table.AbstractTableModel;
import net.miginfocom.swing.MigLayout;

/**
 * Tools → Categories and Fields → Conditions (FIXES F-03): editors add and edit conditions, admins
 * delete unused ones or merge one into another. The six built-in ones can't be deleted.
 */
final class ConditionsPanel extends JPanel {
  private static final long serialVersionUID = 1L;

  private final transient AppContext ctx;
  private final transient ConditionService service;
  private final Model model = new Model();
  private final HTable table;
  private final JLabel status = new JLabel(" ");

  ConditionsPanel(AppContext ctx) {
    super(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[grow,fill][][]"));
    this.ctx = ctx;
    this.service = new ConditionService(ctx.db());
    table = new HTable(model);
    table.setSortable(false);
    table.setName("conditionsTable");
    add(new JScrollPane(table), "h 260:320");
    JButton add = new JButton("Add…");
    add.setName("conditionAdd");
    JButton edit = new JButton("Edit…");
    JButton delete = new JButton("Delete");
    JButton merge = new JButton("Merge into…");
    boolean admin = ctx.can(dev.homelabinv.core.domain.Action.MANAGE_CATEGORIES);
    boolean editor = ctx.can(dev.homelabinv.core.domain.Action.ADD_CUSTOM_FIELDS);
    add.setEnabled(editor);
    edit.setEnabled(editor);
    delete.setEnabled(admin);
    merge.setEnabled(admin);
    add(add, "split 4, growx 0");
    add(edit, "growx 0");
    add(delete, "growx 0");
    add(merge, "growx 0");
    add(status);
    add.addActionListener(e -> edit(null));
    edit.addActionListener(
        e -> {
          int r = table.selectedModelRow();
          if (r >= 0) {
            edit(model.rows.get(r));
          }
        });
    delete.addActionListener(e -> delete());
    merge.addActionListener(e -> merge());
    reload();
  }

  void reload() {
    Background.run(service::list, l -> model.set(l), e -> ErrorDialog.show(this, e));
  }

  private void edit(ConditionDef c) {
    JTextField label = new JTextField(c == null ? "" : c.label(), 20);
    label.setName("conditionLabel");
    JTextField color = new JTextField(c == null ? "#6b7280" : c.color(), 8);
    JTextField order = new JTextField(c == null ? "" : String.valueOf(c.sortOrder()), 5);
    JCheckBox faulty = new JCheckBox("Counts as faulty", c != null && c.faulty());
    faulty.setName("conditionFaulty");
    faulty.setToolTipText("Used by the dashboard, the cond:faulty filter and the Faulty view");
    JCheckBox dflt = new JCheckBox("Default for new items", c != null && c.isDefault());
    JCheckBox active = new JCheckBox("Offered in forms", c == null || c.active());
    JPanel p = new JPanel(new MigLayout("wrap 2", "[right][grow,fill]"));
    p.add(new JLabel("Label"));
    p.add(label);
    p.add(new JLabel("Colour"));
    p.add(color);
    if (c != null) {
      p.add(new JLabel("Order"));
      p.add(order);
    }
    p.add(faulty, "skip 1");
    p.add(dflt, "skip 1");
    if (c != null) {
      p.add(active, "skip 1");
    }
    if (JOptionPane.showConfirmDialog(
            this,
            p,
            c == null ? "New condition" : "Edit " + c.label(),
            JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) {
      return;
    }
    Background.run(
        () -> {
          if (c == null) {
            return service.create(
                ctx.actor(),
                label.getText(),
                color.getText(),
                faulty.isSelected(),
                dflt.isSelected());
          }
          int sort;
          try {
            sort = Integer.parseInt(order.getText().trim());
          } catch (NumberFormatException ex) {
            sort = c.sortOrder();
          }
          return service.update(
              ctx.actor(),
              new ConditionDef(
                  c.id(),
                  c.code(),
                  label.getText(),
                  color.getText(),
                  sort,
                  faulty.isSelected(),
                  dflt.isSelected(),
                  active.isSelected(),
                  c.legacyCode()));
        },
        saved -> {
          status.setText("Saved " + saved.label());
          reload();
        },
        e -> ErrorDialog.show(this, e));
  }

  private void delete() {
    int r = table.selectedModelRow();
    if (r < 0) {
      return;
    }
    ConditionDef c = model.rows.get(r);
    Background.run(
        () -> {
          service.delete(ctx.actor(), c.id());
          return null;
        },
        x -> {
          status.setText("Deleted " + c.label());
          reload();
        },
        e -> ErrorDialog.show(this, e));
  }

  private void merge() {
    int r = table.selectedModelRow();
    if (r < 0) {
      return;
    }
    ConditionDef c = model.rows.get(r);
    List<String> others = new ArrayList<>();
    model.rows.stream().filter(o -> !o.id().equals(c.id())).forEach(o -> others.add(o.label()));
    Object into =
        JOptionPane.showInputDialog(
            this,
            "Move every item with " + c.label() + " to",
            "Merge condition",
            JOptionPane.PLAIN_MESSAGE,
            null,
            others.toArray(),
            others.isEmpty() ? null : others.get(0));
    if (into == null) {
      return;
    }
    ConditionDef target =
        model.rows.stream().filter(o -> o.label().equals(into)).findFirst().orElseThrow();
    Background.run(
        () -> service.merge(ctx.actor(), c.id(), target.id()),
        n -> {
          status.setText("Moved " + n + " item(s) to " + target.label());
          reload();
        },
        e -> ErrorDialog.show(this, e));
  }

  /** The conditions table. */
  static final class Model extends AbstractTableModel {
    private static final long serialVersionUID = 1L;
    private final List<String> cols =
        List.of("Label", "Colour", "Order", "Faulty", "Default", "Offered", "Built in");
    List<ConditionDef> rows = new ArrayList<>();

    void set(List<ConditionDef> r) {
      rows = new ArrayList<>(r);
      fireTableDataChanged();
    }

    @Override
    public int getRowCount() {
      return rows.size();
    }

    @Override
    public int getColumnCount() {
      return cols.size();
    }

    @Override
    public String getColumnName(int c) {
      return cols.get(c);
    }

    @Override
    public Object getValueAt(int r, int c) {
      ConditionDef d = rows.get(r);
      return switch (c) {
        case 0 -> d.label();
        case 1 -> d.color();
        case 2 -> d.sortOrder();
        case 3 -> d.faulty() ? "yes" : "";
        case 4 -> d.isDefault() ? "yes" : "";
        case 5 -> d.active() ? "yes" : "no";
        default -> d.seeded() ? "yes" : "";
      };
    }
  }
}
