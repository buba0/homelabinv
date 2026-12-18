package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Manufacturer;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.ManufacturerDao;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.Node;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.FieldErrors;
import dev.homelabinv.desktop.components.ItemColumns;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import net.miginfocom.swing.MigLayout;

/**
 * New / Edit item (SPEC 12.4 "Item form"): category first, because it decides the custom fields
 * below; inline validation; Ctrl+S saves, Esc cancels and warns about unsaved changes.
 */
public final class ItemFormDialog extends JDialog {
  /** What the form needs, loaded off the EDT before it opens. */
  record Data(
      List<Category> categories,
      List<Manufacturer> manufacturers,
      List<Node> locations,
      List<String> tags,
      Map<UUID, List<CustomFieldDef>> fields,
      Map<UUID, dev.homelabinv.core.service.CategoryForm> forms,
      Map<UUID, List<dev.homelabinv.core.domain.CategoryType>> types,
      List<String> itemTypes,
      List<dev.homelabinv.core.domain.ConditionDef> conditions,
      java.util.Set<UUID> hidden) {}

  /** Form rows per built-in field (FIXES F-01); rack position and interfaces live elsewhere. */
  static final Map<dev.homelabinv.core.domain.BuiltinField, String> BUILTIN_ROWS =
      Map.ofEntries(
          Map.entry(dev.homelabinv.core.domain.BuiltinField.MANUFACTURER, "manufacturer_id"),
          Map.entry(dev.homelabinv.core.domain.BuiltinField.MODEL, "model"),
          Map.entry(dev.homelabinv.core.domain.BuiltinField.PART_NUMBER, "part_number"),
          Map.entry(dev.homelabinv.core.domain.BuiltinField.SERIAL_NUMBER, "serial_number"),
          Map.entry(dev.homelabinv.core.domain.BuiltinField.HOSTNAME, "hostname"),
          Map.entry(dev.homelabinv.core.domain.BuiltinField.PRIMARY_IP, "primary_ip"),
          Map.entry(dev.homelabinv.core.domain.BuiltinField.OS, "os"),
          Map.entry(dev.homelabinv.core.domain.BuiltinField.FIRMWARE, "firmware"),
          Map.entry(dev.homelabinv.core.domain.BuiltinField.POWER_DRAW, "power_draw_w"),
          Map.entry(dev.homelabinv.core.domain.BuiltinField.RACK_POSITION, "rack_position"),
          Map.entry(dev.homelabinv.core.domain.BuiltinField.QUANTITY, "quantity"));

  /**
   * FIXES F-14: a rack position to prefill in the next new-item form (Rack → New item here…).
   * Consumed by the next form built on the EDT.
   */
  private static ItemService.RackPos nextRack;

  /** Opens a new-item form in {@code rack} with the lowest U and face filled in (F-14). */
  public static void openInRack(
      Window owner,
      AppContext ctx,
      Location rack,
      int u,
      int height,
      dev.homelabinv.core.domain.RackFace face,
      Consumer<Item> onSaved) {
    nextRack = new ItemService.RackPos(u, height, face);
    open(owner, ctx, null, rack, onSaved, Mode.FULL, null);
  }

  private final AppContext ctx;
  private final Item existing;
  private final Data data;
  private final FieldErrors errors = new FieldErrors();
  private final dev.homelabinv.desktop.components.Picker<Category> category;
  private final JTextField name = new JTextField(30);
  // FIXES F-07: autocomplete from values typed before
  private final dev.homelabinv.desktop.components.CompletionField manufacturer;
  private final dev.homelabinv.desktop.components.CompletionField model;
  private final dev.homelabinv.desktop.components.CompletionField partNumber;
  private final JTextField serial = new JTextField();
  // FIXES F-03: conditions come from the table (active ones, plus the item's own)
  private final JComboBox<Condition> condition = new JComboBox<>();
  private final JComboBox<Status> status =
      dev.homelabinv.desktop.theme.Codes.combo(ItemService.INITIAL_STATUSES.toArray(Status[]::new));
  private final dev.homelabinv.desktop.components.Picker<Location> locationPick;
  private final dev.homelabinv.desktop.components.Picker<Item> parent;
  private final dev.homelabinv.desktop.components.CompletionField slot;
  private final JTextField hostname = new JTextField();
  private final JTextField ip = new JTextField();
  private final dev.homelabinv.desktop.components.CompletionField os;
  private final dev.homelabinv.desktop.components.CompletionField firmware;
  private final JTextField power = new JTextField();
  // FIXES F-14/F-15: rack position (lowest U, blank = not racked), height and depth
  private final JTextField rackU = new JTextField(4);
  private final javax.swing.JSpinner rackHeight =
      new javax.swing.JSpinner(new javax.swing.SpinnerNumberModel(1, 1, 60, 1));
  private final JComboBox<dev.homelabinv.core.domain.RackFace> rackDepth =
      new JComboBox<>(dev.homelabinv.core.domain.RackFace.values());
  private final JTextField url = new JTextField();
  private final JTextField quantity = new JTextField();
  private final JTextField unit = new JTextField("pcs");
  private final JTextField minQuantity = new JTextField();
  private final dev.homelabinv.desktop.components.CompletionField tags;
  private final JTextArea description = new JTextArea(3, 30);
  private final JPanel customPanel =
      new JPanel(new MigLayout("insets 0, wrap 2", "[right]rel[grow,fill]"));
  private final Map<String, Supplier<Object>> customInputs = new LinkedHashMap<>();

  /** Values typed so far, kept when the custom fields are rebuilt (B-04, category changes). */
  private final Map<String, Object> typed = new LinkedHashMap<>();

  /** Fields on this item only ({@code custom._extra}, FIXES B-04): label, type, value. */
  private final List<Map<String, Object>> extraFields = new ArrayList<>();

  private final Map<String, Supplier<Object>> extraInputs = new LinkedHashMap<>();
  private boolean extraTouched;
  private final JButton save = new JButton("Save");
  // FIXES F-08: Save & New keeps category, type and location; Save & Duplicate keeps everything
  // but the fields that identify one item
  private final JButton saveAnother = new JButton("Save & New");
  private final JButton saveDuplicate = new JButton("Save & Duplicate");
  static final int CLOSE = 0;
  static final int NEW = 1;
  static final int DUPLICATE = 2;
  static final int PRINT = 3;
  private final JButton savePrint = new JButton("Save & Print");

  /** Open item windows (FIXES F-08: several at once, each with its own state). */
  static final List<ItemFormDialog> OPEN = new java.util.concurrent.CopyOnWriteArrayList<>();

  private static int counter;
  private String baseTitle;
  private Location location;

  /** "Make this the default location" / "Default location · clear" under the location. */
  private final JLabel defaultLocationLink = new JLabel();

  private Map<String, Object> snapshot;
  private Item result;
  private Consumer<Item> onSaved = i -> {};

  /**
   * Creates a new item in place of {@link ItemService#create} (Reassign Label → A new item,
   * LABEL-REASSIGN.md 3.2: the label's code moves onto the item as it is saved).
   */
  @FunctionalInterface
  public interface Creator {
    Item create(Map<String, Object> fields, Map<String, Object> custom, List<String> tags)
        throws Exception;
  }

  /** Set for a new item that takes an existing label's code (null otherwise). */
  private Creator creator;

  /** What a new-item form is for (PENDING-LABELS.md 5.2, 5.4). */
  public enum Purpose {
    /** Add Item. */
    ITEM,
    /** Reassign Label → a new item (LABEL-REASSIGN.md 3.2): Save only. */
    REASSIGN,
    /** Fill a pending label: Fill, Fill &amp; Next, Save as Draft. */
    FILL,
    /** Edit a pending label's draft: no required fields, no status or condition. */
    DRAFT
  }

  /**
   * The pending label behind a Fill or Edit Draft form (PENDING-LABELS.md 5.2): it creates the item
   * (so the code is the label's and auto-print never fires), stores drafts and explains failures.
   */
  public interface LabelHost {
    /** The fill transaction; runs off the EDT. */
    Item fill(Map<String, Object> fields, Map<String, Object> custom, List<String> tags)
        throws Exception;

    /**
     * After a fill, on the EDT. {@code next}: Fill &amp; Next (the form is cleared, stays open).
     */
    void filled(ItemFormDialog form, Item item, boolean next);

    /** Save as Draft / Keep: stores {@code draft}, then runs {@code then} on the EDT. */
    void saveDraft(
        ItemFormDialog form, dev.homelabinv.core.service.LabelDraft draft, Runnable then);

    /** Failures the label explains itself (someone else filled it, …); true when handled. */
    boolean failed(ItemFormDialog form, Throwable e);

    /** The window closed. */
    void closed(ItemFormDialog form);
  }

  private Purpose purpose = Purpose.ITEM;
  private LabelHost host;

  /** Quick add (SPEC 7.4: category, name, location, serial) or the full form. */
  public enum Mode {
    QUICK,
    FULL
  }

  /** Rows that quick add shows (SPEC 7.4). */
  private static final java.util.Set<String> QUICK_ROWS =
      java.util.Set.of("category_id", "name", "location_id", "serial_number");

  private final Map<String, List<JComponent>> rows = new LinkedHashMap<>();
  private final Map<String, String> rowLabels = new LinkedHashMap<>();
  private final Map<String, Supplier<String>> rowText = new LinkedHashMap<>();
  private boolean quick;

  // FIXES F-02: the Type row, shown only when the category has types
  private final JPanel typeHolder = new JPanel(new MigLayout("insets 0, gap 4, wrap 4", ""));
  private final List<JCheckBox> typeChecks = new ArrayList<>();
  private JComboBox<String> typeCombo;
  private List<String> initialTypes = List.of();

  /** Custom fields whose input still shows the category default (lighter until changed). */
  private final java.util.Set<String> showingDefault = new java.util.HashSet<>();

  private final List<JComponent> fullOnly = new java.util.ArrayList<>();
  private final JButton fullForm = new JButton("Full form…");
  private Item template;

  private ItemFormDialog(Window owner, AppContext ctx, Item existing, Data data, Location preset) {
    this(owner, ctx, existing, data, preset, Mode.FULL, null);
  }

