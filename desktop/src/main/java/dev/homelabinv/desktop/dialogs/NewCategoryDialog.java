package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.repo.LabelTemplateDao;
import dev.homelabinv.core.service.CategoryForm;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Picker;
import dev.homelabinv.desktop.components.Pickers;
import dev.homelabinv.desktop.ui.Icons;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Color;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JColorChooser;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.table.DefaultTableModel;
import net.miginfocom.swing.MigLayout;

/**
 * SPEC-MENUS 9.2: the New Category dialog. Only the name is required; parent, icon, colour, tag
 * prefix, consumable, serial required and default labels default from the parent. Fields can be
 * copied from another category and/or added in a small table. Save, or Save and add fields… (the
 * full editor).
 */
public final class NewCategoryDialog extends JDialog {
  private static final long serialVersionUID = 1L;

  /** What was made: the category with its fields and form, ready for an item form. */
  public record Made(Category category, List<CustomFieldDef> fields, CategoryForm form) {}

  private static final String[] SWATCHES = {
    "#6b7280", "#2563eb", "#16a34a", "#b45309", "#b91c1c", "#7c3aed", "#0891b2", "#db2777",
    "#64748b"
  };

  private final transient AppContext ctx;
  private final JTextField name = new JTextField(24);
  private final Picker<Category> parent;
  private final JButton icon = new JButton();
  private final JPanel colours = new JPanel(new MigLayout("insets 0, gap 2"));
  private final JTextField prefix = new JTextField(6);
  private final JCheckBox consumable = new JCheckBox("Consumable (tracked by quantity)");
  private final JCheckBox serial = new JCheckBox("Serial number required");
  private final JComboBox<Object> dymo = new JComboBox<>();
  private final JComboBox<Object> zebra = new JComboBox<>();
  private final Picker<Category> copyFrom;
  private final DefaultTableModel fieldModel =
      new DefaultTableModel(new Object[] {"Label", "Key", "Type", "Unit", "Required"}, 0) {
        private static final long serialVersionUID = 1L;

        @Override
        public Class<?> getColumnClass(int c) {
          return c == 4 ? Boolean.class : c == 2 ? FieldType.class : String.class;
        }
      };
  private final JTable fields = new JTable(fieldModel);
  private final JLabel error = new JLabel(" ");
  private String iconName = "box";
  private String colour = "#6b7280";
  private transient Made made;
  private boolean addFieldsAfter;

