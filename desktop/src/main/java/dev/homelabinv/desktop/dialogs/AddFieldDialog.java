package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.desktop.ui.Ui;
import java.awt.Window;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import net.miginfocom.swing.MigLayout;

/**
 * "+ Add field…" from Add/Edit Item (FIXES B-04): label, type, unit, required, and whether the
 * field goes to the category (every item of it gets the field) or to this item only.
 */
public final class AddFieldDialog {
  /** What the user asked for. */
  public record Result(
      String label,
      String key,
      FieldType type,
      String unit,
      boolean required,
      boolean toCategory) {}

  /** The types offered, with readable names. */
  static final List<FieldType> TYPES =
      List.of(
          FieldType.TEXT,
          FieldType.LONG_TEXT,
          FieldType.INT,
          FieldType.DECIMAL,
          FieldType.BOOL,
          FieldType.DATE,
          FieldType.URL,
          FieldType.BYTES);

  public static String typeName(FieldType t) {
    return switch (t) {
      case TEXT -> "Text";
      case LONG_TEXT -> "Long text";
      case INT -> "Whole number";
      case DECIMAL -> "Decimal number";
      case BOOL -> "Yes / no";
      case DATE -> "Date";
      case URL -> "Web link";
      case BYTES -> "Size (e.g. 8 TB)";
      case SELECT -> "Choice";
      case MULTI_SELECT -> "Several choices";
      case ITEM_REF -> "Item";
    };
  }

  private AddFieldDialog() {}

  /** "Runtime (min)" → {@code runtime_min}; starts with a letter, at most 40 characters. */
  public static String keyFor(String label) {
    String k =
        label
            .trim()
            .toLowerCase(Locale.ROOT)
            .replace('ą', 'a')
            .replace('ć', 'c')
            .replace('ę', 'e')
            .replace('ł', 'l')
            .replace('ń', 'n')
            .replace('ó', 'o')
            .replace('ś', 's')
            .replace('ź', 'z')
            .replace('ż', 'z')
            .replaceAll("[^a-z0-9]+", "_")
            .replaceAll("^_+|_+$", "");
    if (k.isEmpty() || !Character.isLetter(k.charAt(0))) {
      k = "f_" + k;
    }
    return k.length() > 40 ? k.substring(0, 40).replaceAll("_+$", "") : k;
  }

  /**
   * Shows the dialog. {@code category} names the category ("Hard drive"), or null when there is
   * none yet; {@code canAddToCategory} is the editor role.
   */
  public static Optional<Result> show(Window owner, String category, boolean canAddToCategory) {
    JDialog d = new JDialog(owner, "Add field", JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("addFieldDialog");
    JTextField label = new JTextField(24);
    label.setName("fieldLabel");
    JComboBox<FieldType> type = new JComboBox<>(TYPES.toArray(FieldType[]::new));
    type.setName("fieldType");
    type.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              javax.swing.JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l, v instanceof FieldType t ? typeName(t) : v, i, s, f);
          }
        });
    JTextField unit = new JTextField(8);
    unit.putClientProperty("JTextField.placeholderText", "e.g. W, min, m");
    JCheckBox required = new JCheckBox("Required");
    boolean catOk = canAddToCategory && category != null;
    JRadioButton toCategory =
        new JRadioButton(
            category == null ? "Add to the category" : "Add to category \"" + category + "\"",
            catOk);
    toCategory.setName("toCategory");
    toCategory.setEnabled(catOk);
    if (!catOk) {
      toCategory.setToolTipText(
          category == null ? "Pick a category first" : "Needs the editor role");
    }
    JRadioButton itemOnly = new JRadioButton("Only this item", !catOk);
    itemOnly.setName("itemOnly");
    ButtonGroup g = new ButtonGroup();
    g.add(toCategory);
    g.add(itemOnly);
    JLabel err = new JLabel(" ");
    err.setForeground(new java.awt.Color(0xB91C1C));
    JPanel p = new JPanel(new MigLayout("insets 16, wrap 2", "[right]8[grow,fill]"));
    p.add(new JLabel("Label"));
    p.add(label);
    p.add(new JLabel("Type"));
    p.add(type);
    p.add(new JLabel("Unit"));
    p.add(unit, "growx 0, " + Ui.w(120));
    p.add(new JLabel(""));
    p.add(required);
    p.add(new JLabel("Where"), "top");
    p.add(toCategory, "split 2, flowy");
    p.add(itemOnly);
    p.add(new JLabel(""));
    p.add(
        new JLabel(
            "<html><small>A category field shows on every item of the category."
                + " An item field is stored on this item only.</small></html>"));
    p.add(err, "span 2");
    JButton add = new JButton("Add field");
    add.setName("addFieldButton");
    JButton cancel = new JButton("Cancel");
    p.add(add, "span 2, split 2, right, growx 0, gaptop 8");
    p.add(cancel, "growx 0");
    Result[] out = {null};
    required.setEnabled(catOk);
    toCategory.addActionListener(e -> required.setEnabled(true));
    itemOnly.addActionListener(
        e -> {
          required.setSelected(false);
          required.setEnabled(false); // a one-off field is only on this item
        });
    add.addActionListener(
        e -> {
          String l = label.getText().trim();
          if (l.isEmpty() || l.length() > 80) {
            err.setText("Give the field a label (1–80 characters).");
            label.requestFocusInWindow();
            return;
          }
          out[0] =
              new Result(
                  l,
                  keyFor(l),
                  (FieldType) type.getSelectedItem(),
                  unit.getText().isBlank() ? null : unit.getText().trim(),
                  required.isSelected() && toCategory.isSelected(),
                  toCategory.isSelected());
          d.dispose();
        });
    cancel.addActionListener(e -> d.dispose());
    d.getRootPane().setDefaultButton(add);
    d.addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowOpened(java.awt.event.WindowEvent e) {
            label.requestFocusInWindow();
          }
        });
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
    return Optional.ofNullable(out[0]);
  }
}
