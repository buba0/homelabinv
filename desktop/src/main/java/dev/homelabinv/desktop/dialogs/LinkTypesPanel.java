package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.LinkType;
import dev.homelabinv.core.domain.LinkType.Together;
import dev.homelabinv.core.service.LinkService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.table.AbstractTableModel;
import net.miginfocom.swing.MigLayout;

/** FIXES F-04: Tools → Categories and Fields → Link types (editors add, admins delete). */
public final class LinkTypesPanel extends JPanel {
  private static final long serialVersionUID = 1L;
  private final transient AppContext ctx;
  private final Model model = new Model();
  private final dev.homelabinv.desktop.components.HTable table =
      new dev.homelabinv.desktop.components.HTable(model);

  public LinkTypesPanel(AppContext ctx) {
    super(new MigLayout("insets 12, wrap 1", "[grow,fill]", "[grow,fill][]"));
    this.ctx = ctx;
    setName("linkTypesPanel");
    table.setName("linkTypesTable");
    add(new JScrollPane(table));
    JButton add = new JButton("Add…");
    add.setName("addLinkType");
    add.setEnabled(ctx.can(Action.EDIT_ITEMS));
    JButton del = new JButton("Delete");
    del.setName("deleteLinkType");
    del.setEnabled(ctx.can(Action.MANAGE_CATEGORIES));
    add(add, "split 2, growx 0");
    add(del, "growx 0");
    add.addActionListener(e -> addType());
    del.addActionListener(
        e -> {
          int r = table.selectedModelRow();
          if (r < 0) {
            return;
          }
          LinkType t = model.rows.get(r);
          if (JOptionPane.showConfirmDialog(
                  this, "Delete link type " + t.code() + "?", "Delete", JOptionPane.YES_NO_OPTION)
              != JOptionPane.YES_OPTION) {
            return;
          }
          Background.run(
              () -> {
                new LinkService(ctx.db()).deleteType(ctx.actor(), t.id());
                return null;
              },
              x -> load(),
              ex -> ErrorDialog.show(this, ex));
        });
    load();
  }

  private void load() {
    Background.run(
        () -> new LinkService(ctx.db()).types(),
        list -> {
          model.rows = new ArrayList<>(list);
          model.fireTableDataChanged();
        },
        e -> ErrorDialog.show(this, e));
  }

  private void addType() {
    JTextField code = new JTextField(16);
    JTextField fwd = new JTextField(16);
    JTextField rev = new JTextField(16);
    JCheckBox sym = new JCheckBox("Reads the same both ways");
    JComboBox<Together> move = new JComboBox<>(Together.values());
    JComboBox<Together> status = new JComboBox<>(Together.values());
    move.setSelectedItem(Together.ASK_OFF);
    status.setSelectedItem(Together.ASK_OFF);
    JCheckBox print = new JCheckBox("Print together");
    JPanel p = new JPanel(new MigLayout("wrap 2", "[right][grow,fill]"));
    p.add(new JLabel("Code"));
    p.add(code);
    p.add(new JLabel("Name (A → B)"));
    p.add(fwd);
    p.add(new JLabel("Name (B → A)"));
    p.add(rev);
    p.add(new JLabel(""));
    p.add(sym);
    p.add(new JLabel("Move together"));
    p.add(move);
    p.add(new JLabel("Status together"));
    p.add(status);
    p.add(new JLabel(""));
    p.add(print);
    fwd.getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              void f() {
                if (code.getText().isBlank()
                    || code.getText()
                        .equals(
                            AddFieldDialog.keyFor(
                                fwd.getText().length() > 1
                                    ? fwd.getText().substring(0, fwd.getText().length() - 1)
                                    : ""))) {
                  code.setText(AddFieldDialog.keyFor(fwd.getText()));
                }
              }

              @Override
              public void insertUpdate(javax.swing.event.DocumentEvent e) {
                f();
              }

              @Override
              public void removeUpdate(javax.swing.event.DocumentEvent e) {}

              @Override
              public void changedUpdate(javax.swing.event.DocumentEvent e) {}
            });
    if (JOptionPane.showConfirmDialog(this, p, "New link type", JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) {
      return;
    }
    LinkType t =
        new LinkType(
            null,
            code.getText(),
            fwd.getText(),
            rev.getText(),
            sym.isSelected(),
            (Together) move.getSelectedItem(),
            (Together) status.getSelectedItem(),
            print.isSelected(),
            0,
            0);
    Background.run(
        () -> new LinkService(ctx.db()).addType(ctx.actor(), t),
        x -> load(),
        ex -> ErrorDialog.show(this, ex));
  }

  static final class Model extends AbstractTableModel {
    private static final long serialVersionUID = 1L;
    private static final String[] COLS = {
      "Code", "A → B", "B → A", "Both ways", "Move together", "Status together", "Print together"
    };
    transient List<LinkType> rows = new ArrayList<>();

    @Override
    public int getRowCount() {
      return rows.size();
    }

    @Override
    public int getColumnCount() {
      return COLS.length;
    }

    @Override
    public String getColumnName(int c) {
      return COLS[c];
    }

    @Override
    public Object getValueAt(int r, int c) {
      LinkType t = rows.get(r);
      return switch (c) {
        case 0 -> t.code();
        case 1 -> t.nameForward();
        case 2 -> t.nameReverse();
        case 3 -> t.symmetric() ? "yes" : "no";
        case 4 -> label(t.moveTogether());
        case 5 -> label(t.statusTogether());
        default -> t.printTogether() ? "yes" : "no";
      };
    }

    static String label(Together g) {
      return switch (g) {
        case NEVER -> "never";
        case ASK_ON -> "ask (ticked)";
        case ASK_OFF -> "ask (not ticked)";
        case ALWAYS -> "always";
      };
    }
  }
}
