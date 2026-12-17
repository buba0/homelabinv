package dev.homelabinv.desktop.actions;

import dev.homelabinv.desktop.ui.Ui;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.RowFilter;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableModel;
import net.miginfocom.swing.MigLayout;

/**
 * Help → Keyboard Shortcuts (SPEC-MENUS 2.4): a searchable table built from the action registry and
 * the shortcut table, so it can't go out of date.
 */
public final class ShortcutsWindow {
  private ShortcutsWindow() {}

  /** Rows: action name, keys. Actions without a shortcut are left out. */
  public static List<String[]> rows(ActionRegistry r) {
    List<String[]> rows = new ArrayList<>();
    for (AppAction a : r.all()) {
      if (Shortcuts.entry(a.id()) != null && !Shortcuts.all(a.id()).isEmpty()) {
        rows.add(new String[] {a.name(), Shortcuts.text(a.id()), menuOf(a.id())});
      }
    }
    rows.add(
        new String[] {
          "Save & add another (item form)", Shortcuts.text("form.saveAnother"), "Dialogs"
        });
    rows.add(
        new String[] {
          "Save & print label (item form)", Shortcuts.text("form.saveAndPrint"), "Dialogs"
        });
    rows.add(new String[] {"Default button", Shortcuts.text("form.submit"), "Dialogs"});
    rows.add(new String[] {"Cancel or close", Shortcuts.text("form.cancel"), "Dialogs"});
    rows.add(new String[] {"Search when no field has focus", "/", "Edit"});
    return rows;
  }

  static String menuOf(String id) {
    String p = id.substring(0, id.indexOf('.'));
    return switch (p) {
      case "file" -> "File";
      case "edit" -> "Edit";
      case "view" -> "View";
      case "item" -> "Item";
      case "scan" -> "Scan";
      case "tools" -> "Tools";
      case "window" -> "Window";
      case "admin" -> "Admin";
      case "help" -> "Help";
      default -> "";
    };
  }

  public static void open(Window owner, ActionRegistry r) {
    DefaultTableModel m =
        new DefaultTableModel(new Object[] {"Command", "Keys", "Menu"}, 0) {
          private static final long serialVersionUID = 1L;

          @Override
          public boolean isCellEditable(int row, int column) {
            return false;
          }
        };
    for (String[] row : rows(r)) {
      m.addRow(row);
    }
    var table = new dev.homelabinv.desktop.components.HTable(m);
    table.setName("shortcutsTable");
    var sorter = new dev.homelabinv.desktop.components.HRowSorter<DefaultTableModel>(m);
    table.setRowSorter(sorter);
    JTextField filter = new JTextField();
    filter.setName("shortcutsFilter");
    filter.putClientProperty("JTextField.placeholderText", "Filter");
    filter
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              void run() {
                String q = filter.getText().trim().toLowerCase(Locale.ROOT);
                sorter.setRowFilter(
                    q.isEmpty()
                        ? null
                        : new RowFilter<DefaultTableModel, Integer>() {
                          @Override
                          public boolean include(
                              Entry<? extends DefaultTableModel, ? extends Integer> e) {
                            for (int i = 0; i < e.getValueCount(); i++) {
                              if (e.getStringValue(i).toLowerCase(Locale.ROOT).contains(q)) {
                                return true;
                              }
                            }
                            return false;
                          }
                        });
              }

              @Override
              public void insertUpdate(DocumentEvent e) {
                run();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                run();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                run();
              }
            });
    JDialog d = new JDialog(owner, "Keyboard Shortcuts", JDialog.ModalityType.MODELESS);
    d.setName("shortcutsWindow");
    JPanel p = new JPanel(new MigLayout("insets 10, wrap 1", "[grow,fill]", "[][grow,fill]"));
    p.add(filter);
    p.add(new JScrollPane(table));
    d.setContentPane(p);
    d.setSize(Ui.size(560, 600));
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
    filter.requestFocusInWindow();
  }
}