  private NewCategoryDialog(Window owner, AppContext ctx, String typed, List<Category> all) {
    super(owner, "New Category", ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    setName("newCategoryDialog");
    name.setName("newCategoryName");
    name.setText(typed == null ? "" : typed.strip());
    parent = Pickers.category(ctx, "newCategoryParent", all);
    copyFrom = Pickers.category(ctx, "newCategoryCopyFrom", all);
    prefix.setName("newCategoryPrefix");
    prefix.setToolTipText("2–6 letters A–Z, e.g. UPS (empty: the global prefix)");
    icon.setName("newCategoryIcon");
    icon.addActionListener(e -> pickIcon());
    setIcon("box");
    buildColours();
    dymo.setName("newCategoryDymo");
    zebra.setName("newCategoryZebra");
    fields.setName("newCategoryFields");
    fields.setDefaultEditor(
        FieldType.class, new javax.swing.DefaultCellEditor(new JComboBox<>(FieldType.values())));
    fields.setRowHeight(Ui.px(24));
    fieldModel.addTableModelListener(
        e -> {
          if (e.getColumn() == 0
              && e.getFirstRow() >= 0
              && e.getFirstRow() < fieldModel.getRowCount()) {
            Object label = fieldModel.getValueAt(e.getFirstRow(), 0);
            Object key = fieldModel.getValueAt(e.getFirstRow(), 1);
            if (label != null && (key == null || key.toString().isBlank())) {
              fieldModel.setValueAt(AddFieldDialog.keyFor(label.toString()), e.getFirstRow(), 1);
            }
          }
        });
    parent.onChange(this::inherit);
    JButton addRow = new JButton("Add field");
    addRow.setName("newCategoryAddField");
    addRow.addActionListener(
        e -> {
          fieldModel.addRow(new Object[] {"", "", FieldType.TEXT, "", false});
          int r = fieldModel.getRowCount() - 1;
          fields.editCellAt(r, 0);
          fields.getEditorComponent().requestFocusInWindow();
        });
    JButton rmRow = new JButton("Remove");
    rmRow.addActionListener(
        e -> {
          if (fields.isEditing()) {
            fields.getCellEditor().cancelCellEditing();
          }
          int r = fields.getSelectedRow();
          if (r >= 0) {
            fieldModel.removeRow(r);
          }
        });
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 2", "[right][grow,fill]"));
    p.add(new JLabel("Name"));
    p.add(name);
    p.add(new JLabel("Parent category"));
    p.add(parent);
    p.add(new JLabel("Icon"));
    p.add(icon, "growx 0");
    p.add(new JLabel("Colour"));
    p.add(colours);
    p.add(new JLabel("Asset tag prefix"));
    p.add(prefix, "growx 0");
    p.add(new JLabel(""));
    p.add(consumable);
    p.add(new JLabel(""));
    p.add(serial);
    p.add(new JLabel("Default label (DYMO)"));
    p.add(dymo);
    p.add(new JLabel("Default label (Zebra)"));
    p.add(zebra);
    p.add(new JLabel("Copy fields from…"));
    p.add(copyFrom);
    p.add(new JLabel("Fields"), "top");
    JScrollPane fs = new JScrollPane(fields);
    fs.setPreferredSize(new java.awt.Dimension(460, 110));
    p.add(fs);
    p.add(new JLabel(""));
    p.add(addRow, "split 2, growx 0");
    p.add(rmRow, "growx 0");
    error.setForeground(dev.homelabinv.desktop.ui.Tokens.DANGER.color());
    error.setName("newCategoryError");
    p.add(error, "span 2");
    JButton save = new JButton("Save");
    save.setName("newCategorySave");
    JButton saveMore = new JButton("Save and add fields…");
    saveMore.setName("newCategorySaveMore");
    JButton cancel = new JButton("Cancel");
    save.addActionListener(e -> save(false));
    saveMore.addActionListener(e -> save(true));
    cancel.addActionListener(e -> dispose());
    name.addActionListener(e -> save(false)); // Enter in the name field saves
    p.add(
        dev.homelabinv.desktop.ui.Buttons.bar(getRootPane(), save, saveMore, cancel),
        "span 2, gaptop 8");
    getRootPane()
        .registerKeyboardAction(
            e -> save(false),
            dev.homelabinv.desktop.actions.Shortcuts.key("file.save"),
            JComponent.WHEN_IN_FOCUSED_WINDOW);
    getRootPane()
        .registerKeyboardAction(
            e -> dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
    setContentPane(p);
    loadTemplates();
    pack();
    setLocationRelativeTo(owner);
  }

  /**
   * Opens the dialog with {@code typed} as the name; returns what was made, or null when cancelled.
   * Runs on the EDT (modal).
   */
  public static Made ask(Window owner, AppContext ctx, String typed, List<Category> all) {
    NewCategoryDialog d = new NewCategoryDialog(owner, ctx, typed, all);
    d.addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowOpened(java.awt.event.WindowEvent e) {
            d.name.requestFocusInWindow();
            d.name.selectAll();
          }
        });
    d.setVisible(true);
    if (d.made != null && d.addFieldsAfter) {
      CategoriesDialog.open(owner, ctx, d.made.category().id());
    }
    return d.made;
  }

  /** File → New Category…: loads the categories, then asks. */
  public static void open(Window owner, AppContext ctx, Consumer<Made> after) {
    Background.run(
        () -> new CategoryService(ctx.db()).list(),
        all -> {
          Made m = ask(owner, ctx, "", all);
          if (m != null && after != null) {
            after.accept(m);
          }
        },
        e -> ErrorDialog.show(owner, e));
  }

  private void inherit(Category par) {
    if (par == null) {
      return;
    }
    if (par.icon() != null) {
      setIcon(par.icon());
    }
    if (par.color() != null) {
      colour = par.color();
      buildColours();
    }
    consumable.setSelected(par.consumable());
    select(dymo, par.defaultTemplateDymoId());
    select(zebra, par.defaultTemplateZebraId());
  }

  private static void select(JComboBox<Object> box, java.util.UUID id) {
    for (int i = 0; i < box.getItemCount(); i++) {
      if (box.getItemAt(i) instanceof LabelTemplate t && t.id().equals(id)) {
        box.setSelectedIndex(i);
      }
    }
  }

  private void setIcon(String n) {
    iconName = n;
    icon.setText(n);
    icon.setIcon(
        Icons.NAMES.contains(n) || dev.homelabinv.core.service.IconService.customName(n) != null
            ? Icons.get(n, 16)
            : Icons.get("tag", 16));
    String custom = dev.homelabinv.core.service.IconService.customName(n);
    icon.setText(custom != null ? custom : n);
  }

  private void buildColours() {
    colours.removeAll();
    for (String hex : SWATCHES) {
      JButton b = swatch(hex);
      colours.add(b);
    }
    JButton custom = new JButton("Custom…");
    custom.addActionListener(
        e -> {
          Color c = JColorChooser.showDialog(this, "Colour", Color.decode(colour));
          if (c != null) {
            colour = String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
            buildColours();
          }
        });
    colours.add(custom);
    colours.revalidate();
    colours.repaint();
  }