  private ItemFormDialog(
      Window owner,
      AppContext ctx,
      Item existing,
      Data data,
      Location preset,
      Mode mode,
      Item template) {
    super(
        owner,
        existing == null ? "New item" : "Edit " + existing.assetTag(),
        ModalityType.MODELESS); // FIXES F-08: the main window and other forms stay usable
    this.ctx = ctx;
    this.existing = existing;
    this.data = data;
    this.location = preset;
    this.template = template;
    Item src = existing != null ? existing : template;
    if (src != null) {
      for (Map<String, Object> f : dev.homelabinv.core.service.CustomFields.extraOf(src.custom())) {
        extraFields.add(new LinkedHashMap<>(f));
      }
    }
    var sugg = new dev.homelabinv.core.service.SuggestionService(ctx.db());
    manufacturer =
        new dev.homelabinv.desktop.components.CompletionField("mfr", sugg::manufacturers);
    manufacturer.setName("manufacturer");
    model =
        new dev.homelabinv.desktop.components.CompletionField(
            "model:", () -> sugg.column("model", null));
    model.setName("model");
    model.setShowNew(false);
    partNumber =
        new dev.homelabinv.desktop.components.CompletionField(
            "part:", () -> sugg.column("part_number", null));
    partNumber.setName("partNumber");
    partNumber.setShowNew(false);
    slot = completion("slot", () -> sugg.column("slot", null));
    os = completion("os", () -> sugg.column("os", null));
    firmware = completion("firmware", () -> sugg.column("firmware", null));
    tags = new dev.homelabinv.desktop.components.CompletionField("tags", sugg::tags, true);
    tags.setName("tags");
    // model narrowed to the manufacturer, part number to the model
    manufacturer.addFocusListener(
        new java.awt.event.FocusAdapter() {
          @Override
          public void focusLost(java.awt.event.FocusEvent e) {
            String m = manufacturer.getText().trim();
            model.retarget("model:" + m, () -> sugg.column("model", m.isEmpty() ? null : m));
          }
        });
    model.addFocusListener(
        new java.awt.event.FocusAdapter() {
          @Override
          public void focusLost(java.awt.event.FocusEvent e) {
            String m = model.getText().trim();
            partNumber.retarget(
                "part:" + m, () -> sugg.column("part_number", m.isEmpty() ? null : m));
          }
        });
    name.setName("name");
    serial.setName("serial");
    save.setName("saveButton");
    // FIXES F-05: pickers instead of a combo, a location button and a typed parent tag
    // SPEC-MENUS 9.1: hidden categories left out; editors can create one right here
    category =
        dev.homelabinv.desktop.components.Pickers.categoryForItems(
            ctx,
            "category",
            data.categories(),
            data.hidden(),
            existing != null
                ? existing.categoryId()
                : template != null ? template.categoryId() : null,
            made -> {
              data.categories().add(made.category());
              data.fields().put(made.category().id(), made.fields());
              data.forms().put(made.category().id(), made.form());
              data.types().put(made.category().id(), List.of());
            });
    locationPick =
        dev.homelabinv.desktop.components.Pickers.location(
            ctx, "location", data.locations(), l -> true, null);
    defaultLocationLink.setName("defaultLocationLink");
    defaultLocationLink.setFont(dev.homelabinv.desktop.ui.Ui.secondary());
    defaultLocationLink.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
    defaultLocationLink.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            toggleDefaultLocation();
          }
        });
    locationPick.onChange(
        l -> {
          location = l;
          updateDefaultLocationLink();
          if (rows.containsKey("rack_position")) {
            applyVisibility();
            getContentPane().revalidate();
          }
        });
    parent =
        dev.homelabinv.desktop.components.Pickers.item(
            ctx, "parent", i -> !i.consumable(), "consumables can't hold other items");
    status.setSelectedItem(Status.IN_STOCK);
    Condition dflt = Condition.GOOD;
    for (var cd : data.conditions()) {
      if (cd.active()) {
        condition.addItem(cd.condition());
      }
      if (cd.isDefault()) {
        dflt = cd.condition();
      }
    }
    dev.homelabinv.desktop.theme.Codes.labels(condition);
    condition.setName("condition");
    condition.setSelectedItem(dflt);

    JPanel f = new JPanel(new MigLayout("insets 12, wrap 2, hidemode 3", "[right]rel[grow,fill]"));
    // SPEC-MENUS 9.1: a small + next to the field opens the New Category dialog
    JPanel catRow = new JPanel(new MigLayout("insets 0, gap 4", "[grow,fill][]"));
    catRow.add(category);
    JButton newCat = new JButton(dev.homelabinv.desktop.ui.Icons.get("plus", 16));
    newCat.setName("newCategoryButton");
    newCat.setToolTipText("New category…");
    newCat.setEnabled(ctx.can(dev.homelabinv.core.domain.Action.EDIT_CATEGORIES));
    newCat.setFocusable(false);
    newCat.addActionListener(e -> category.runCreate(""));
    catRow.add(newCat, Ui.w(26) + ", " + Ui.h(26));
    row(f, "Category •", catRow, "category_id");
    typeHolder.setOpaque(false);
    typeHolder.setName("typeHolder");
    row(f, "Type", typeHolder, "types");
    row(f, "Name •", name, "name");
    row(f, "Manufacturer", manufacturer, "manufacturer_id");
    row(f, "Model", model, "model");
    row(f, "Part number", partNumber, "part_number");
    row(f, "Serial", serial, "serial_number");
    row(f, "Condition", condition, "item_condition");
    rowText.put("manufacturer_id", manufacturer::getText);
    rowText.put("model", model::getText);
    rowText.put("part_number", partNumber::getText);
    rowText.put("serial_number", serial::getText);
    rowText.put("hostname", hostname::getText);
    rowText.put("primary_ip", ip::getText);
    rowText.put("os", os::getText);
    rowText.put("firmware", firmware::getText);
    rowText.put("power_draw_w", power::getText);
    if (existing == null) {
      row(f, "Status", status, "status");
      row(f, "Location •", locationPick, "location_id");
      f.add(defaultLocationLink, "skip 1, hidemode 3");
      row(f, "or inside item", parent, "parent_id");
      row(f, "Slot", slot, "slot");
      row(f, "Tags", tags, "tags");
      tags.setToolTipText("Comma-separated, e.g. 10gbe, spare");
    } else if (existing.parentId() != null) {
      row(f, "Slot", slot, "slot");
    }
    row(f, "Hostname", hostname, "hostname");
    row(f, "IP", ip, "primary_ip");
    row(f, "OS", os, "os");
    row(f, "Firmware", firmware, "firmware");
    row(f, "Power (W)", power, "power_draw_w");
    rackU.setName("rackU");
    rackHeight.setName("rackHeight");
    rackDepth.setName("rackDepth");
    rackDepth.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public java.awt.Component getListCellRendererComponent(
              javax.swing.JList<?> list, Object v, int i, boolean sel, boolean focus) {
            return super.getListCellRendererComponent(
                list,
                v == null ? "" : depthLabel((dev.homelabinv.core.domain.RackFace) v),
                i,
                sel,
                focus);
          }
        });
    JPanel rackRow = new JPanel(new MigLayout("insets 0", "[]rel[50!]para[]rel[60!]para[]rel[]"));
    rackRow.add(new JLabel("lowest U"));
    rackRow.add(rackU);
    rackRow.add(new JLabel("Height (U)"));
    rackRow.add(rackHeight);
    rackRow.add(new JLabel("Depth"));
    rackRow.add(rackDepth);
    rackU.setToolTipText("Blank: not mounted at a U");
    row(f, "Rack position", rackRow, "rack_position");
    rowText.put("rack_position", rackU::getText);
    if (existing == null && nextRack != null) {
      rackU.setText(String.valueOf(nextRack.uStart()));
      rackHeight.setValue(nextRack.uHeight());
      rackDepth.setSelectedItem(nextRack.face());
      nextRack = null;
    }
    row(f, "Link", url, "external_url");
    JLabel qLabel = new JLabel("Quantity");
    JPanel qp = new JPanel(new MigLayout("insets 0", "[60!]rel[50!]rel[]rel[60!]"));
    qp.add(quantity);
    qp.add(unit);
    qp.add(new JLabel("min"));
    qp.add(minQuantity);
    f.add(qLabel);
    f.add(qp);
    rows.put("quantity", List.of(qLabel, qp));
    rowLabels.put("quantity", "Quantity");
    JLabel dLabel = new JLabel("Description");
    JScrollPane dScroll = new JScrollPane(description);
    JLabel cLabel = new JLabel("Custom fields");
    f.add(dLabel, "top");
    f.add(dScroll);
    f.add(cLabel, "span 2, gaptop 8, left");
    f.add(customPanel, "span 2, growx");
    fullOnly.addAll(List.of(dLabel, dScroll, cLabel, customPanel));
    f.add(errors.register("custom", customPanel), "span 2, skip 0");

    // FIXES F-01: picking a category rebuilds the form at once from the category's choices
    category.onChange(
        a -> {
          buildTypes(List.of());
          buildCustom();
          applyVisibility();
          fitToScreen();
        });
    if (existing != null) {
      fill(existing);
      quantity.setEnabled(false);
    } else if (template != null) {
      // SPEC-MENUS 3.5 Duplicate: prefilled without tag, serial and MACs
      fill(template);
      serial.setText("");
      if (preset != null) {
        locationPick.setValue(preset);
      }
    } else if (preset != null) {
      locationPick.setValue(preset);
    } else {
      // this computer's default location (Settings → This computer, or "Make default" below)
      Location def = dev.homelabinv.desktop.ui.DefaultLocation.find(ctx.cfg(), data.locations());
      if (def != null) {
        locationPick.setValue(def);
      }
    }
    updateDefaultLocationLink();
    initialTypes = existing != null || template != null ? List.copyOf(data.itemTypes()) : List.of();
    buildTypes(initialTypes);
    buildCustom();
    applyVisibility();

    JButton cancel = new JButton("Cancel");
    JPanel buttons = new JPanel(new MigLayout("insets 0 12 12 12", "push[][][][][][]"));
    if (existing == null) {
      buttons.add(fullForm);
      buttons.add(saveDuplicate);
      buttons.add(saveAnother);
      saveAnother.setName("saveNewButton");
      saveDuplicate.setName("saveDuplicateButton");
      saveAnother.setToolTipText(
          dev.homelabinv.desktop.actions.Shortcuts.tip("Save & New", "form.saveAnother"));
      saveDuplicate.setToolTipText(
          dev.homelabinv.desktop.actions.Shortcuts.tip(
              "Save & Duplicate: keep everything but serial and hostname", "form.saveDuplicate"));
      fullForm.setName("fullFormButton");
      fullForm.setVisible(false);
      fullForm.addActionListener(a -> setQuick(false));
    }
    if (ctx.can(dev.homelabinv.core.domain.Action.PRINT_LABELS)) {
      buttons.add(savePrint);
      savePrint.setName("savePrintButton");
      savePrint.setToolTipText(
          dev.homelabinv.desktop.actions.Shortcuts.tip(
              "Save & Print: save, then open the label printing window", "form.saveAndPrint"));
      savePrint.addActionListener(a -> save(PRINT));
      getRootPane()
          .registerKeyboardAction(
              e -> save(PRINT),
              dev.homelabinv.desktop.actions.Shortcuts.key("form.saveAndPrint"),
              JComponent.WHEN_IN_FOCUSED_WINDOW);
    }
    buttons.add(save);
    buttons.add(cancel);
    save.addActionListener(a -> save(CLOSE));
    saveAnother.addActionListener(a -> save(NEW));
    saveDuplicate.addActionListener(a -> save(DUPLICATE));
    cancel.addActionListener(a -> cancel());
    getRootPane().setDefaultButton(save);
    JPanel root = new JPanel(new MigLayout("insets 0, wrap 1", "[grow,fill]", "[grow,fill][]"));
    JScrollPane sp = new JScrollPane(f);
    sp.setBorder(null);
    sp.getVerticalScrollBar().setUnitIncrement(16);
    root.add(sp);
    root.add(buttons);
    setContentPane(root);
    JComponent rp = getRootPane();
    rp.putClientProperty("hlinv.save", (Runnable) this::primary); // File → Save
    rp.registerKeyboardAction(
        e -> primary(),
        dev.homelabinv.desktop.actions.Shortcuts.key("file.save"),
        JComponent.WHEN_IN_FOCUSED_WINDOW);
    rp.registerKeyboardAction(
        e -> save(NEW),
        dev.homelabinv.desktop.actions.Shortcuts.key("form.saveAnother"),
        JComponent.WHEN_IN_FOCUSED_WINDOW);
    if (existing == null) {
      rp.registerKeyboardAction(
          e -> save(DUPLICATE),
          dev.homelabinv.desktop.actions.Shortcuts.key("form.saveDuplicate"),
          JComponent.WHEN_IN_FOCUSED_WINDOW);
    }
    rp.registerKeyboardAction(
        e -> cancel(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
    // Mod+W closes this window, asking first when something changed (FIXES F-08)
    rp.registerKeyboardAction(
        e -> cancel(),
        dev.homelabinv.desktop.actions.Shortcuts.key("file.close"),
        JComponent.WHEN_IN_FOCUSED_WINDOW);
    setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
    addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosing(WindowEvent e) {
            cancel();
          }

          @Override
          public void windowOpened(WindowEvent e) {
            initialFocus();
          }
        });
    // The window manager may activate the window after WINDOW_OPENED; on that first activation
    // the focus manager gives the focus to the window's first component, overriding the request
    // made in windowOpened (the field the form wanted, e.g. Name, lost to the category picker).
    // So ask again once the window really has the focus.
    addWindowFocusListener(
        new java.awt.event.WindowAdapter() {
          private boolean first = true;

          @Override
          public void windowGainedFocus(WindowEvent e) {
            boolean once = first;
            first = false;
            javax.swing.SwingUtilities.invokeLater(
                () -> {
                  // the first time always; later only when the focus came back to the category
                  // picker although the category is already chosen (a closing Fill Label box or
                  // a draft applied while the window was inactive left it there)
                  java.awt.Component fo = getFocusOwner();
                  boolean stuckOnCategory =
                      fo == category.field()
                          && selectedCategory() != null
                          && firstEmpty() != category;
                  if (once || stuckOnCategory) {
                    initialFocus();
                  }
                });
          }
        });
    // the same, when the focus reaches the category picker late (after the check above ran):
    // until the user first presses a key or a mouse button in this window, focus landing on the
    // picker with the category already chosen moves on to the first empty field. Tabbing or
    // clicking into the picker is a press, so it is left alone.
    java.awt.event.AWTEventListener acted =
        ev -> {
          int id = ev.getID();
          if ((id == java.awt.event.KeyEvent.KEY_PRESSED
                  || id == java.awt.event.MouseEvent.MOUSE_PRESSED)
              && ev.getSource() instanceof java.awt.Component c
              && (c == this || javax.swing.SwingUtilities.getWindowAncestor(c) == this)) {
            userActed = true;
          }
        };
    java.awt.Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            acted, java.awt.AWTEvent.KEY_EVENT_MASK | java.awt.AWTEvent.MOUSE_EVENT_MASK);
    addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosed(WindowEvent e) {
            java.awt.Toolkit.getDefaultToolkit().removeAWTEventListener(acted);
          }
        });
    category
        .field()
        .addFocusListener(
            new java.awt.event.FocusAdapter() {
              @Override
              public void focusGained(java.awt.event.FocusEvent e) {
                if (!e.isTemporary()
                    && !userActed
                    && selectedCategory() != null
                    && firstEmpty() != category) {
                  javax.swing.SwingUtilities.invokeLater(ItemFormDialog.this::initialFocus);
                }
              }
            });
    fitToScreen();
    setLocationRelativeTo(owner);
    snapshot = values();
  }

  /** Set by the first key or mouse press in this window; see the category focus listener. */
  private boolean userActed;

  /** Where the cursor starts: a new item at its category (it decides the fields), else Name. */
  private void initialFocus() {
    if (host != null) {
      focusFirstEmpty(); // PENDING-LABELS 5.5
    } else if (existing == null && selectedCategory() == null) {
      category.requestFocusInWindow();
    } else {
      name.requestFocusInWindow();
    }
  }

  /** Opens the form (new when {@code existing} is null); {@code onSaved} runs on the EDT. */
  public static void open(
      Window owner, AppContext ctx, Item existing, Location preset, Consumer<Item> onSaved) {
    open(owner, ctx, existing, preset, onSaved, Mode.FULL, null);
  }

  /**
   * Opens a new-item form in {@code mode}, optionally prefilled from {@code template} (Duplicate,
   * SPEC-MENUS 3.5: everything but tag, serial and MACs).
   */
  public static void open(
      Window owner,
      AppContext ctx,
      Item existing,
      Location preset,
      Consumer<Item> onSaved,
      Mode mode,
      Item template) {
    if (existing != null) {
      // FIXES F-08: Edit of an item that already has a window brings that window forward
      for (ItemFormDialog o : OPEN) {
        if (o.existing != null && o.existing.id().equals(existing.id()) && o.isDisplayable()) {
          o.toFront();
          o.requestFocus();
          return;
        }
      }
    }
    Background.run(
        () -> load(ctx, existing != null ? existing : template),
        data -> {
          ItemFormDialog d = new ItemFormDialog(owner, ctx, existing, data, preset, mode, template);
          d.onSaved = onSaved;
          if (existing == null && mode == Mode.QUICK) {
            d.setQuick(true);
          }
          d.cascade(owner);
          d.setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }

  /**
   * A new-item form for a label being reassigned (LABEL-REASSIGN.md 3.2): "From label HL-…" at the
   * top, only Save and Cancel, and {@code creator} creates the item (moving the code). Closing
   * without saving changes nothing.
   */
  public static void openForLabel(
      Window owner,
      AppContext ctx,
      String code,
      Location preset,
      Creator creator,
      Consumer<Item> onSaved) {
    Background.run(
        () -> load(ctx, null),
        data -> {
          ItemFormDialog d = new ItemFormDialog(owner, ctx, null, data, preset, Mode.FULL, null);
          d.onSaved = onSaved;
          d.lockToLabel(code, creator);
          d.cascade(owner);
          d.baseTitle = "New item · from label " + code;
          d.setTitle(d.baseTitle);
          d.setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }

  /**
   * A form for a pending label (PENDING-LABELS.md 5.2 Fill, 5.4 Edit Draft). {@code top} goes above
   * the fields (the locked code and its origin); {@code ready} runs on the EDT with the built form
   * before it shows, to prefill the draft. Buttons: Fill (Mod+S), Fill &amp; Next
   * (Mod+Shift+Enter), Save as Draft, Cancel; the draft form has Save Draft (Mod+S), Fill and
   * Cancel.
   */
  public static void openForPendingLabel(
      Window owner,
      AppContext ctx,
      Purpose purpose,
      String title,
      JComponent top,
      LabelHost host,
      Consumer<ItemFormDialog> ready) {
    Background.run(
        () -> load(ctx, null),
        data -> {
          ItemFormDialog d = new ItemFormDialog(owner, ctx, null, data, null, Mode.FULL, null);
          d.forPendingLabel(purpose, top, host);
          d.cascade(owner);
          d.baseTitle = title;
          d.setTitle(title);
          d.markClean();
          ready.accept(d); // prefills, then marks clean what counts as untyped
          d.setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }

  private void forPendingLabel(Purpose p, JComponent top, LabelHost h) {
    this.purpose = p;
    this.host = h;
    this.creator = h::fill;
    saveAnother.setVisible(false);
    saveDuplicate.setVisible(false);
    savePrint.setVisible(false); // the label is printed already
    JButton draftButton = new JButton(p == Purpose.DRAFT ? "Save Draft" : "Save as Draft");
    draftButton.setName("saveDraftButton");
    draftButton.addActionListener(e -> saveAsDraft(null));
    java.awt.Container buttons = save.getParent();
    if (p == Purpose.FILL) {
      save.setText("Fill");
      save.setToolTipText(dev.homelabinv.desktop.actions.Shortcuts.tip("Fill", "file.save"));
      JButton next = new JButton("Fill & Next");
      next.setName("fillNextButton");
      next.setToolTipText(
          dev.homelabinv.desktop.actions.Shortcuts.tip(
              "Fill, then wait for the next label", "form.saveAnother"));
      next.addActionListener(e -> save(NEW));
      fillNext = next;
      buttons.add(draftButton, 0);
      buttons.add(next, buttons.getComponentCount() - 2);
    } else {
      save.setText("Fill");
      save.setToolTipText("Turn this draft into an item now");
      buttons.add(draftButton, buttons.getComponentCount() - 2);
      getRootPane().setDefaultButton(draftButton);
    }
    if (top != null) {
      java.awt.Container old = getContentPane();
      JPanel wrap = new JPanel(new java.awt.BorderLayout());
      wrap.add(top, java.awt.BorderLayout.NORTH);
      wrap.add(old, java.awt.BorderLayout.CENTER);
      setContentPane(wrap);
    }
    if (location == null) {
      locationPick.setValue(null);
    }
    applyVisibility();
    fitToScreen();
  }

  private JButton fillNext;
  private boolean askedPending;

  /** A label code (prefix and number) typed alone into Name or Serial, or null. */
  private String labelCodeTyped() {
    for (JTextField t : List.of(name, serial)) {
      String v = t.getText().trim();
      if (v.matches("(?i)[a-z]{1,8}-?\\d{1,9}")
          && dev.homelabinv.core.service.LabelPoolService.normaliseTyped(v, 9) != null) {
        return v;
      }
    }
    return null;
  }

  /**
   * 7.1: "HL-… is a printed label waiting to be filled. Fill it instead?" Fill switches to the Fill
   * window and keeps what was typed (except the code itself).
   */
  private void offerFill(String code, int requested) {
    Object[] opts = {"Fill", "Save as a New Item", "Cancel"};
    int r =
        JOptionPane.showOptionDialog(
            this,
            code + " is a printed label waiting to be filled. Fill it instead?",
            getTitle(),
            JOptionPane.YES_NO_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            opts,
            opts[0]);
    if (r == 1) {
      askedPending = true;
      save(requested);
      return;
    }
    if (r != 0) {
      return;
    }
    for (JTextField t : List.of(name, serial)) {
      String v = t.getText().trim();
      if (code.equals(
          dev.homelabinv.core.service.LabelPoolService.normaliseTyped(v, code.length()))) {
        t.setText("");
      } else if (v.matches("(?i)[a-z]{1,8}-?\\d{1,9}")) {
        t.setText(""); // the typed form of the code (hl612)
      }
    }
    dev.homelabinv.core.service.LabelDraft typed = draftFromForm(null);
    snapshot = values();
    Window o = getOwner();
    dispose();
    dev.homelabinv.desktop.labels.FillWindow.openWithTyped(o, ctx, code, typed);
  }

  /**
   * A plain new-item form, prefilled by {@code ready} on the EDT (Copy to new item after a fill
   * conflict, PENDING-LABELS.md 7.4).
   */
  public static void openNew(
      Window owner, AppContext ctx, Consumer<ItemFormDialog> ready, Consumer<Item> onSaved) {
    Background.run(
        () -> load(ctx, null),
        data -> {
          ItemFormDialog d = new ItemFormDialog(owner, ctx, null, data, null, Mode.FULL, null);
          d.onSaved = onSaved;
          d.cascade(owner);
          ready.accept(d);
          d.setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }

  /** Runs Save / Fill as if clicked (after "Fill it anyway?", PENDING-LABELS.md 5.1). */
  public void submit() {
    save(CLOSE);
  }

  /** Mod+S: Save (Fill for a pending label, Save Draft on the draft form). */
  private void primary() {
    if (purpose == Purpose.DRAFT) {
      saveAsDraft(null);
    } else {
      save(CLOSE);
    }
  }

  /** What the form is for. */
  public Purpose purpose() {
    return purpose;
  }

  /** Calls {@code l} when the category changes (the Fill window's prefix note, 5.2). */
  public void onCategory(Consumer<Category> l) {
    category.onChange(l);
  }

  /** The picked category, or null. */
  public Category category() {
    return selectedCategory();
  }

  /** The form as it is now counts as "nothing typed" (after a prefill). */
  public void markClean() {
    snapshot = values();
  }

  /** True when something was typed since the form opened or was last saved. */
  public boolean changed() {
    return !values().equals(snapshot);
  }

  /** Enables or disables Fill / Fill &amp; Next (waiting for the next label, 5.2). */
  public void setFillEnabled(boolean on) {
    save.setEnabled(on);
    if (fillNext != null) {
      fillNext.setEnabled(on);
    }
  }

  /**
   * Prefills the form from a label's draft (PENDING-LABELS.md 5.2): category and type, location,
   * rack U and face, name, manufacturer, model, serial, custom fields and the extra keys this form
   * stores. Values the draft doesn't have are left as they are.
   */
  public void applyDraft(dev.homelabinv.core.service.LabelDraft d) {
    if (d == null) {
      return;
    }
    UUID cat = d.id(dev.homelabinv.core.service.LabelDraft.CATEGORY);
    if (cat != null) {
      data.categories().stream()
          .filter(c -> c.id().equals(cat))
          .findFirst()
          .ifPresent(category::setValue);
    }
    UUID type = d.id(dev.homelabinv.core.service.LabelDraft.TYPE);
    List<String> typeNames = selectedTypes();
    if (type != null) {
      for (var t : categoryTypes()) {
        if (t.id().equals(type)) {
          typeNames = List.of(t.name());
        }
      }
    }
    UUID loc = d.id(dev.homelabinv.core.service.LabelDraft.LOCATION);
    if (loc != null) {
      data.locations().stream()
          .map(Node::location)
          .filter(l -> l.id().equals(loc))
          .findFirst()
          .ifPresent(locationPick::setValue);
    }
    Integer u = d.integer(dev.homelabinv.core.service.LabelDraft.RACK_U);
    if (u != null) {
      rackU.setText(u.toString());
      String face = d.text(dev.homelabinv.core.service.LabelDraft.RACK_FACE);
      if (face != null) {
        try {
          rackDepth.setSelectedItem(
              dev.homelabinv.core.domain.RackFace.valueOf(face.toUpperCase(java.util.Locale.ROOT)));
        } catch (IllegalArgumentException ignored) {
          // an unknown face: keep the form's
        }
      }
    }
    setIf(name, d.text(dev.homelabinv.core.service.LabelDraft.NAME));
    setIf(manufacturer, d.text(dev.homelabinv.core.service.LabelDraft.MANUFACTURER));
    setIf(model, d.text(dev.homelabinv.core.service.LabelDraft.MODEL));
    setIf(serial, d.text(dev.homelabinv.core.service.LabelDraft.SERIAL));
    DRAFT_TEXT.forEach((key, get) -> setIf(get.apply(this), d.text(key)));
    if (d.text("description") != null) {
      description.setText(d.text("description"));
    }
    rememberTyped();
    d.custom().forEach((k, v) -> typed.put(k, v));
    buildTypes(typeNames);
    buildCustom();
    applyVisibility();
    fitToScreen();
  }

  /** Form fields a draft keeps beyond PENDING-LABELS.md 8.2 (unknown keys are kept, 8.2). */
  private static final Map<String, java.util.function.Function<ItemFormDialog, JTextField>>
      DRAFT_TEXT = new LinkedHashMap<>();

  static {
    DRAFT_TEXT.put("part_number", f -> f.partNumber);
    DRAFT_TEXT.put("hostname", f -> f.hostname);
    DRAFT_TEXT.put("primary_ip", f -> f.ip);
    DRAFT_TEXT.put("os", f -> f.os);
    DRAFT_TEXT.put("firmware", f -> f.firmware);
    DRAFT_TEXT.put("power_draw_w", f -> f.power);
    DRAFT_TEXT.put("external_url", f -> f.url);
  }

  private static void setIf(JTextField t, String v) {
    if (v != null) {
      t.setText(v);
    }
  }

  /**
   * What is typed, as a draft laid over {@code base} (5.2 Save as Draft): every form field is set
   * or cleared, keys the form doesn't show (the note, unknown keys) stay as they were.
   */
  public dev.homelabinv.core.service.LabelDraft draftFromForm(
      dev.homelabinv.core.service.LabelDraft base) {
    var d = base == null ? dev.homelabinv.core.service.LabelDraft.empty() : base;
    Category c = selectedCategory();
    d = d.with(dev.homelabinv.core.service.LabelDraft.CATEGORY, c == null ? null : c.id());
    UUID typeId = null;
    List<String> names = selectedTypes();
    for (var t : categoryTypes()) {
      if (!names.isEmpty() && t.name().equals(names.get(0))) {
        typeId = t.id();
      }
    }
    d = d.with(dev.homelabinv.core.service.LabelDraft.TYPE, typeId);
    d =
        d.with(
            dev.homelabinv.core.service.LabelDraft.LOCATION,
            location == null ? null : location.id());
    ItemService.RackPos rack = rackPos();
    d = d.with(dev.homelabinv.core.service.LabelDraft.RACK_U, rack == null ? null : rack.uStart());
    d =
        d.with(
            dev.homelabinv.core.service.LabelDraft.RACK_FACE,
            rack == null ? null : rack.face().name().toLowerCase(java.util.Locale.ROOT));
    d = d.with(dev.homelabinv.core.service.LabelDraft.NAME, blankNull(name.getText()));
    d =
        d.with(
            dev.homelabinv.core.service.LabelDraft.MANUFACTURER, blankNull(manufacturer.getText()));
    d = d.with(dev.homelabinv.core.service.LabelDraft.MODEL, blankNull(model.getText()));
    d = d.with(dev.homelabinv.core.service.LabelDraft.SERIAL, blankNull(serial.getText()));
    for (var e : DRAFT_TEXT.entrySet()) {
      d = d.with(e.getKey(), blankNull(e.getValue().apply(this).getText()));
    }
    d = d.with("description", blankNull(description.getText()));
    Map<String, Object> custom = new LinkedHashMap<>();
    customInputs.forEach(
        (k, get) -> {
          Object v = get.get();
          boolean empty =
              v == null
                  || (v instanceof String s && s.isBlank())
                  || (v instanceof List<?> l && l.isEmpty());
          if (!empty && !showingDefault.contains(k)) {
            custom.put(k, v);
          }
        });
    d = d.with(dev.homelabinv.core.service.LabelDraft.CUSTOM, custom.isEmpty() ? null : custom);
    return d;
  }

  private static String blankNull(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }

  /** Save as Draft (5.2) / Save Draft (5.4): the host stores it, then the form closes. */
  private void saveAsDraft(Runnable thenInstead) {
    if (host == null) {
      return;
    }
    host.saveDraft(
        this,
        draftFromForm(null),
        thenInstead != null
            ? thenInstead
            : () -> {
              snapshot = values();
              dispose();
            });
  }

  /**
   * Puts the cursor in the first field that still needs a value (PENDING-LABELS.md 5.5): the
   * category, a required type, then the visible required rows top to bottom, then required custom
   * fields; the name when nothing is missing.
   */
  public void focusFirstEmpty() {
    JComponent target = firstEmpty();
    if (target instanceof dev.homelabinv.desktop.components.Picker<?> p) {
      p.field().requestFocusInWindow();
    } else if (target != null) {
      target.requestFocusInWindow();
    }
  }

  /** The field {@link #focusFirstEmpty} picks (tests). */
  public JComponent firstEmpty() {
    if (selectedCategory() == null) {
      return category;
    }
    Category c = selectedCategory();
    if (c.typesRequired() && !categoryTypes().isEmpty() && selectedTypes().isEmpty()) {
      return typeCombo != null ? typeCombo : typeChecks.isEmpty() ? name : typeChecks.get(0);
    }
    if (name.getText().isBlank()) {
      return name;
    }
    var form = form();
    for (var e : rows.entrySet()) {
      var bf = builtinOf(e.getKey());
      if (bf == null || form == null) {
        continue;
      }
      boolean required = form.mode(bf) == dev.homelabinv.core.domain.FieldMode.REQUIRED;
      List<JComponent> comps = e.getValue();
      if (required && comps.get(1).isVisible() && !hasValue(e.getKey())) {
        JComponent input = comps.get(1);
        return e.getKey().equals("rack_position")
            ? rackU
            : e.getKey().equals("quantity") ? quantity : input;
      }
    }
    if (purpose != Purpose.DRAFT && location == null && parent.valueId() == null) {
      return locationPick;
    }
    java.util.Set<UUID> typeIds = selectedTypeIds();
    for (CustomFieldDef d : ordered(data.fields().getOrDefault(c.id(), List.of()))) {
      if (!d.required() || (d.typeId() != null && !typeIds.contains(d.typeId()))) {
        continue;
      }
      Supplier<Object> get = customInputs.get(d.key());
      Object v = get == null ? null : get.get();
      if (get != null && (v == null || v.toString().isBlank())) {
        for (java.awt.Component k : customPanel.getComponents()) {
          if (("custom." + d.key()).equals(k.getName())) {
            return k instanceof JScrollPane sp
                ? (JComponent) sp.getViewport().getView()
                : (JComponent) k;
          }
        }
      }
    }
    return name;
  }

  /** After Fill &amp; Next: only category, type and location stay (5.2). */
  public void clearForNext() {
    for (JTextField t :
        List.<JTextField>of(
            name,
            manufacturer,
            model,
            partNumber,
            serial,
            slot,
            hostname,
            ip,
            os,
            firmware,
            power,
            url,
            tags,
            quantity,
            minQuantity,
            rackU)) {
      t.setText("");
    }
    description.setText("");
    typed.clear();
    buildCustom();
    applyVisibility();
    save.setEnabled(true);
    snapshot = values();
  }

  private void lockToLabel(String code, Creator c) {
    this.creator = c;
    this.purpose = Purpose.REASSIGN;
    saveAnother.setVisible(false);
    saveDuplicate.setVisible(false);
    savePrint.setVisible(false);
    java.awt.Container old = getContentPane();
    JPanel wrap = new JPanel(new java.awt.BorderLayout());
    JLabel banner = new JLabel("From label " + code + " (the code can't be changed here)");
    banner.setName("fromLabel");
    banner.setFont(banner.getFont().deriveFont(java.awt.Font.BOLD));
    banner.setBorder(javax.swing.BorderFactory.createEmptyBorder(12, 12, 4, 12));
    wrap.add(banner, java.awt.BorderLayout.NORTH);
    wrap.add(old, java.awt.BorderLayout.CENTER);
    setContentPane(wrap);
  }

  /**
   * The title of the open edit window for item {@code id} when it has unsaved changes, else null
   * (Reassign Label waits for it, LABEL-REASSIGN.md 4.2).
   */
  public static String unsavedFor(UUID id) {
    for (ItemFormDialog o : OPEN) {
      if (o.existing != null
          && o.existing.id().equals(id)
          && o.isDisplayable()
          && !o.values().equals(o.snapshot)) {
        return o.getTitle();
      }
    }
    return null;
  }

  /**
   * Edit windows for {@code ids} without changes reload with the item as it is now (after a
   * reassignment changed its code).
   */
  public static void reloadClean(AppContext ctx, java.util.Collection<UUID> ids) {
    for (ItemFormDialog o : OPEN) {
      if (o.existing == null
          || !ids.contains(o.existing.id())
          || !o.isDisplayable()
          || !o.values().equals(o.snapshot)) {
        continue;
      }
      UUID id = o.existing.id();
      Window owner = o.getOwner();
      Consumer<Item> saved = o.onSaved;
      o.dispose();
      Background.run(
          () -> new ItemService(ctx.db()).get(id),
          fresh -> open(owner, ctx, fresh, null, saved),
          e -> {});
    }
  }

  /** Numbers new windows, names them after the item once typed, cascades them 24 px. */
  private void cascade(Window owner) {
    if (existing == null) {
      baseTitle = (quick ? "New item (quick add) " : "New item ") + (++counter);
      setTitle(baseTitle);
      name.getDocument()
          .addDocumentListener(
              new javax.swing.event.DocumentListener() {
                @Override
                public void insertUpdate(javax.swing.event.DocumentEvent e) {
                  retitle();
                }

                @Override
                public void removeUpdate(javax.swing.event.DocumentEvent e) {
                  retitle();
                }

                @Override
                public void changedUpdate(javax.swing.event.DocumentEvent e) {}
              });
    }
    ItemFormDialog last = null;
    for (ItemFormDialog o : OPEN) {
      if (o.isShowing()) {
        last = o;
      }
    }
    if (last != null) {
      setLocation(last.getX() + 24, last.getY() + 24);
    } else {
      setLocationRelativeTo(owner);
    }
    OPEN.add(this);
  }

  private void retitle() {
    if (host != null) {
      return; // "Fill HL-…" / "Draft for HL-…" stay
    }
    String n = name.getText().trim();
    setTitle(n.isEmpty() ? baseTitle : n);
  }

  @Override
  public void dispose() {
    OPEN.remove(this);
    super.dispose();
    if (host != null) {
      LabelHost h = host;
      host = null;
      h.closed(this);
    }
  }

  /** Item windows with unsaved changes (FIXES F-08: quitting asks once for all of them). */
  public static List<String> unsaved() {
    List<String> out = new ArrayList<>();
    for (ItemFormDialog o : OPEN) {
      if (o.isDisplayable() && !o.values().equals(o.snapshot)) {
        out.add(o.getTitle());
      }
    }
    return out;
  }

  /** Closes every item window without asking (after the quit question). */
  public static void closeAll() {
    for (ItemFormDialog o : OPEN) {
      o.dispose();
    }
  }

  static Data load(AppContext ctx, Item item) {
    CategoryService cats = new CategoryService(ctx.db());
    List<Category> categories = cats.list();
    Map<UUID, List<CustomFieldDef>> fields = new LinkedHashMap<>();
    for (Category c : categories) {
      fields.put(c.id(), cats.fields(c.id()));
    }
    List<Manufacturer> mfrs =
        ctx.db().jdbi().withExtension(ManufacturerDao.class, ManufacturerDao::list);
    List<Node> locs = new LocationService(ctx.db()).tree();
    return new Data(
        new ArrayList<>(categories),
        mfrs,
        locs,
        List.of(),
        fields,
        new LinkedHashMap<>(cats.forms()),
        new LinkedHashMap<>(cats.allTypes()),
        item == null ? List.of() : new ItemService(ctx.db()).types(item.id()),
        new dev.homelabinv.core.service.ConditionService(ctx.db()).list(),
        cats.hidden());
  }

  private void row(JPanel p, String label, JComponent field, String errorKey) {
    JLabel l = new JLabel(label);
    l.setLabelFor(field);
    p.add(l);
    p.add(field);
    rows.put(errorKey, List.of(l, field));
    rowLabels.put(errorKey, label);
    p.add(errors.register(errorKey, field), "skip 1");
  }

  /** Quick add shows only category, name, location and serial; Full form… shows the rest. */
  private void setQuick(boolean quick) {
    this.quick = quick;
    applyVisibility();
    fullOnly.forEach(c -> c.setVisible(!quick));
    fullForm.setVisible(quick);
    if (existing == null && baseTitle != null) {
      baseTitle = baseTitle.replace("New item (quick add) ", "New item ");
      if (quick) {
        baseTitle = baseTitle.replace("New item ", "New item (quick add) ");
      }
      retitle();
    }
    fitToScreen();
  }

  /** Packs, then keeps the form within the screen (the fields scroll only when it is full). */
  private void fitToScreen() {
    pack();
    java.awt.Rectangle screen =
        getGraphicsConfiguration() == null
            ? new java.awt.Rectangle(0, 0, 1280, 800)
            : getGraphicsConfiguration().getBounds();
    java.awt.Insets in =
        getGraphicsConfiguration() == null
            ? new java.awt.Insets(0, 0, 0, 0)
            : java.awt.Toolkit.getDefaultToolkit().getScreenInsets(getGraphicsConfiguration());
    int maxH = screen.height - in.top - in.bottom;
    setSize(getWidth() + 40, Math.min(getHeight(), maxH));
    int y =
        Math.max(
            screen.y + in.top,
            Math.min(getY(), screen.y + screen.height - in.bottom - getHeight()));
    setLocation(getX(), y);
  }

  private Category selectedCategory() {
    return category.value();
  }

  /** The selected category's form (FIXES F-01), or null. */
  private dev.homelabinv.core.service.CategoryForm form() {
    Category c = selectedCategory();
    return c == null ? null : data.forms().get(c.id());
  }

  /** FIXES F-07: a custom text field suggests values used within the category. */
  private JTextField customCompletion(Category c, CustomFieldDef d) {
    List<UUID> cats = CategoryService.withDescendants(data.categories(), c.id());
    var sugg = new dev.homelabinv.core.service.SuggestionService(ctx.db());
    var f =
        new dev.homelabinv.desktop.components.CompletionField(
            "custom:" + c.id() + ":" + d.key(), () -> sugg.custom(d.key(), cats));
    f.setShowNew(false);
    return f;
  }

  private static dev.homelabinv.desktop.components.CompletionField completion(
      String key, java.util.function.Supplier<List<String>> src) {
    var f = new dev.homelabinv.desktop.components.CompletionField(key, src);
    f.setName(key);
    f.setShowNew(false);
    return f;
  }

  /** The selected category's types (FIXES F-02). */
  private List<dev.homelabinv.core.domain.CategoryType> categoryTypes() {
    Category c = selectedCategory();
    return c == null ? List.of() : data.types().getOrDefault(c.id(), List.of());
  }

  /**
   * The Type row (FIXES F-02): a combo for one type, checkboxes when several are allowed. Editors
   * can type a new name, which is added to the category on save.
   */
  private void buildTypes(List<String> picked) {
    typeHolder.removeAll();
    typeChecks.clear();
    typeCombo = null;
    Category c = selectedCategory();
    List<dev.homelabinv.core.domain.CategoryType> types = categoryTypes();
    boolean canAdd = ctx.can(dev.homelabinv.core.domain.Action.ADD_CUSTOM_FIELDS);
    if (c != null && !types.isEmpty()) {
      if (c.typesMultiple()) {
        for (var t : types) {
          JCheckBox cb = new JCheckBox(t.name(), picked.contains(t.name()));
          cb.setName("type." + t.name());
          cb.addActionListener(e -> buildCustom());
          typeChecks.add(cb);
          typeHolder.add(cb);
        }
        if (canAdd) {
          JTextField more = new JTextField(10);
          more.setName("typeNew");
          more.putClientProperty("JTextField.placeholderText", "New type");
          more.addActionListener(
              e -> {
                String n = more.getText().trim();
                if (!n.isEmpty() && typeChecks.stream().noneMatch(x -> x.getText().equals(n))) {
                  JCheckBox cb = new JCheckBox(n, true);
                  cb.setName("type." + n);
                  typeChecks.add(cb);
                  typeHolder.add(cb, typeHolder.getComponentCount() - 1);
                  more.setText("");
                  typeHolder.revalidate();
                }
              });
          typeHolder.add(more);
        }
      } else {
        typeCombo = new JComboBox<>();
        typeCombo.setName("typeCombo");
        typeCombo.addItem("");
        types.forEach(t -> typeCombo.addItem(t.name()));
        typeCombo.setEditable(canAdd);
        typeCombo.setSelectedItem(picked.isEmpty() ? "" : picked.get(0));
        typeCombo.addActionListener(e -> buildCustom());
        typeHolder.add(typeCombo, Ui.w(200));
      }
      if (c.typesRequired()) {
        typeHolder.add(new JLabel("•"));
      }
    }
    typeHolder.revalidate();
  }

  /** The picked type names. */
  List<String> selectedTypes() {
    if (typeCombo != null) {
      Object v =
          typeCombo.isEditable() ? typeCombo.getEditor().getItem() : typeCombo.getSelectedItem();
      String s = v == null ? "" : v.toString().trim();
      return s.isEmpty() ? List.of() : List.of(s);
    }
    return typeChecks.stream().filter(JCheckBox::isSelected).map(JCheckBox::getText).toList();
  }

  /** Ids of the picked types that exist (type-specific fields show for these). */
  private java.util.Set<UUID> selectedTypeIds() {
    java.util.Set<UUID> out = new java.util.HashSet<>();
    List<String> names = selectedTypes();
    for (var t : categoryTypes()) {
      if (names.contains(t.name())) {
        out.add(t.id());
      }
    }
    return out;
  }

  /** The built-in field a form row shows, or null for rows every category has. */
  static dev.homelabinv.core.domain.BuiltinField builtinOf(String rowKey) {
    for (var e : BUILTIN_ROWS.entrySet()) {
      if (e.getValue().equals(rowKey)) {
        return e.getKey();
      }
    }
    return null;
  }

  /**
   * Shows the rows the category asks for, marks Required ones with •, and keeps quick add's short
   * list (FIXES F-01). A hidden field still shows when the item already has a value in it, so
   * nothing on an existing item becomes invisible.
   */
  private void applyVisibility() {
    var form = form();
    rows.forEach(
        (key, comps) -> {
          var bf = builtinOf(key);
          boolean byCategory = !key.equals("types") || !categoryTypes().isEmpty();
          boolean required = false;
          if (bf != null) {
            if (form == null) {
              byCategory =
                  bf != dev.homelabinv.core.domain.BuiltinField.QUANTITY
                      || (existing != null && existing.consumable());
            } else {
              var m = form.mode(bf);
              required = m == dev.homelabinv.core.domain.FieldMode.REQUIRED;
              byCategory = m != dev.homelabinv.core.domain.FieldMode.HIDDEN || hasValue(key);
              if (bf == dev.homelabinv.core.domain.BuiltinField.QUANTITY && existing != null) {
                byCategory = existing.consumable() && byCategory;
              }
            }
          }
          if (bf == dev.homelabinv.core.domain.BuiltinField.RACK_POSITION) {
            // FIXES F-14: only for items in a rack (or already mounted)
            byCategory = byCategory && (hasValue(key) || (location != null && location.isRack()));
          }
          boolean visible = byCategory && (!quick || QUICK_ROWS.contains(key));
          comps.forEach(c -> c.setVisible(visible));
          if (purpose == Purpose.DRAFT
              && List.of("status", "item_condition", "parent_id", "slot", "tags", "quantity")
                  .contains(key)) {
            comps.forEach(c -> c.setVisible(false)); // a draft has no status or condition (5.4)
          }
          String base = rowLabels.get(key);
          if (bf != null && base != null && comps.get(0) instanceof JLabel l) {
            l.setText(base + (required ? " •" : ""));
          }
          if (purpose == Purpose.DRAFT && comps.get(0) instanceof JLabel l) {
            l.setText(l.getText().replace(" •", "")); // no required fields in a draft
          }
        });
  }

  /** Whether a built-in row holds a value (shown even when the category hides the field). */
  private boolean hasValue(String key) {
    Supplier<String> t = rowText.get(key);
    if (key.equals("quantity")) {
      return existing != null && existing.consumable();
    }
    return t != null && !t.get().isBlank();
  }

  private void fill(Item i) {
    data.categories().stream()
        .filter(c -> c.id().equals(i.categoryId()))
        .findFirst()
        .ifPresent(category::setValue);
    name.setText(i.name());
    if (i.manufacturerId() != null) {
      data.manufacturers().stream()
          .filter(m -> m.id().equals(i.manufacturerId()))
          .findFirst()
          .ifPresent(m -> manufacturer.setText(m.name()));
    }
    model.setText(nz(i.model()));
    partNumber.setText(nz(i.partNumber()));
    serial.setText(nz(i.serialNumber()));
    if (i.condition() != null) {
      boolean listed = false;
      for (int k = 0; k < condition.getItemCount(); k++) {
        listed |= condition.getItemAt(k).equals(i.condition());
      }
      if (!listed) {
        condition.addItem(i.condition()); // an inactive condition the item still has
      }
      condition.setSelectedItem(i.condition());
    }
    slot.setText(nz(i.slot()));
    hostname.setText(nz(i.hostname()));
    ip.setText(nz(i.primaryIp()));
    os.setText(nz(i.os()));
    firmware.setText(nz(i.firmware()));
    power.setText(i.powerDrawW() == null ? "" : i.powerDrawW().toString());
    if (i.rackUHeight() != null) {
      rackHeight.setValue(i.rackUHeight());
    }
    rackU.setText(i.rackUStart() == null ? "" : i.rackUStart().toString());
    rackDepth.setSelectedItem(
        i.rackFace() == null ? dev.homelabinv.core.domain.RackFace.FRONT : i.rackFace());
    url.setText(nz(i.externalUrl()));
    quantity.setText(i.quantity().stripTrailingZeros().toPlainString());
    unit.setText(i.unit());
    minQuantity.setText(
        i.minQuantity() == null ? "" : i.minQuantity().stripTrailingZeros().toPlainString());
    description.setText(nz(i.description()));
  }

  private static String nz(String s) {
    return s == null ? "" : s;
  }

  /** One Swing input per custom field definition (SPEC 2.3). */
  private void buildCustom() {
    rememberTyped();
    customPanel.removeAll();
    customInputs.clear();
    extraInputs.clear();
    Category c = selectedCategory();
    if (c == null) {
      return;
    }
    Item source = existing != null ? existing : template;
    Map<String, Object> current = source == null ? Map.of() : source.custom();
    showingDefault.clear();
    String group = null;
    boolean more = false;
    java.util.Set<UUID> typeIds = selectedTypeIds();
    for (CustomFieldDef d : ordered(data.fields().getOrDefault(c.id(), List.of()))) {
      // FIXES F-02: a field limited to one type shows only when that type is picked
      if (d.typeId() != null && !typeIds.contains(d.typeId())) {
        continue;
      }
      // FIXES F-01: rarely used fields only on Edit, under "More fields"; headings per group
      if (!d.showOnCreate() && existing == null) {
        continue;
      }
      if (!d.showOnCreate() && !more) {
        more = true;
        heading("More fields");
      } else if (!more && d.groupName() != null && !d.groupName().equals(group)) {
        heading(d.groupName());
      }
      group = d.groupName();
      Object v = typed.containsKey(d.key()) ? typed.get(d.key()) : current.get(d.key());
      boolean dflt = false;
      if (v == null && source == null && d.defaultValue() != null) {
        v = d.defaultValue(); // prefilled from the category, lighter until changed
        dflt = true;
      }
      JComponent input;
      Supplier<Object> get;
      switch (d.type()) {
        case LONG_TEXT -> {
          JTextArea a = new JTextArea(v == null ? "" : v.toString(), 3, 30);
          input = new JScrollPane(a);
          get = a::getText;
        }
        case BOOL -> {
          JComboBox<String> b = new JComboBox<>(new String[] {"", "yes", "no"});
          b.setSelectedItem(
              v == null
                  ? ""
                  : v instanceof String str ? str : Boolean.TRUE.equals(v) ? "yes" : "no");
          input = b;
          get = () -> b.getSelectedItem();
        }
        case SELECT -> {
          JComboBox<String> b = new JComboBox<>();
          b.addItem("");
          d.options().forEach(b::addItem);
          b.setSelectedItem(v == null ? "" : v.toString());
          input = b;
          get = () -> b.getSelectedItem();
        }
        case MULTI_SELECT -> {
          JPanel box = new JPanel(new MigLayout("insets 0, wrap 4"));
          List<JCheckBox> checks = new ArrayList<>();
          for (String o : d.options()) {
            JCheckBox cb = new JCheckBox(o, v instanceof List<?> l && l.contains(o));
            checks.add(cb);
            box.add(cb);
          }
          input = box;
          get =
              () -> checks.stream().filter(JCheckBox::isSelected).map(JCheckBox::getText).toList();
        }
        default -> {
          JTextField t =
              d.type() == dev.homelabinv.core.domain.FieldType.TEXT
                  ? customCompletion(c, d)
                  : new JTextField();
          t.setText(
              v == null
                  ? ""
                  : v instanceof String str
                      ? str
                      : d.type() == dev.homelabinv.core.domain.FieldType.BYTES
                          ? ItemColumns.custom(d, v)
                          : String.valueOf(
                              v instanceof java.math.BigDecimal b
                                  ? b.stripTrailingZeros().toPlainString()
                                  : v));
          input = t;
          get = t::getText;
        }
      }
      input.setName("custom." + d.key());
      String tip =
          dev.homelabinv.desktop.ui.FieldHelp.custom(
              d.label(), d.helpText(), d.type(), d.unit(), d.options());
      input.setToolTipText(tip);
      if (input instanceof JScrollPane sp
          && sp.getViewport().getView() instanceof JComponent inner) {
        inner.setToolTipText(tip);
      }
      customPanel.add(
          new JLabel(
              d.label()
                  + (d.unit() == null ? "" : " (" + d.unit() + ")")
                  + (d.required() && purpose != Purpose.DRAFT ? " •" : "")));
      customPanel.add(input);
      if (dflt) {
        markDefault(d.key(), input);
      }
      if (d.helpText() != null) {
        JLabel help = dev.homelabinv.desktop.ui.Ui.secondaryLabel(d.helpText());
        help.setName("help." + d.key());
        customPanel.add(help, "skip 1");
      }
      customInputs.put(d.key(), get);
    }
    if (!extraFields.isEmpty()) {
      JLabel h = new JLabel("Other fields (this item only)");
      h.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
      customPanel.add(h, "span 2, gaptop 6, left");
      for (Map<String, Object> f : extraFields) {
        String label = String.valueOf(f.get("label"));
        Object v = f.get("value");
        JComponent input;
        Supplier<Object> get;
        if ("bool".equals(f.get("type"))) {
          JComboBox<String> b = new JComboBox<>(new String[] {"", "yes", "no"});
          b.setSelectedItem(
              v == null
                  ? ""
                  : v instanceof String str ? str : Boolean.TRUE.equals(v) ? "yes" : "no");
          input = b;
          get = b::getSelectedItem;
        } else {
          JTextField t = new JTextField(v == null ? "" : String.valueOf(v));
          input = t;
          get = t::getText;
        }
        input.setName("extra." + label);
        customPanel.add(new JLabel(label));
        customPanel.add(input);
        extraInputs.put(label, get);
      }
    }
    JButton addField = new JButton("+ Add field…");
    addField.setName("addField");
    addField.setBorderPainted(false);
    addField.setContentAreaFilled(false);
    addField.setForeground(new java.awt.Color(0x2563eb));
    addField.addActionListener(e -> addField());
    customPanel.add(addField, "span 2, left, gaptop 4");
    customPanel.revalidate();
  }

  /** Copies what is typed in the custom and item-only fields, before they are rebuilt. */
  private void rememberTyped() {
    customInputs.forEach(
        (k, get) -> {
          Object v = get.get();
          boolean empty =
              v == null
                  || (v instanceof String str && str.isBlank())
                  || (v instanceof List<?> l && l.isEmpty());
          if (showingDefault.contains(k)) {
            typed.remove(k); // an untouched default comes back from the category
          } else if (empty && hasDefault(k)) {
            typed.put(k, ""); // cleared on purpose: don't refill the default
          } else if (empty) {
            typed.remove(k);
          } else {
            typed.put(k, v);
          }
        });
    for (Map<String, Object> f : extraFields) {
      Supplier<Object> get = extraInputs.get(String.valueOf(f.get("label")));
      if (get != null) {
        f.put("value", get.get());
      }
    }
  }

  /** "+ Add field…" (FIXES B-04): to the category for every item of it, or to this item only. */
  private void addField() {
    Category c = selectedCategory();
    var result =
        AddFieldDialog.show(
            this,
            c == null ? null : c.name(),
            ctx.can(dev.homelabinv.core.domain.Action.ADD_CUSTOM_FIELDS));
    toFront(); // the form is active again after the nested dialog
    if (result.isEmpty()) {
      return;
    }
    AddFieldDialog.Result r = result.get();
    if (r.toCategory() && c != null) {
      List<CustomFieldDef> current = data.fields().getOrDefault(c.id(), List.of());
      CustomFieldDef def =
          new CustomFieldDef(
              null,
              c.id(),
              r.key(),
              r.label(),
              r.type(),
              r.unit(),
              List.of(),
              r.required(),
              false,
              false,
              (current.size() + 1) * 10,
              0);
      Background.run(
          () -> new CategoryService(ctx.db()).addField(ctx.actor(), def),
          saved -> {
            List<CustomFieldDef> l = new ArrayList<>(current);
            l.add(saved);
            data.fields().put(c.id(), l);
            buildCustom();
            fitToScreen();
            focusInput("custom." + saved.key());
          },
          e -> ErrorDialog.show(this, e));
    } else {
      rememberTyped();
      boolean taken =
          extraFields.stream()
              .anyMatch(f -> r.label().equalsIgnoreCase(String.valueOf(f.get("label"))));
      if (taken) {
        JOptionPane.showMessageDialog(
            this, "This item already has a field called " + r.label() + ".");
        return;
      }
      Map<String, Object> f = new LinkedHashMap<>();
      f.put("label", r.label());
      f.put("type", r.type().db());
      f.put("value", null);
      extraFields.add(f);
      extraTouched = true;
      buildCustom();
      fitToScreen();
      focusInput("extra." + r.label());
    }
  }

  /** Groups keep the order of their first field; fields without a group come where they sort. */
  static List<CustomFieldDef> ordered(List<CustomFieldDef> defs) {
    Map<String, List<CustomFieldDef>> byGroup = new LinkedHashMap<>();
    List<CustomFieldDef> later = new ArrayList<>();
    for (CustomFieldDef d : defs) {
      if (!d.showOnCreate()) {
        later.add(d);
      } else {
        byGroup
            .computeIfAbsent(d.groupName() == null ? "" : d.groupName(), g -> new ArrayList<>())
            .add(d);
      }
    }
    List<CustomFieldDef> out = new ArrayList<>();
    byGroup.values().forEach(out::addAll);
    out.addAll(later);
    return out;
  }

  private void heading(String text) {
    JLabel h = new JLabel(text);
    h.setFont(h.getFont().deriveFont(java.awt.Font.BOLD));
    h.setName("group." + text);
    customPanel.add(h, "span 2, gaptop 6, left");
  }

  private boolean hasDefault(String key) {
    Category c = selectedCategory();
    return c != null
        && data.fields().getOrDefault(c.id(), List.of()).stream()
            .anyMatch(d -> d.key().equals(key) && d.defaultValue() != null);
  }

  /** Shows a prefilled default in a lighter colour until the user changes it (FIXES F-01). */
  private void markDefault(String key, JComponent input) {
    showingDefault.add(key);
    JComponent target =
        input instanceof JScrollPane sp && sp.getViewport().getView() instanceof JComponent v
            ? v
            : input;
    java.awt.Color normal = target.getForeground();
    target.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
    target.setToolTipText("Default from the category");
    Runnable touched =
        () -> {
          if (showingDefault.remove(key)) {
            target.setForeground(normal);
            target.setToolTipText(null);
          }
        };
    if (target instanceof javax.swing.text.JTextComponent tc) {
      tc.getDocument()
          .addDocumentListener(
              new javax.swing.event.DocumentListener() {
                @Override
                public void insertUpdate(javax.swing.event.DocumentEvent e) {
                  touched.run();
                }

                @Override
                public void removeUpdate(javax.swing.event.DocumentEvent e) {
                  touched.run();
                }

                @Override
                public void changedUpdate(javax.swing.event.DocumentEvent e) {}
              });
    } else if (target instanceof JComboBox<?> cb) {
      cb.addActionListener(e -> touched.run());
    } else {
      for (java.awt.Component k : target.getComponents()) {
        if (k instanceof JCheckBox ch) {
          ch.addActionListener(e -> touched.run());
        }
      }
    }
  }

  /**
   * Values typed for fields the chosen category doesn't have (FIXES F-01): they are not saved, so
   * Save lists them first.
   */
  List<String> droppedValues() {
    rememberTyped();
    Category c = selectedCategory();
    java.util.Set<String> keep = new java.util.HashSet<>(customInputs.keySet());
    if (c != null) {
      data.fields().getOrDefault(c.id(), List.of()).forEach(d -> keep.add(d.key()));
    }
    java.util.Set<String> keys = new java.util.LinkedHashSet<>();
    typed.forEach(
        (k, v) -> {
          if (!(v instanceof String s && s.isBlank())) {
            keys.add(k);
          }
        });
    if (existing != null && c != null && !c.id().equals(existing.categoryId())) {
      existing
          .custom()
          .forEach(
              (k, v) -> {
                if (v != null && !k.equals(dev.homelabinv.core.service.CustomFields.EXTRA)) {
                  keys.add(k);
                }
              });
    }
    keys.removeAll(keep);
    List<String> out = new ArrayList<>();
    for (String k : keys) {
      out.add(labelOf(k));
    }
    return out;
  }

  private String labelOf(String key) {
    for (List<CustomFieldDef> l : data.fields().values()) {
      for (CustomFieldDef d : l) {
        if (d.key().equals(key)) {
          return d.label();
        }
      }
    }
    return key;
  }

  private void focusInput(String name) {
    for (java.awt.Component k : customPanel.getComponents()) {
      if (name.equals(k.getName())) {
        java.awt.Component target = k instanceof JScrollPane sp ? sp.getViewport().getView() : k;
        target.requestFocus();
      }
    }
  }

  private Map<String, Object> fieldValues() {
    Map<String, Object> m = new LinkedHashMap<>();
    Category c = selectedCategory();
    m.put("category_id", c == null ? null : c.id());
    m.put("name", name.getText());
    String mf = manufacturer.getText().trim();
    String known = manufacturer.known(mf);
    m.put("manufacturer_id", mf.isEmpty() ? null : known != null ? known : mf);
    m.put("model", model.getText());
    m.put("part_number", partNumber.getText());
    m.put("serial_number", serial.getText());
    m.put("item_condition", condition.getSelectedItem());
    if (existing == null || existing.parentId() != null) {
      m.put("slot", slot.getText());
    }
    m.put("hostname", hostname.getText());
    m.put("primary_ip", ip.getText());
    m.put("os", os.getText());
    m.put("firmware", firmware.getText());
    m.put("power_draw_w", power.getText());
    m.put("external_url", url.getText());
    m.put("description", description.getText());
    List<String> types = selectedTypes();
    if (existing == null ? !types.isEmpty() : !types.equals(initialTypes)) {
      m.put("types", types); // FIXES F-02
    }
    boolean consumable = existing != null ? existing.consumable() : c != null && c.consumable();
    if (consumable) {
      m.put("unit", unit.getText());
      m.put("min_quantity", minQuantity.getText());
    }
    return m;
  }

  private Map<String, Object> customValues() {
    Map<String, Object> m = new LinkedHashMap<>();
    customInputs.forEach((k, s) -> m.put(k, s.get()));
    if (!extraFields.isEmpty() || extraTouched) {
      rememberTyped();
      List<Map<String, Object>> extra = new ArrayList<>();
      for (Map<String, Object> f : extraFields) {
        Object v = f.get("value");
        if ("bool".equals(f.get("type")) && v instanceof String str) {
          v = str.isBlank() ? null : str.equals("yes");
        }
        Map<String, Object> copy = new LinkedHashMap<>(f);
        copy.put("value", v);
        extra.add(copy);
      }
      m.put(dev.homelabinv.core.service.CustomFields.EXTRA, extra);
    }
    return m;
  }

  private Map<String, Object> values() {
    Map<String, Object> m = new LinkedHashMap<>(fieldValues());
    m.put("custom", customValues());
    m.put("tags", tags.getText());
    m.put("location", location == null ? null : location.id());
    m.put("parent", parent.valueId() != null ? parent.valueId() : parent.typedText());
    m.put("status", status.getSelectedItem());
    m.put("quantity", quantity.getText());
    m.put(
        "rack", rackU.getText() + "/" + rackHeight.getValue() + "/" + rackDepth.getSelectedItem());
    return m;
  }

  private void save(int requested) {
    if (host != null && !save.isEnabled()) {
      return; // a fill is running, or Fill & Next waits for the next label: keys do nothing
    }
    if (purpose == Purpose.ITEM && existing == null && creator == null) {
      // PENDING-LABELS 7.1: a pending label's code typed (or scanned) into Add Item
      String typedCode = askedPending ? null : labelCodeTyped();
      askedPending = false;
      if (typedCode != null) {
        askedPending = true;
        Background.run(
            () -> dev.homelabinv.desktop.labels.FillLabelBox.waitingCode(ctx, typedCode),
            code -> {
              if (code == null) {
                save(requested);
              } else {
                offerFill(code, requested);
              }
            },
            e -> save(requested));
        return;
      }
    }
    boolean label = purpose == Purpose.FILL || purpose == Purpose.DRAFT;
    if (label && (requested == DUPLICATE || requested == PRINT)) {
      return; // a pending label: no Save & Duplicate, no printing (it is printed)
    }
    int another =
        label
            ? (requested == NEW && purpose == Purpose.FILL ? NEW : CLOSE) // Fill & Next
            : creator != null ? CLOSE : requested; // a label moves once: Save only
    errors.clear();
    // FIXES F-05: typed or scanned text in a picker must match something before saving
    boolean picked = category.resolveTyped();
    if (existing == null) {
      picked &= locationPick.resolveTyped();
      picked &= parent.resolveTyped();
    }
    if (!picked) {
      return;
    }
    List<String> dropped = droppedValues();
    if (!dropped.isEmpty()
        && JOptionPane.showConfirmDialog(
                this,
                "These values don't belong to "
                    + (selectedCategory() == null ? "this category" : selectedCategory().name())
                    + " and won't be saved:\n• "
                    + String.join("\n• ", dropped)
                    + "\n\nSave anyway?",
                "Save",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE)
            != JOptionPane.OK_OPTION) {
      return;
    }
    Map<String, Object> f = fieldValues();
    Map<String, Object> custom = customValues();
    save.setEnabled(false);
    saveAnother.setEnabled(false);
    saveDuplicate.setEnabled(false);
    savePrint.setEnabled(false);
    if (fillNext != null) {
      fillNext.setEnabled(false);
    }
    ItemService service = new ItemService(ctx.db());
    if (existing == null) {
      if (location != null && parent.valueId() == null) {
        f.put("location_id", location.id());
      }
      if (parent.valueId() != null) {
        f.put("parent_id", parent.valueId().toString());
      }
      f.put("status", status.getSelectedItem());
      ItemService.RackPos rack = rackPos();
      if (rack != null) {
        f.put("rack_u_start", rack.uStart());
        f.put("rack_u_height", rack.uHeight());
        f.put("rack_face", rack.face());
      }
      boolean consumable = selectedCategory() != null && selectedCategory().consumable();
      if (consumable && !quantity.getText().isBlank()) {
        f.put("quantity", quantity.getText());
      }
      f.entrySet().removeIf(e -> e.getValue() instanceof String s && s.isBlank());
      List<String> tagList = new ArrayList<>();
      for (String t : tags.getText().split(",")) {
        if (!t.isBlank()) {
          tagList.add(t.trim());
        }
      }
      custom
          .entrySet()
          .removeIf(
              e ->
                  e.getValue() == null
                      || (e.getValue() instanceof String s && s.isBlank())
                      || (e.getValue() instanceof List<?> l && l.isEmpty()));
      Background.run(
          () ->
              creator != null
                  ? creator.create(f, custom, tagList)
                  : service.create(ctx.actor(), f, custom, tagList),
          item -> done(item, another),
          this::failed);
    } else {
      Map<String, Object> customChanges = new LinkedHashMap<>();
      custom.forEach(
          (k, v) -> {
            Object old = existing.custom().get(k);
            boolean blank =
                v == null
                    || (v instanceof String s && s.isBlank())
                    || (v instanceof List<?> l && l.isEmpty());
            if (blank ? old != null : !Objects.equals(String.valueOf(v), display(k, old))) {
              customChanges.put(k, blank ? null : v);
            }
          });
      ItemService.RackPos rack = rackPos();
      ItemService.RackPos had =
          existing.racked()
              ? new ItemService.RackPos(
                  existing.rackUStart(), existing.rackUHeight(), existing.rackFace())
              : null;
      if (rack != null || had != null) {
        f.remove("rack_face"); // set with the position below
      }
      Background.run(
          () -> {
            Item saved =
                service.update(ctx.actor(), existing.id(), existing.version(), f, customChanges);
            return Objects.equals(rack, had)
                ? saved
                : service.setRackPosition(ctx.actor(), existing.id(), rack);
          },
          item -> {
            dev.homelabinv.desktop.actions.ItemUndo.edited(ctx, existing, item); // SPEC-MENUS 6.4
            done(item, another == PRINT ? PRINT : CLOSE);
          },
          this::failed);
    }
  }

  private boolean isDefaultLocation() {
    return location != null
        && location.id().equals(dev.homelabinv.desktop.ui.DefaultLocation.id(ctx.cfg()));
  }

  private void updateDefaultLocationLink() {
    boolean any = location != null && ctx.cfg().fileExists();
    defaultLocationLink.setVisible(any);
    if (!any) {
      return;
    }
    boolean isDefault = isDefaultLocation();
    defaultLocationLink.setText(
        isDefault
            ? "<html>✓ Default location on this computer · <u>clear</u></html>"
            : "<html><u>Make this the default location</u></html>");
    defaultLocationLink.setForeground(
        isDefault
            ? dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color()
            : dev.homelabinv.desktop.ui.Tokens.ACCENT.color());
    defaultLocationLink.setToolTipText(
        isDefault
            ? "New items on this computer start here. Click to stop using a default."
            : "New items on this computer will start in " + location.code() + ".");
  }

  private void toggleDefaultLocation() {
    dev.homelabinv.desktop.ui.DefaultLocation.set(ctx.cfg(), isDefaultLocation() ? null : location);
    updateDefaultLocationLink();
  }

  /**
   * Setting "Print when an item is created" (labels.auto_print): sends the new item's label to the
   * default printer with its category's template. Read at save time, so a change applies at once.
   */
  static void autoPrint(java.awt.Window toastOn, AppContext ctx, Item item) {
    if (!ctx.can(dev.homelabinv.core.domain.Action.PRINT_LABELS)) {
      return;
    }
    Background.run(
        () -> {
          boolean on =
              ctx.db()
                  .jdbi()
                  .withHandle(
                      h ->
                          dev.homelabinv.core.service.SettingsService.getBool(
                              h, "labels.auto_print", false));
          if (!on) {
            return null;
          }
          var ps = new dev.homelabinv.core.print.PrintService(ctx.db());
          var printer = ps.printer((String) null);
          ps.print(ctx.actor(), printer, null, ps.itemTargets(List.of(item)), 1);
          return printer.name();
        },
        name -> {
          if (name != null) {
            dev.homelabinv.desktop.ui.Toast.show(
                toastOn, "Label for " + item.assetTag() + " sent to " + name);
          }
        },
        e ->
            dev.homelabinv.desktop.ui.Toast.show(
                toastOn,
                "Couldn't print the label for " + item.assetTag() + ": " + e.getMessage()));
  }

  /** The rack position typed in the form, or null when the lowest U is blank. */
  private ItemService.RackPos rackPos() {
    String t = rackU.getText().strip();
    if (t.isEmpty()) {
      return null;
    }
    try {
      return new ItemService.RackPos(
          Integer.parseInt(t),
          (Integer) rackHeight.getValue(),
          (dev.homelabinv.core.domain.RackFace) rackDepth.getSelectedItem());
    } catch (NumberFormatException e) {
      return null;
    }
  }

  /** FIXES F-15: Front, Rear, Full depth. */
  public static String depthLabel(dev.homelabinv.core.domain.RackFace f) {
    return switch (f) {
      case FRONT -> "Front";
      case REAR -> "Rear";
      case BOTH -> "Full depth";
    };
  }

  private String display(String key, Object old) {
    if (old == null) {
      return null;
    }
    Category c = selectedCategory();
    for (CustomFieldDef d : data.fields().getOrDefault(c.id(), List.of())) {
      if (d.key().equals(key) && d.type() == dev.homelabinv.core.domain.FieldType.BYTES) {
        return ItemColumns.custom(d, old);
      }
    }
    return old instanceof java.math.BigDecimal b
        ? b.stripTrailingZeros().toPlainString()
        : old instanceof Boolean b ? (b ? "yes" : "no") : String.valueOf(old);
  }

  private void done(Item item, int another) {
    result = item;
    onSaved.accept(item);
    if (host != null) { // PENDING-LABELS 5.2: Fill, Fill & Next (never auto-printed)
      dev.homelabinv.desktop.components.CompletionField.clearCache();
      if (another == NEW) {
        clearForNext();
        setFillEnabled(true);
      }
      host.filled(this, item, another == NEW);
      if (another != NEW) {
        snapshot = values();
        dispose();
      }
      return;
    }
    if (existing == null && another != PRINT && creator == null) { // label mode: sticker exists
      autoPrint(getOwner() != null ? getOwner() : this, ctx, item);
    }
    dev.homelabinv.desktop.components.CompletionField.clearCache(); // new values to suggest
    if (another == CLOSE || another == PRINT) {
      dispose();
      if (another == PRINT) {
        java.awt.Window owner = getOwner();
        javax.swing.SwingUtilities.invokeLater(
            () -> PrintDialog.forItems(owner, ctx, List.of(item)));
      }
      return;
    }
    // Save & Duplicate: everything stays except what identifies one item (the tag is new anyway)
    serial.setText("");
    hostname.setText("");
    ip.setText("");
    if (another == NEW) {
      // Save & New: only category, type, location and purchase stay
      for (JTextField t :
          List.<JTextField>of(
              name,
              manufacturer,
              model,
              partNumber,
              slot,
              os,
              firmware,
              power,
              url,
              tags,
              quantity,
              minQuantity)) {
        t.setText("");
      }
      description.setText("");
      typed.clear();
      buildCustom();
    }
    save.setEnabled(true);
    saveAnother.setEnabled(true);
    saveDuplicate.setEnabled(true);
    savePrint.setEnabled(true);
    snapshot = values();
    baseTitle = baseTitle == null ? "New item" : baseTitle;
    retitle();
    dev.homelabinv.desktop.ui.Toast.show(this, "Saved " + item.assetTag() + "  " + item.name());
    (another == NEW ? name : serial).requestFocusInWindow();
  }

  private void failed(Throwable e) {
    save.setEnabled(true);
    saveAnother.setEnabled(true);
    saveDuplicate.setEnabled(true);
    savePrint.setEnabled(true);
    setFillEnabled(true);
    if (host != null && host.failed(this, e)) {
      return;
    }
    if (e instanceof ValidationException v && errors.show(v)) {
      return;
    }
    ErrorDialog.show(this, e);
  }

  private void cancel() {
    if (host != null) {
      if (changed()) { // PENDING-LABELS 5.2: keep what was typed as the label's draft
        Object[] opts = {"Keep", "Discard", "Cancel"};
        int r =
            JOptionPane.showOptionDialog(
                this,
                "Keep what you typed as a draft?",
                getTitle(),
                JOptionPane.YES_NO_CANCEL_OPTION,
                JOptionPane.QUESTION_MESSAGE,
                null,
                opts,
                opts[0]);
        if (r == 0) {
          saveAsDraft(null);
          return;
        }
        if (r != 1) {
          return;
        }
      }
      dispose();
      return;
    }
    if (!values().equals(snapshot)) {
      int r =
          JOptionPane.showConfirmDialog(
              this,
              "Discard your changes?",
              getTitle(),
              JOptionPane.YES_NO_OPTION,
              JOptionPane.WARNING_MESSAGE);
      if (r != JOptionPane.YES_OPTION) {
        return;
      }
    }
    dispose();
  }

  public Item result() {
    return result;
  }
}
