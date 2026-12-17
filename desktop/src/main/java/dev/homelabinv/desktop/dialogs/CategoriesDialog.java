package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import net.miginfocom.swing.MigLayout;

/** Admin → Categories &amp; fields (SPEC 12.4): category editor plus its custom-field editor. */
public final class CategoriesDialog extends JDialog {
  private final AppContext ctx;
  private final CategoryService service;
  private final DefaultListModel<Category> listModel = new DefaultListModel<>();
  private final JList<Category> list = new dev.homelabinv.desktop.components.HList<>(listModel);
  private final JTextField name = new JTextField(20);
  // FIXES F-05: a category picker, rebuilt when the categories reload
  private final JPanel parentHolder = new JPanel(new MigLayout("insets 0", "[grow,fill]"));
  private dev.homelabinv.desktop.components.Picker<Category> parent;
  private final JTextField icon = new JTextField();
  private final JTextField color = new JTextField();
  private final JTextField prefix = new JTextField();
  private final JCheckBox consumable = new JCheckBox("Consumable (stock movements, no status)");
  // default label templates per printer family; "Automatic" = none (first matching template)
  private static final String AUTO_TEMPLATE = "Automatic (first template that fits the printer)";
  private final JComboBox<Object> dymoTemplate = new JComboBox<>(new Object[] {AUTO_TEMPLATE});
  private final JComboBox<Object> zebraTemplate = new JComboBox<>(new Object[] {AUTO_TEMPLATE});
  private boolean templatesLoaded;
  // FIXES F-01: Shown / Required / Hidden per built-in field (Inherit = the parent's choice)
  private final BuiltinModel builtinModel = new BuiltinModel();
  private final dev.homelabinv.desktop.components.HTable builtins = unsorted(builtinModel);
  private dev.homelabinv.core.service.CategoryForm form;
  private final FieldModel fieldModel = new FieldModel();
  // FIXES F-02: optional types inside a category
  private final DefaultListModel<dev.homelabinv.core.domain.CategoryType> typeModel =
      new DefaultListModel<>();
  private final JList<dev.homelabinv.core.domain.CategoryType> typeList =
      new dev.homelabinv.desktop.components.HList<>(typeModel);
  private final JCheckBox typesRequired = new JCheckBox("Type required");
  private final JCheckBox typesMultiple = new JCheckBox("Allow more than one type");
  private final dev.homelabinv.desktop.components.HTable fields = unsorted(fieldModel);

  /** The fields' order is the content (Up/Down), so this table does not sort (FIXES F-12). */
  private static dev.homelabinv.desktop.components.HTable unsorted(javax.swing.table.TableModel m) {
    var t = new dev.homelabinv.desktop.components.HTable(m);
    t.setSortable(false);
    return t;
  }

  private final JLabel status = new JLabel(" ");
  private List<Category> all = List.of();
  // SPEC-MENUS 9.3: hidden categories, shown here only with "Show hidden"
  private java.util.Set<UUID> hidden = java.util.Set.of();
  private final javax.swing.JCheckBox showHidden = new javax.swing.JCheckBox("Show hidden");