  private JButton swatch(String hex) {
    JButton b = new JButton();
    b.setName("swatch" + hex);
    b.setPreferredSize(new java.awt.Dimension(22, 22));
    b.setBackground(Color.decode(hex));
    b.setOpaque(true);
    b.setContentAreaFilled(false);
    b.setToolTipText(hex);
    b.setBorder(
        BorderFactory.createLineBorder(
            hex.equalsIgnoreCase(colour) ? Color.BLACK : Color.decode(hex),
            hex.equalsIgnoreCase(colour) ? 2 : 1));
    b.addActionListener(
        e -> {
          colour = hex;
          buildColours();
        });
    return b;
  }

  /** The icon chooser: built-in icons and your own (synced through the database). */
  private void pickIcon() {
    String picked = IconPicker.pick(this, ctx, iconName);
    if (picked != null) {
      setIcon(picked);
    }
  }

  private void loadTemplates() {
    dymo.addItem("DYMO – item (default)");
    zebra.addItem("Zebra – item (default)");
    Background.run(
        () -> ctx.db().jdbi().withExtension(LabelTemplateDao.class, LabelTemplateDao::list),
        list -> {
          for (LabelTemplate t : list) {
            if (t.dymo()) {
              dymo.addItem(t);
            } else if (t.zebra()) {
              zebra.addItem(t);
            }
          }
          javax.swing.ListCellRenderer<? super Object> r =
              new javax.swing.DefaultListCellRenderer() {
                private static final long serialVersionUID = 1L;

                @Override
                public java.awt.Component getListCellRendererComponent(
                    JList<?> l, Object v, int i, boolean s, boolean f) {
                  return super.getListCellRendererComponent(
                      l, v instanceof LabelTemplate t ? t.name() : v, i, s, f);
                }
              };
          dymo.setRenderer(r);
          zebra.setRenderer(r);
        },
        e -> {});
  }

  private void save(boolean thenFields) {
    if (fields.isEditing()) {
      fields.getCellEditor().stopCellEditing();
    }
    if (!parent.resolveTyped() || !copyFrom.resolveTyped()) {
      return;
    }
    String n = name.getText().strip();
    if (n.isEmpty() || n.length() > 80) {
      error.setText("Name: 1–80 characters.");
      name.requestFocusInWindow();
      return;
    }
    String px = prefix.getText().strip().toUpperCase(Locale.ROOT);
    if (!px.isEmpty() && !px.matches("[A-Z]{2,6}")) {
      error.setText("Asset tag prefix: 2–6 letters A–Z.");
      prefix.requestFocusInWindow();
      return;
    }
    List<CustomFieldDef> defs = new ArrayList<>();
    for (int r = 0; r < fieldModel.getRowCount(); r++) {
      Object label = fieldModel.getValueAt(r, 0);
      if (label == null || label.toString().isBlank()) {
        continue;
      }
      Object key = fieldModel.getValueAt(r, 1);
      Object unit = fieldModel.getValueAt(r, 3);
      defs.add(
          new CustomFieldDef(
              null,
              null,
              key == null || key.toString().isBlank()
                  ? AddFieldDialog.keyFor(label.toString())
                  : key.toString().strip(),
              label.toString().strip(),
              (FieldType) fieldModel.getValueAt(r, 2),
              unit == null || unit.toString().isBlank() ? null : unit.toString().strip(),
              List.of(),
              Boolean.TRUE.equals(fieldModel.getValueAt(r, 4)),
              false,
              false,
              0,
              0));
    }
    Category par = parent.value();
    Category from = copyFrom.value();
    Category c =
        new Category(
            null,
            n,
            par == null ? null : par.id(),
            iconName,
            colour,
            px.isEmpty() ? null : px,
            consumable.isSelected(),
            serial.isSelected(),
            dymo.getSelectedItem() instanceof LabelTemplate t
                ? t.id()
                : par == null ? null : par.defaultTemplateDymoId(),
            zebra.getSelectedItem() instanceof LabelTemplate t
                ? t.id()
                : par == null ? null : par.defaultTemplateZebraId(),
            0);
    error.setText(" ");
    CategoryService cs = new CategoryService(ctx.db());
    Background.run(
        () -> {
          Category saved = cs.create(ctx.actor(), c);
          if (from != null) {
            cs.copyFields(ctx.actor(), from.id(), saved.id());
          }
          for (CustomFieldDef d : defs) {
            cs.addField(
                ctx.actor(),
                new CustomFieldDef(
                    null,
                    saved.id(),
                    d.key(),
                    d.label(),
                    d.type(),
                    d.unit(),
                    d.options(),
                    d.required(),
                    false,
                    false,
                    0,
                    0));
          }
          return new Made(saved, cs.fields(saved.id()), cs.form(saved.id()));
        },
        m -> {
          made = m;
          addFieldsAfter = thenFields;
          dispose();
        },
        e -> error.setText(e.getMessage()));
  }
}