  private CategoriesDialog(Window owner, AppContext ctx) {
    super(owner, "Categories & fields", ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    this.service = new CategoryService(ctx.db());
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setCellRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(
                l,
                v instanceof Category c
                    ? c.name() + (hidden.contains(c.id()) ? "  (hidden)" : "")
                    : v,
                i,
                s,
                f);
            // the category's icon, including your own (synced) icons
            if (v instanceof Category c && c.icon() != null && !c.icon().isBlank()) {
              setIcon(dev.homelabinv.desktop.ui.Icons.get(c.icon(), 16, getForeground()));
            }
            return this;
          }
        });
    list.addListSelectionListener(
        e -> {
          if (!e.getValueIsAdjusting()) {
            show(list.getSelectedValue());
          }
        });
    JPanel form = new JPanel(new MigLayout("insets 0, wrap 2", "[right]rel[grow,fill]"));
    form.add(new JLabel("Name"));
    form.add(name);
    form.add(new JLabel("Parent"));
    form.add(parentHolder);
    form.add(new JLabel("Icon"));
    // the icon name stays editable; Choose… opens the picker with your own icons too
    JButton chooseIcon = new JButton("Choose…");
    chooseIcon.setName("chooseIcon");
    chooseIcon.addActionListener(
        a -> {
          String picked = IconPicker.pick(this, ctx, icon.getText().strip());
          if (picked != null) {
            icon.setText(picked);
          }
        });
    icon.getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              void f() {
                chooseIcon.setIcon(
                    icon.getText().isBlank()
                        ? null
                        : dev.homelabinv.desktop.ui.Icons.get(icon.getText().strip(), 16));
              }

              @Override
              public void insertUpdate(javax.swing.event.DocumentEvent e) {
                f();
              }

              @Override
              public void removeUpdate(javax.swing.event.DocumentEvent e) {
                f();
              }

              @Override
              public void changedUpdate(javax.swing.event.DocumentEvent e) {
                f();
              }
            });
    form.add(icon, "split 2, growx");
    form.add(chooseIcon, "growx 0");
    form.add(new JLabel("Colour"));
    form.add(color);
    form.add(new JLabel("Tag prefix"));
    form.add(prefix);
    form.add(new JLabel());
    form.add(consumable);
    dymoTemplate.setName("categoryDymoTemplate");
    zebraTemplate.setName("categoryZebraTemplate");
    JButton dymoAll = new JButton("Set for all");
    dymoAll.setName("categoryDymoTemplateAll");
    dymoAll.setToolTipText("Use this DYMO label for every category");
    dymoAll.addActionListener(e -> setTemplateForAll(true));
    JButton zebraAll = new JButton("Set for all");
    zebraAll.setName("categoryZebraTemplateAll");
    zebraAll.setToolTipText("Use this Zebra label for every category");
    zebraAll.addActionListener(e -> setTemplateForAll(false));
    form.add(new JLabel("Default label (DYMO)"));
    form.add(dymoTemplate, "split 2, growx");
    form.add(dymoAll, "growx 0");
    form.add(new JLabel("Default label (Zebra)"));
    form.add(zebraTemplate, "split 2, growx");
    form.add(zebraAll, "growx 0");
    loadTemplates();
    form.add(new JLabel("Types (optional, e.g. Label / Laser / Inkjet)"), "span 2, gaptop 8, left");
    typeList.setName("categoryTypes");
    typeList.setVisibleRowCount(3);
    typeList.setCellRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l, v instanceof dev.homelabinv.core.domain.CategoryType t ? t.name() : v, i, s, f);
          }
        });
    form.add(
        new JScrollPane(typeList), "span 2, split 2, growx, " + Ui.minH(70) + ", " + Ui.minW(260));
    JPanel typeButtons = new JPanel(new MigLayout("insets 0, wrap 2", "[][]"));
    JButton addType = new JButton("Add…");
    addType.setName("addType");
    JButton renameType = new JButton("Rename…");
    JButton deleteType = new JButton("Delete");
    JButton mergeType = new JButton("Merge into…");
    typeButtons.add(addType);
    typeButtons.add(renameType);
    typeButtons.add(deleteType);
    typeButtons.add(mergeType);
    typeButtons.add(typesRequired, "span 2");
    typeButtons.add(typesMultiple, "span 2");
    typesRequired.setName("typesRequired");
    typesMultiple.setName("typesMultiple");
    typesRequired.setToolTipText(
        "Tip: properties that combine freely, like Colour, work better as a yes/no field.");
    form.add(typeButtons, "top");
    addType.addActionListener(a -> addType());
    renameType.addActionListener(a -> renameType());
    deleteType.addActionListener(a -> deleteType());
    mergeType.addActionListener(a -> mergeType());
    form.add(new JLabel("Built-in fields"), "span 2, gaptop 8, left");
    builtins.setName("builtinFields");
    javax.swing.JComboBox<String> choice =
        new javax.swing.JComboBox<>(new String[] {INHERIT, "Shown", "Required", "Hidden"});
    builtins.getColumnModel().getColumn(1).setCellEditor(new javax.swing.DefaultCellEditor(choice));
    form.add(new JScrollPane(builtins), "span 2, grow, " + Ui.minH(150) + ", " + Ui.minW(520));
    JButton saveCat = new JButton("Save category");
    JButton newCat = new JButton("New category");
    newCat.setEnabled(ctx.can(dev.homelabinv.core.domain.Action.EDIT_CATEGORIES));
    JButton delCat = new JButton("Delete");
    form.add(saveCat, "skip 1, split 3, growx 0");
    form.add(newCat, "growx 0");
    form.add(delCat, "growx 0");
    // SPEC-MENUS 9.3: hide, merge (admin), restore the seeded categories (admin)
    JButton hide = new JButton("Hide");
    hide.setName("hideCategory");
    JButton merge = new JButton("Merge into…");
    merge.setName("mergeCategory");
    JButton restore = new JButton("Restore default categories");
    restore.setName("restoreCategories");
    hide.setEnabled(ctx.can(dev.homelabinv.core.domain.Action.EDIT_CATEGORIES));
    merge.setEnabled(ctx.can(dev.homelabinv.core.domain.Action.MANAGE_CATEGORIES));
    restore.setEnabled(ctx.can(dev.homelabinv.core.domain.Action.MANAGE_CATEGORIES));
    form.add(hide, "skip 1, split 3, growx 0");
    form.add(merge, "growx 0");
    form.add(restore, "growx 0");
    list.addListSelectionListener(
        e -> {
          Category c = list.getSelectedValue();
          hide.setText(c != null && hidden.contains(c.id()) ? "Show" : "Hide");
        });
    hide.addActionListener(
        a -> {
          Category c = list.getSelectedValue();
          if (c == null) {
            return;
          }
          boolean h = !hidden.contains(c.id());
          Background.run(
              () -> {
                service.setHidden(ctx.actor(), c.id(), h);
                return null;
              },
              x -> reload(c.id()),
              ex -> ErrorDialog.show(this, ex));
        });
    merge.addActionListener(a -> mergeSelected());
    restore.addActionListener(
        a ->
            Background.run(
                () -> service.restoreDefaults(ctx.actor()),
                n -> {
                  status.setText(n + " default categor" + (n == 1 ? "y" : "ies") + " restored");
                  reload(null);
                },
                ex -> ErrorDialog.show(this, ex)));
    showHidden.setName("showHiddenCategories");
    showHidden.addActionListener(
        a -> reload(list.getSelectedValue() == null ? null : list.getSelectedValue().id()));
    form.add(
        new JLabel("Custom fields (drag to reorder; inherited ones can be overridden)"),
        "span 2, gaptop 10, left");
    fields.setName("categoryFields");
    installDrag();
    form.add(new JScrollPane(fields), "span 2, grow, push, " + Ui.minH(200) + ", " + Ui.minW(520));
    JButton addF = new JButton("Add field…");
    JButton editF = new JButton("Edit…");
    JButton delF = new JButton("Delete field");
    JButton reset = new JButton("Reset to parent");
    reset.setName("resetToParent");
    JButton copy = new JButton("Copy fields from…");
    copy.setName("copyFieldsFrom");
    JButton up = new JButton("↑");
    JButton down = new JButton("↓");
    form.add(addF, "span 2, split 7, growx 0");
    form.add(editF, "growx 0");
    form.add(delF, "growx 0");
    form.add(reset, "growx 0");
    form.add(copy, "growx 0");
    form.add(up, "growx 0");
    form.add(down, "growx 0");
    reset.addActionListener(a -> resetToParent());
    copy.addActionListener(a -> copyFrom());
    JPanel p =
        new JPanel(
            new MigLayout("insets 12", "[" + Ui.px(220) + "!][grow,fill]", "[][grow,fill][]"));
    // FILTERS.md 7.1: a simple list, quick chips and typed filters, no saved views
    catFilter =
        new dev.homelabinv.desktop.filter.ListFilter(
            ctx,
            "categories",
            "kind:stock empty:yes",
            () -> reload(list.getSelectedValue() == null ? null : list.getSelectedValue().id()));
    catFilter.bar().quickOnly();
    p.add(catFilter.bar(), "span 2, growx, wrap");
    JPanel left = new JPanel(new MigLayout("insets 0, wrap 1", "[grow,fill]", "[][grow,fill][]"));
    // always visible above the list, not only in the middle of the long form
    JButton newCatTop = new JButton("New category…");
    newCatTop.setName("newCategoryTop");
    newCatTop.setEnabled(ctx.can(dev.homelabinv.core.domain.Action.EDIT_CATEGORIES));
    newCatTop.addActionListener(a -> newCat.doClick());
    left.add(newCatTop, "growx");
    left.add(new JScrollPane(list), "grow");
    left.add(showHidden);
    p.add(left, "grow");
    // FIXES F-18b pass 2: at large text the form is taller than the screen; it scrolls
    JScrollPane formScroll = new JScrollPane(form);
    formScroll.setBorder(javax.swing.BorderFactory.createEmptyBorder());
    p.add(formScroll, "wrap");
    JButton close = new JButton("Close");
    p.add(status, "span 2, split 2, growx");
    p.add(close, "growx 0");
    // FIXES F-03: a Conditions tab next to the categories
    javax.swing.JTabbedPane tabs = new javax.swing.JTabbedPane();
    tabs.setName("categoryTabs");
    tabs.addTab("Categories", p);
    tabs.addTab("Conditions", new ConditionsPanel(ctx));
    tabs.addTab("Link types", new LinkTypesPanel(ctx)); // FIXES F-04
    tabs.addTab("Icons", IconPicker.panel(ctx)); // your own icons, shared by every device
    setContentPane(tabs);
    close.addActionListener(a -> dispose());
    saveCat.addActionListener(a -> saveCategory(false));
    // SPEC-MENUS 9.2: the New Category dialog
    newCat.addActionListener(
        a -> {
          NewCategoryDialog.Made m = NewCategoryDialog.ask(this, ctx, "", all);
          if (m != null) {
            reload(m.category().id());
          }
        });
    delCat.addActionListener(a -> deleteCategory());
    addF.addActionListener(a -> editField(null));
    editF.addActionListener(
        a -> {
          int r = fields.selectedModelRow();
          if (r >= 0) {
            editField(fieldModel.rows.get(r));
          }
        });
    delF.addActionListener(a -> deleteField());
    up.addActionListener(a -> moveField(-1));
    down.addActionListener(a -> moveField(1));
    pack();
    int packed = getHeight();
    Ui.keepOnScreen(this);
    if (getHeight() < packed) {
      setSize(getWidth() + formScroll.getVerticalScrollBar().getPreferredSize().width, getHeight());
      Ui.keepOnScreen(this);
    }
    setLocationRelativeTo(owner);
    catFilter.open(null);
  }

  public static void open(Window owner, AppContext ctx) {
    new CategoriesDialog(owner, ctx).setVisible(true);
  }

  /** Opens with {@code select} selected (New Category → Save and add fields…). */
  public static void open(Window owner, AppContext ctx, UUID select) {
    CategoriesDialog d = new CategoriesDialog(owner, ctx);
    d.reload(select);
    d.setVisible(true);
  }

  /** Merge the selected category into another (admin, SPEC-MENUS 9.3). */
  private void mergeSelected() {
    Category from = list.getSelectedValue();
    if (from == null) {
      return;
    }
    var pick =
        dev.homelabinv.desktop.components.Pickers.category(
            ctx,
            "mergeTarget",
            all,
            c -> !CategoryService.withDescendants(all, from.id()).contains(c.id()),
            "not this category or its sub-categories");
    if (JOptionPane.showConfirmDialog(
            this,
            new Object[] {
              "Move every item of " + from.name() + " into:",
              pick,
              "Fields with the same key keep their values; others are kept under _removed for 30 days."
                  + " Then "
                  + from.name()
                  + " is deleted."
            },
            "Merge category",
            JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) {
      return;
    }
    if (!pick.resolveTyped() || pick.value() == null) {
      return;
    }
    Category into = pick.value();
    Background.run(
        () -> service.merge(ctx.actor(), from.id(), into.id()),
        n -> {
          status.setText(n + " item(s) moved from " + from.name() + " to " + into.name());
          reload(into.id());
        },
        ex -> ErrorDialog.show(this, ex));
  }

  private final dev.homelabinv.desktop.filter.ListFilter catFilter;

  /** The categories filter bar (tests). */
  public dev.homelabinv.desktop.filter.FilterBar filterBar() {
    return catFilter.bar();
  }

  private void reload(UUID select) {
    dev.homelabinv.core.filter.FilterSpec spec = catFilter.spec();
    Background.run(
        () -> {
          java.util.Set<Object> match =
              spec.isEmpty()
                  ? null
                  : new java.util.HashSet<>(
                      dev.homelabinv.desktop.filter.ListFilter.keys(
                          ctx, "categories", spec, null, 10_000));
          return new Object[] {service.list(), service.hidden(), match};
        },
        r -> {
          @SuppressWarnings("unchecked")
          List<Category> cats = (List<Category>) r[0];
          @SuppressWarnings("unchecked")
          java.util.Set<UUID> hid = (java.util.Set<UUID>) r[1];
          @SuppressWarnings("unchecked")
          java.util.Set<Object> match = (java.util.Set<Object>) r[2];
          hidden = hid;
          all = cats;
          listModel.clear();
          cats.stream()
              .filter(
                  c -> showHidden.isSelected() || !hidden.contains(c.id()) || c.id().equals(select))
              .filter(c -> match == null || match.contains(c.id()))
              .forEach(listModel::addElement);
          catFilter.loaded(listModel.size(), cats.size());
          parent =
              dev.homelabinv.desktop.components.Pickers.category(
                  ctx,
                  "parentCategory",
                  cats,
                  c -> {
                    Category sel = list.getSelectedValue();
                    return sel == null
                        || !CategoryService.withDescendants(cats, sel.id()).contains(c.id());
                  },
                  "not this category or its sub-categories");
          parent.field().putClientProperty("JTextField.placeholderText", "Empty: top level");
          parentHolder.removeAll();
          parentHolder.add(parent);
          parentHolder.revalidate();
          for (int i = 0; i < listModel.size(); i++) {
            if (listModel.get(i).id().equals(select)) {
              list.setSelectedIndex(i);
              list.ensureIndexIsVisible(i);
            }
          }
          // FIXES F-18b: open on the first category instead of an empty form
          if (list.getSelectedIndex() < 0 && !listModel.isEmpty()) {
            list.setSelectedIndex(0);
          }
          status.setText(cats.size() + " categories");
        },
        e -> ErrorDialog.show(this, e));
  }

  private void show(Category c) {
    if (c == null) {
      return;
    }
    name.setText(c.name());
    if (parent != null) {
      parent.setValue(
          all.stream().filter(pc -> pc.id().equals(c.parentId())).findFirst().orElse(null));
    }
    icon.setText(c.icon() == null ? "" : c.icon());
    color.setText(c.color() == null ? "" : c.color());
    prefix.setText(c.tagPrefix() == null ? "" : c.tagPrefix());
    consumable.setSelected(c.consumable());
    selectTemplate(dymoTemplate, c.defaultTemplateDymoId());
    selectTemplate(zebraTemplate, c.defaultTemplateZebraId());
    typesRequired.setSelected(c.typesRequired());
    typesMultiple.setSelected(c.typesMultiple());
    Background.run(
        () -> service.types(c.id()),
        ts -> {
          typeModel.clear();
          ts.forEach(typeModel::addElement);
        },
        e -> ErrorDialog.show(this, e));
    Background.run(
        () -> service.form(c.id()),
        fm -> {
          form = fm;
          builtinModel.set(c, fm);
          fieldModel.set(c.id(), fm.fields());
        },
        e -> ErrorDialog.show(this, e));
  }

  private void saveCategory(boolean asNew) {
    Category sel = list.getSelectedValue();
    if (parent != null && !parent.resolveTyped()) {
      return;
    }
    UUID parentId = parent == null ? null : parent.valueId();
    String n =
        asNew ? JOptionPane.showInputDialog(this, "Name of the new category") : name.getText();
    if (n == null) {
      return;
    }
    Category c =
        new Category(
            asNew || sel == null ? null : sel.id(),
            n,
            parentId,
            icon.getText(),
            color.getText(),
            prefix.getText(),
            consumable.isSelected(),
            false, // FIXES F-01: follows the serial number's choice in the built-in table
            // until the pickers are filled, keep what the category already has
            templatesLoaded || sel == null ? templateId(dymoTemplate) : sel.defaultTemplateDymoId(),
            templatesLoaded || sel == null
                ? templateId(zebraTemplate)
                : sel.defaultTemplateZebraId(),
            sel == null || asNew ? 0 : sel.version(),
            asNew || sel == null ? java.util.Map.of() : builtinModel.own(),
            !asNew && typesRequired.isSelected(),
            !asNew && typesMultiple.isSelected());
    Background.run(
        () ->
            asNew || sel == null ? service.create(ctx.actor(), c) : service.update(ctx.actor(), c),
        saved -> {
          status.setText("Saved " + saved.name());
          reload(saved.id());
        },
        e -> ErrorDialog.show(this, e));
  }

  /** Fills the two template pickers; re-selects the shown category's choice once loaded. */
  private void loadTemplates() {
    javax.swing.ListCellRenderer<? super Object> r =
        new javax.swing.DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l, v instanceof dev.homelabinv.core.domain.LabelTemplate t ? t.name() : v, i, s, f);
          }
        };
    dymoTemplate.setRenderer(r);
    zebraTemplate.setRenderer(r);
    Background.run(
        () ->
            ctx.db()
                .jdbi()
                .withExtension(
                    dev.homelabinv.core.repo.LabelTemplateDao.class,
                    dev.homelabinv.core.repo.LabelTemplateDao::list),
        templates -> {
          for (var t : templates) {
            if (t.dymo()) {
              dymoTemplate.addItem(t);
            } else if (t.zebra()) {
              zebraTemplate.addItem(t);
            }
          }
          templatesLoaded = true;
          Category c = list.getSelectedValue();
          if (c != null) {
            selectTemplate(dymoTemplate, c.defaultTemplateDymoId());
            selectTemplate(zebraTemplate, c.defaultTemplateZebraId());
          }
        },
        e -> ErrorDialog.show(this, e));
  }

  /** "Set for all": the picker's DYMO or Zebra template becomes every category's default. */
  private void setTemplateForAll(boolean dymo) {
    if (!templatesLoaded) {
      return;
    }
    JComboBox<Object> box = dymo ? dymoTemplate : zebraTemplate;
    UUID id = templateId(box);
    String what =
        box.getSelectedItem() instanceof dev.homelabinv.core.domain.LabelTemplate t
            ? "\"" + t.name() + "\""
            : "Automatic (no default)";
    String family = dymo ? "DYMO" : "Zebra";
    if (JOptionPane.showConfirmDialog(
            this,
            "Set the default "
                + family
                + " label of all "
                + all.size()
                + " categories to "
                + what
                + "?\nThis replaces the default each category has now.",
            "Set for all categories",
            JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) {
      return;
    }
    Category sel = list.getSelectedValue();
    Background.run(
        () -> service.setDefaultTemplateForAll(ctx.actor(), dymo, id),
        n -> {
          reload(sel == null ? null : sel.id());
          status.setText(
              "Default " + family + " label set to " + what + " (" + n + " categories changed)");
        },
        e -> ErrorDialog.show(this, e));
  }

  private static void selectTemplate(JComboBox<Object> box, UUID id) {
    box.setSelectedIndex(0);
    for (int i = 1; i < box.getItemCount(); i++) {
      if (box.getItemAt(i) instanceof dev.homelabinv.core.domain.LabelTemplate t
          && t.id().equals(id)) {
        box.setSelectedIndex(i);
      }
    }
  }

  private static UUID templateId(JComboBox<Object> box) {
    return box.getSelectedItem() instanceof dev.homelabinv.core.domain.LabelTemplate t
        ? t.id()
        : null;
  }

  private void deleteCategory() {
    Category sel = list.getSelectedValue();
    if (sel == null
        || JOptionPane.showConfirmDialog(
                this, "Delete " + sel.name() + "?", "Delete", JOptionPane.YES_NO_OPTION)
            != JOptionPane.YES_OPTION) {
      return;
    }
    Background.run(
        () -> {
          service.delete(ctx.actor(), sel.id(), sel.version());
          return null;
        },
        r -> reload(null),
        e -> ErrorDialog.show(this, e));
  }

  private void editField(CustomFieldDef d) {
    Category sel = list.getSelectedValue();
    if (sel == null) {
      return;
    }
    boolean override = d != null && !d.categoryId().equals(sel.id());
    if (override
        && JOptionPane.showConfirmDialog(
                this,
                d.label()
                    + " is inherited from "
                    + nameOf(d.categoryId())
                    + ". Override it in "
                    + sel.name()
                    + "? The parent's field stays as it is.",
                "Override field",
                JOptionPane.OK_CANCEL_OPTION)
            != JOptionPane.OK_OPTION) {
      return;
    }
    JTextField key = new JTextField(d == null ? "" : d.key());
    key.setEnabled(d == null);
    JTextField label = new JTextField(d == null ? "" : d.label());
    JComboBox<FieldType> type = dev.homelabinv.desktop.theme.Codes.combo(FieldType.values());
    type.setSelectedItem(d == null ? FieldType.TEXT : d.type());
    JTextField unit = new JTextField(d == null || d.unit() == null ? "" : d.unit());
    JTextField options = new JTextField(d == null ? "" : String.join(", ", d.options()));
    JCheckBox req = new JCheckBox("Required", d != null && d.required());
    JCheckBox onLabel = new JCheckBox("Can print on labels", d != null && d.showOnLabel());
    JCheckBox inList =
        new JCheckBox("Optional column in the items table", d != null && d.showInList());
    JTextField dflt = new JTextField(d == null ? "" : defaultText(d));
    dflt.setName("fieldDefault");
    dflt.setToolTipText("Prefilled in Add Item, e.g. 3.5\" or SATA; yes/no for yes-no fields");
    javax.swing.JComboBox<String> group = new javax.swing.JComboBox<>(groups());
    group.setEditable(true);
    group.setName("fieldGroup");
    group.setSelectedItem(d == null || d.groupName() == null ? "" : d.groupName());
    JTextField help = new JTextField(d == null || d.helpText() == null ? "" : d.helpText());
    help.setName("fieldHelp");
    javax.swing.JComboBox<Object> onlyType = new javax.swing.JComboBox<>();
    onlyType.setName("fieldOnlyType");
    onlyType.addItem("Every type");
    for (int i = 0; i < typeModel.size(); i++) {
      onlyType.addItem(typeModel.get(i));
      if (d != null && typeModel.get(i).id().equals(d.typeId())) {
        onlyType.setSelectedIndex(i + 1);
      }
    }
    onlyType.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l, v instanceof dev.homelabinv.core.domain.CategoryType t ? t.name() : v, i, s, f);
          }
        });
    JCheckBox onCreate =
        new JCheckBox(
            "Show in Add Item (off: only on Edit, under More fields)",
            d == null || d.showOnCreate());
    JPanel p = new JPanel(new MigLayout("wrap 2", "[right][grow,fill]"));
    p.add(new JLabel("Key (snake_case)"));
    p.add(key, Ui.w(240));
    p.add(new JLabel("Label"));
    p.add(label);
    p.add(new JLabel("Type"));
    p.add(type);
    p.add(new JLabel("Unit"));
    p.add(unit);
    p.add(new JLabel("Options (select)"));
    p.add(options);
    p.add(new JLabel("Default value"));
    p.add(dflt);
    p.add(new JLabel("Group"));
    p.add(group);
    p.add(new JLabel("Help text"));
    p.add(help);
    if (typeModel.size() > 0 && !override) {
      p.add(new JLabel("Only for type"));
      p.add(onlyType);
    }
    p.add(req, "skip 1");
    p.add(onCreate, "skip 1");
    p.add(onLabel, "skip 1");
    p.add(inList, "skip 1");
    if (JOptionPane.showConfirmDialog(
            this,
            p,
            d == null ? "New field" : (override ? "Override " : "Edit ") + d.key(),
            JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) {
      return;
    }
    List<String> opts = new ArrayList<>();
    for (String o : options.getText().split(",")) {
      if (!o.isBlank()) {
        opts.add(o.trim());
      }
    }
    int sort =
        d == null
            ? (fieldModel.rows.isEmpty()
                ? 10
                : fieldModel.rows.get(fieldModel.rows.size() - 1).sortOrder() + 10)
            : d.sortOrder();
    FieldType ft = (FieldType) type.getSelectedItem();
    Object g = group.getSelectedItem();
    CustomFieldDef nd =
        new CustomFieldDef(
            d == null || override ? null : d.id(),
            sel.id(),
            key.getText().trim(),
            label.getText(),
            ft,
            unit.getText(),
            opts,
            req.isSelected(),
            onLabel.isSelected(),
            inList.isSelected(),
            sort,
            d == null || override ? 0 : d.version(),
            parseDefault(ft, dflt.getText()),
            g == null ? null : g.toString(),
            help.getText(),
            onCreate.isSelected(),
            override
                ? null
                : onlyType.getSelectedItem() instanceof dev.homelabinv.core.domain.CategoryType t
                    ? t.id()
                    : null);
    boolean adding = d == null || override;
    Background.run(
        () -> adding ? service.addField(ctx.actor(), nd) : service.updateField(ctx.actor(), nd),
        r -> show(sel),
        e -> ErrorDialog.show(this, e));
  }

  private void deleteField() {
    int r = fields.selectedModelRow();
    Category sel = list.getSelectedValue();
    if (r < 0 || sel == null) {
      return;
    }
    CustomFieldDef d = fieldModel.rows.get(r);
    if (!d.categoryId().equals(sel.id())) {
      JOptionPane.showMessageDialog(
          this, "This field is inherited; delete it on the parent category.");
      return;
    }
    int withValue = service.valueCount(sel.id(), d.key());
    if (JOptionPane.showConfirmDialog(
            this,
            "Delete field "
                + d.key()
                + "? "
                + withValue
                + " item(s) have a value. The values are kept under _removed."
                + d.key()
                + " for 30 days, then dropped.",
            "Delete field",
            JOptionPane.YES_NO_OPTION)
        != JOptionPane.YES_OPTION) {
      return;
    }
    Background.run(
        () -> {
          service.deleteField(ctx.actor(), d.id());
          return null;
        },
        x -> show(sel),
        e -> ErrorDialog.show(this, e));
  }

  /** Reorder by swapping sort orders with the neighbour. */
  private void moveField(int delta) {
    int r = fields.getSelectedRow();
    int o = r + delta;
    Category sel = list.getSelectedValue();
    if (r < 0 || o < 0 || o >= fieldModel.rows.size() || sel == null) {
      return;
    }
    moveRow(r, delta > 0 ? o + 1 : o);
  }

  /**
   * Moves row {@code from} to before {@code to} (drag or ↑/↓, FIXES F-01) and saves the new order.
   * A field dropped next to another group's fields joins that group.
   */
  void moveRow(int from, int to) {
    Category sel = list.getSelectedValue();
    if (sel == null || from < 0 || from >= fieldModel.rows.size()) {
      return;
    }
    List<CustomFieldDef> order = new ArrayList<>(fieldModel.rows);
    CustomFieldDef moved = order.remove(from);
    int at = Math.max(0, Math.min(to > from ? to - 1 : to, order.size()));
    order.add(at, moved);
    List<String> groups = new ArrayList<>();
    for (CustomFieldDef d : order) {
      groups.add(d.groupName());
    }
    if (moved.categoryId().equals(sel.id())) {
      CustomFieldDef near = at > 0 ? order.get(at - 1) : order.size() > 1 ? order.get(1) : null;
      groups.set(at, near == null ? moved.groupName() : near.groupName());
    }
    List<java.util.UUID> ids = order.stream().map(CustomFieldDef::id).toList();
    int sel2 = at;
    Background.run(
        () -> {
          service.placeFields(ctx.actor(), sel.id(), ids, groups);
          return null;
        },
        x -> {
          show(sel);
          fields.getSelectionModel().setSelectionInterval(sel2, sel2);
        },
        e -> ErrorDialog.show(this, e));
  }

  /** Drag a field row to a new place (FIXES F-01). */
  private void installDrag() {
    fields.setDragEnabled(true);
    fields.setDropMode(javax.swing.DropMode.INSERT_ROWS);
    fields.setTransferHandler(
        new javax.swing.TransferHandler() {
          private static final long serialVersionUID = 1L;

          @Override
          public int getSourceActions(javax.swing.JComponent c) {
            return MOVE;
          }

          @Override
          protected java.awt.datatransfer.Transferable createTransferable(
              javax.swing.JComponent c) {
            return new java.awt.datatransfer.StringSelection(
                String.valueOf(fields.getSelectedRow()));
          }

          @Override
          public boolean canImport(javax.swing.TransferHandler.TransferSupport s) {
            return s.isDrop()
                && s.isDataFlavorSupported(java.awt.datatransfer.DataFlavor.stringFlavor);
          }

          @Override
          public boolean importData(javax.swing.TransferHandler.TransferSupport s) {
            try {
              int from =
                  Integer.parseInt(
                      (String)
                          s.getTransferable()
                              .getTransferData(java.awt.datatransfer.DataFlavor.stringFlavor));
              int to = ((javax.swing.JTable.DropLocation) s.getDropLocation()).getRow();
              moveRow(from, to);
              return true;
            } catch (java.awt.datatransfer.UnsupportedFlavorException
                | java.io.IOException
                | NumberFormatException e) {
              return false;
            }
          }
        });
  }

  /**
   * Reset to parent: a built-in row goes back to Inherit; an own field that overrides is removed.
   */
  private void resetToParent() {
    Category sel = list.getSelectedValue();
    if (sel == null) {
      return;
    }
    int b = builtins.selectedModelRow();
    if (b >= 0 && builtins.isFocusOwner()) {
      builtinModel.setValueAt(INHERIT, b, 1);
      status.setText("Built-in field set to Inherit; Save category to keep it");
      return;
    }
    int r = fields.selectedModelRow();
    if (r < 0) {
      status.setText("Select a field or a built-in field first");
      return;
    }
    CustomFieldDef d = fieldModel.rows.get(r);
    Background.run(
        () -> {
          service.resetField(ctx.actor(), sel.id(), d.key());
          return null;
        },
        x -> {
          status.setText(d.label() + " now comes from the parent");
          show(sel);
        },
        e -> ErrorDialog.show(this, e));
  }

  /** Copy fields from… another category (SPEC M9.2, FIXES F-01). */
  private void copyFrom() {
    Category sel = list.getSelectedValue();
    if (sel == null) {
      return;
    }
    var pick =
        dev.homelabinv.desktop.components.Pickers.category(
            ctx, "copyFrom", all, c -> !c.id().equals(sel.id()), "not this category");
    JPanel p = new JPanel(new MigLayout("insets 0, wrap 1", "[360!,fill]"));
    p.add(new JLabel("Copy the fields of"));
    p.add(pick);
    if (JOptionPane.showConfirmDialog(
                this, p, "Copy fields into " + sel.name(), JOptionPane.OK_CANCEL_OPTION)
            != JOptionPane.OK_OPTION
        || !pick.resolveTyped()
        || pick.value() == null) {
      return;
    }
    Category from = pick.value();
    Background.run(
        () -> service.copyFields(ctx.actor(), from.id(), sel.id()),
        n -> {
          status.setText("Copied " + n + " field(s) from " + from.name());
          reload(sel.id());
        },
        e -> ErrorDialog.show(this, e));
  }

  static final String INHERIT = "Inherit";

  private void addType() {
    Category sel = list.getSelectedValue();
    String n = sel == null ? null : JOptionPane.showInputDialog(this, "New type in " + sel.name());
    if (n == null || n.isBlank()) {
      return;
    }
    Background.run(
        () -> service.addType(ctx.actor(), sel.id(), n),
        t -> show(sel),
        e -> ErrorDialog.show(this, e));
  }

  private void renameType() {
    Category sel = list.getSelectedValue();
    var t = typeList.getSelectedValue();
    if (sel == null || t == null) {
      return;
    }
    String n =
        (String)
            JOptionPane.showInputDialog(
                this,
                "Rename " + t.name(),
                "Rename type",
                JOptionPane.PLAIN_MESSAGE,
                null,
                null,
                t.name());
    if (n == null || n.isBlank()) {
      return;
    }
    Background.run(
        () -> {
          service.renameType(ctx.actor(), t.id(), n);
          return null;
        },
        x -> show(sel),
        e -> ErrorDialog.show(this, e));
  }

  private void deleteType() {
    Category sel = list.getSelectedValue();
    var t = typeList.getSelectedValue();
    if (sel == null || t == null) {
      return;
    }
    Background.run(
        () -> {
          service.deleteType(ctx.actor(), t.id());
          return null;
        },
        x -> show(sel),
        e -> ErrorDialog.show(this, e));
  }

  private void mergeType() {
    Category sel = list.getSelectedValue();
    var t = typeList.getSelectedValue();
    if (sel == null || t == null || typeModel.size() < 2) {
      return;
    }
    List<Object> others = new ArrayList<>();
    for (int i = 0; i < typeModel.size(); i++) {
      if (!typeModel.get(i).id().equals(t.id())) {
        others.add(typeModel.get(i).name());
      }
    }
    Object into =
        JOptionPane.showInputDialog(
            this,
            "Move every " + t.name() + " item to",
            "Merge type",
            JOptionPane.PLAIN_MESSAGE,
            null,
            others.toArray(),
            others.get(0));
    if (into == null) {
      return;
    }
    var target =
        java.util.stream.IntStream.range(0, typeModel.size())
            .mapToObj(typeModel::get)
            .filter(x -> x.name().equals(into))
            .findFirst()
            .orElseThrow();
    Background.run(
        () -> service.mergeType(ctx.actor(), t.id(), target.id()),
        n -> {
          status.setText("Moved " + n + " item(s) to " + target.name());
          show(sel);
        },
        e -> ErrorDialog.show(this, e));
  }

  private String nameOf(java.util.UUID id) {
    return all.stream()
        .filter(x -> x.id().equals(id))
        .map(Category::name)
        .findFirst()
        .orElse("the parent");
  }

  private String[] groups() {
    java.util.Set<String> g = new java.util.TreeSet<>();
    g.add("");
    fieldModel.rows.forEach(
        d -> {
          if (d.groupName() != null) {
            g.add(d.groupName());
          }
        });
    return g.toArray(String[]::new);
  }

  static String defaultText(CustomFieldDef d) {
    Object v = d.defaultValue();
    if (v == null) {
      return "";
    }
    if (v instanceof Boolean b) {
      return b ? "yes" : "no";
    }
    if (v instanceof List<?> l) {
      return String.join(", ", l.stream().map(String::valueOf).toList());
    }
    return v instanceof java.math.BigDecimal b
        ? b.stripTrailingZeros().toPlainString()
        : v.toString();
  }

  /** The typed default as the value the field stores (yes/no, number, list, text). */
  static Object parseDefault(FieldType t, String text) {
    String s = text == null ? "" : text.trim();
    if (s.isEmpty()) {
      return null;
    }
    return switch (t) {
      case BOOL -> s.equalsIgnoreCase("yes") || s.equalsIgnoreCase("true") || s.equals("1");
      case MULTI_SELECT -> {
        List<String> out = new ArrayList<>();
        for (String x : s.split(",")) {
          if (!x.isBlank()) {
            out.add(x.trim());
          }
        }
        yield out;
      }
      case INT, DECIMAL -> {
        try {
          yield new java.math.BigDecimal(s.replace(',', '.'));
        } catch (NumberFormatException e) {
          yield s;
        }
      }
      default -> s;
    };
  }

  /** Built-in fields: this category's choice (editable) and what applies. */
  final class BuiltinModel extends AbstractTableModel {
    private static final long serialVersionUID = 1L;
    private final List<dev.homelabinv.core.domain.BuiltinField> rows =
        List.of(dev.homelabinv.core.domain.BuiltinField.values());
    private final java.util.Map<dev.homelabinv.core.domain.BuiltinField, String> own =
        new java.util.EnumMap<>(dev.homelabinv.core.domain.BuiltinField.class);
    private dev.homelabinv.core.service.CategoryForm fm;

    void set(Category c, dev.homelabinv.core.service.CategoryForm f) {
      fm = f;
      own.clear();
      for (var bf : rows) {
        var m = c.ownMode(bf);
        own.put(bf, m == null ? INHERIT : label(m));
      }
      fireTableDataChanged();
    }

    /** What to store in builtin_fields: the rows not set to Inherit. */
    java.util.Map<String, String> own() {
      java.util.Map<String, String> out = new java.util.TreeMap<>();
      own.forEach(
          (bf, v) -> {
            if (!INHERIT.equals(v)) {
              out.put(bf.key(), v.toLowerCase(java.util.Locale.ROOT));
            }
          });
      return out;
    }

    static String label(dev.homelabinv.core.domain.FieldMode m) {
      return switch (m) {
        case SHOWN -> "Shown";
        case REQUIRED -> "Required";
        case HIDDEN -> "Hidden";
      };
    }

    @Override
    public int getRowCount() {
      return rows.size();
    }

    @Override
    public int getColumnCount() {
      return 3;
    }

    @Override
    public String getColumnName(int c) {
      return switch (c) {
        case 0 -> "Field";
        case 1 -> "In this category";
        default -> "Applies";
      };
    }

    @Override
    public boolean isCellEditable(int r, int c) {
      return c == 1;
    }

    @Override
    public Object getValueAt(int r, int c) {
      var bf = rows.get(r);
      return switch (c) {
        case 0 -> bf.label();
        case 1 -> own.getOrDefault(bf, INHERIT);
        default -> {
          if (fm == null) {
            yield "";
          }
          String v = label(fm.mode(bf));
          yield fm.inheritedModes().contains(bf) ? v + " (inherited)" : v;
        }
      };
    }

    @Override
    public void setValueAt(Object v, int r, int c) {
      var bf = rows.get(r);
      String s = v == null ? INHERIT : v.toString();
      if ("Required".equals(s) && !bf.requirable()) {
        status.setText(bf.label() + " can be shown or hidden, not required");
        return;
      }
      own.put(bf, s);
      fireTableRowsUpdated(r, r);
    }
  }

  /** Field table. */
  final class FieldModel extends AbstractTableModel {
    private final List<String> cols =
        Arrays.asList("Key", "Label", "Type", "Group", "Default", "Req.", "From");
    List<CustomFieldDef> rows = new ArrayList<>();
    UUID category;

    void set(UUID cat, List<CustomFieldDef> r) {
      category = cat;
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
      CustomFieldDef d = rows.get(r);
      return switch (c) {
        case 0 -> d.key();
        case 1 -> d.label();
        case 2 -> dev.homelabinv.core.i18n.Labels.of(d.type());
        case 3 -> d.groupName();
        case 4 -> defaultText(d);
        case 5 -> d.required() ? "yes" : "";
        default ->
            d.categoryId().equals(category) ? "" : "inherited from " + nameOf(d.categoryId());
      };
    }
  }
}
