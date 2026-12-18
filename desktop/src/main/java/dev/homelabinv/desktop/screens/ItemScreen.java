package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.HistoryEvent;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.repo.HistoryDao;
import dev.homelabinv.core.repo.ManufacturerDao;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.HistoryText;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.ItemColumns;
import dev.homelabinv.desktop.dialogs.ItemFormDialog;
import dev.homelabinv.desktop.dialogs.MoveDialog;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.theme.StatusChipRenderer;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import net.miginfocom.swing.MigLayout;

/**
 * Item screen (SPEC 12.4): header strip, then tabs. Overview and History are built here; later
 * phases register more tabs (Interfaces, Purchase &amp; warranty, Maintenance, Loans, Notes,
 * Files). Checks the row's version every 15 s (12.5).
 */
public final class ItemScreen implements Screen {
  /** A tab contributed by another phase. */
  public interface Tab {
    String title();

    /** Built on the EDT; load data with Background. {@code reload} refreshes the screen. */
    JComponent build(AppContext ctx, Item item, Runnable reload);
  }

  /** Header buttons contributed by later phases (Change status, Print label, ...). */
  public interface HeaderAction {
    String label();

    Action needs();

    void run(ItemScreen screen, Item item);
  }

  public static final List<Tab> TABS = new ArrayList<>();
  public static final List<HeaderAction> ACTIONS = new ArrayList<>();

  /** Everything the screen shows, loaded in one go. */
  record Data(
      Item item,
      Category category,
      String manufacturer,
      List<Location> crumb,
      List<Item> parents,
      List<Item> children,
      List<String> tags,
      List<CustomFieldDef> fields,
      List<HistoryEvent> history) {}

  private final AppContext ctx;
  private final Consumer<Item> openItem;
  private final Consumer<Location> openLocation;
  private final JPanel panel =
      new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][][grow,fill]"));
  private final JPanel staleBar = new JPanel(new MigLayout("insets 4 8 4 8", "[grow][]"));
  private final JPanel header = new JPanel(new MigLayout("insets 0", "[][][grow][]"));
  private final JTabbedPane tabs = new JTabbedPane();
  private final Timer versionCheck;
  private UUID itemId;
  private Item item;
  private String title = "Item";

  public ItemScreen(AppContext ctx, Consumer<Item> openItem, Consumer<Location> openLocation) {
    this.ctx = ctx;
    this.openItem = openItem;
    this.openLocation = openLocation;
    staleBar.setBackground(dev.homelabinv.desktop.ui.Tokens.WARNING_TINT.color());
    JButton reload = new JButton("Reload");
    reload.addActionListener(e -> refresh());
    JLabel staleText = new JLabel("Changed by someone else.");
    staleText.setForeground(dev.homelabinv.desktop.ui.Tokens.TEXT.color());
    staleBar.add(staleText);
    staleBar.add(reload);
    staleBar.setVisible(false);
    staleBar.setName("staleBar");
    panel.add(staleBar, "hidemode 3");
    panel.add(header);
    panel.add(tabs, "grow");
    tabs.setName("itemTabs");
    versionCheck = new Timer(15_000, e -> checkVersion());
  }

  @Override
  public String id() {
    return "item";
  }

  @Override
  public String title() {
    return title;
  }

  @Override
  public JComponent component() {
    return panel;
  }

  public Item item() {
    return item;
  }

  public AppContext ctx() {
    return ctx;
  }

  @Override
  public void open(Object arg) {
    itemId = arg instanceof Item i ? i.id() : (UUID) arg;
    refresh();
  }

  @Override
  public void refresh() {
    if (itemId == null) {
      return;
    }
    UUID id = itemId;
    Background.run(
        () -> load(id),
        d -> {
          if (id.equals(itemId)) {
            show(d);
          }
        },
        e -> ErrorDialog.show(panel, e));
  }

  Data load(UUID id) {
    ItemService items = new ItemService(ctx.db());
    Item i = items.get(id);
    CategoryService cats = new CategoryService(ctx.db());
    Category c = cats.get(i.categoryId());
    String mfr =
        i.manufacturerId() == null
            ? null
            : ctx.db()
                .jdbi()
                .withExtension(ManufacturerDao.class, d -> d.findById(i.manufacturerId()))
                .map(m -> m.name())
                .orElse(null);
    List<Location> crumb =
        i.locationId() == null
            ? List.of()
            : new LocationService(ctx.db()).breadcrumb(i.locationId());
    List<HistoryEvent> hist =
        ctx.db().jdbi().withExtension(HistoryDao.class, d -> d.forEntity("item", id, 500));
    return new Data(
        i,
        c,
        mfr,
        crumb,
        items.ancestors(id),
        items.children(id),
        items.tags(id),
        cats.fields(c.id()),
        hist);
  }

  private Runnable onShown = () -> {};

  /** Runs after each load (the main window republishes the selection). */
  public void onShown(Runnable r) {
    onShown = r;
  }

  private void show(Data d) {
    item = d.item();
    javax.swing.SwingUtilities.invokeLater(() -> onShown.run());
    title = d.item().assetTag() + " " + d.item().name();
    staleBar.setVisible(false);
    buildHeader(d);
    int sel = Math.max(0, tabs.getSelectedIndex());
    tabs.removeAll();
    tabs.addTab("Overview", overview(d));
    for (Tab t : TABS) {
      tabs.addTab(t.title(), t.build(ctx, d.item(), this::refresh));
    }
    tabs.addTab("History", history(d));
    tabs.setSelectedIndex(Math.min(sel, tabs.getTabCount() - 1));
    versionCheck.restart();
    panel.revalidate();
    panel.repaint();
  }

  private void buildHeader(Data d) {
    header.removeAll();
    Item i = d.item();
    // SPEC-MENUS 5.5: values can be selected and copied
    JTextField tag = new dev.homelabinv.desktop.text.ValueField(i.assetTag());
    tag.setName("itemTag");
    tag.setFont(tag.getFont().deriveFont(Font.BOLD, tag.getFont().getSize2D() + 6f));
    JTextField name = new dev.homelabinv.desktop.text.ValueField(i.name());
    name.setName("itemName");
    // FIXES F-13: right-click the title → Copy Special ▸ (every field)
    java.util.function.Supplier<javax.swing.JMenuItem> copyMenu =
        () -> dev.homelabinv.desktop.frame.ItemMenus.copyMenu(null, List.of(i), null);
    tag.putClientProperty(dev.homelabinv.desktop.text.ValueField.EXTRA_MENU, copyMenu);
    name.putClientProperty(dev.homelabinv.desktop.text.ValueField.EXTRA_MENU, copyMenu);
    name.setFont(name.getFont().deriveFont(tag.getFont().getSize2D() - 2f));
    StatusChipRenderer chip = new StatusChipRenderer();
    chip.setStatus(i.status());
    chip.setName("itemStatus");
    header.add(tag);
    header.add(name);
    JPanel chipRow = new JPanel(new MigLayout("insets 0, gap 8"));
    chipRow.add(chip);
    chipRow.add(labelChip(i));
    header.add(chipRow, "gapleft 12");
    JPanel buttons = new JPanel(new MigLayout("insets 0"));
    JButton edit = new JButton("Edit");
    edit.setName("editItem");
    edit.setEnabled(ctx.can(Action.EDIT_ITEMS));
    edit.addActionListener(e -> edit());
    JButton move = new JButton("Move");
    move.setName("moveItem");
    move.setEnabled(ctx.can(Action.EDIT_ITEMS));
    move.addActionListener(e -> move());
    buttons.add(edit);
    buttons.add(move);
    for (HeaderAction a : ACTIONS) {
      JButton b = new JButton(a.label());
      b.setEnabled(ctx.can(a.needs()));
      b.addActionListener(e -> a.run(this, item));
      buttons.add(b);
    }
    JButton delete = new JButton("Delete");
    delete.setEnabled(ctx.can(Action.SOFT_DELETE));
    delete.addActionListener(e -> deleteItem());
    buttons.add(delete);
    header.add(buttons, "wrap");
    JPanel crumb = new JPanel(new MigLayout("insets 0, gap 2"));
    for (int k = 0; k < d.crumb().size(); k++) {
      Location l = d.crumb().get(k);
      crumb.add(link(l.name(), () -> openLocation.accept(l)));
      if (k < d.crumb().size() - 1) {
        crumb.add(new JLabel("›"));
      }
    }
    if (i.racked()) {
      crumb.add(
          new JLabel(
              "  U"
                  + i.rackUStart()
                  + (i.rackUHeight() > 1 ? "–U" + i.rackUEnd() : "")
                  + " "
                  + i.rackFace()));
    }
    for (Item p : d.parents().reversed()) {
      crumb.add(new JLabel(" › "));
      crumb.add(link(p.assetTag() + " " + p.name(), () -> openItem.accept(p)));
    }
    if (i.slot() != null) {
      crumb.add(new JLabel("  [" + i.slot() + "]"));
    }
    header.add(crumb, "span 4");
    // FIXES F-04: one chip per link (click opens the other item); amber when a pair is separated
    JPanel chips = new JPanel(new MigLayout("insets 0, gap 8"));
    chips.setName("linkChips");
    header.add(chips, "newline, span 4, hidemode 3");
    chips.setVisible(false);
    Background.run(
        () -> new dev.homelabinv.core.service.LinkService(ctx.db()).links(i.id()),
        links -> {
          for (var l : links) {
            JLabel c =
                link(
                    l.label() + " " + l.other().assetTag() + " · " + l.other().name(),
                    () -> openItem.accept(l.other()));
            c.setName("linkChip");
            chips.add(c);
            if (l.separated()) {
              JLabel warn =
                  new JLabel("⚠ " + l.other().name() + " is elsewhere: " + l.otherLocation());
              warn.setName("separatedChip");
              warn.setOpaque(true);
              warn.setBackground(dev.homelabinv.desktop.ui.Tokens.WARNING_TINT.color());
              warn.setForeground(dev.homelabinv.desktop.ui.Tokens.WARNING.color());
              warn.setBorder(javax.swing.BorderFactory.createEmptyBorder(1, 6, 1, 6));
              chips.add(warn);
            }
          }
          chips.setVisible(!links.isEmpty());
          header.revalidate();
        },
        e -> {});
  }

  /**
   * LABEL-REASSIGN.md 2.3: grey "No label" or amber "Label out of date · Reprint" for active items;
   * nothing when the label was printed. Loaded in the background.
   */
  private JComponent labelChip(Item i) {
    JPanel p = new JPanel(new MigLayout("insets 0, gap 4"));
    p.setName("labelChip");
    if (i.archived() || i.deletedAt() != null) {
      return p;
    }
    Background.run(
        () -> new dev.homelabinv.core.service.TagService(ctx.db()).labelInfo(i.id()),
        li -> {
          switch (li.state()) {
            case NONE -> {
              dev.homelabinv.desktop.ui.Chip c =
                  new dev.homelabinv.desktop.ui.Chip(
                      "No label", dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
              c.setName("noLabelChip");
              p.add(c);
            }
            case OUTDATED -> {
              dev.homelabinv.desktop.ui.Chip c =
                  new dev.homelabinv.desktop.ui.Chip(
                      "Label out of date", dev.homelabinv.desktop.ui.Tokens.WARNING.color());
              c.setName("outdatedLabelChip");
              p.add(c);
              if (ctx.can(Action.PRINT_LABELS)) {
                JLabel reprint =
                    link(
                        "Reprint",
                        () ->
                            dev.homelabinv.desktop.dialogs.PrintDialog.forItems(
                                SwingUtilities.getWindowAncestor(panel), ctx, List.of(i)));
                reprint.setName("reprintLabel");
                p.add(reprint);
              }
            }
            case PRINTED -> {}
          }
          header.revalidate();
          header.repaint();
        },
        e -> {});
    return p;
  }

  static JLabel link(String text, Runnable action) {
    JLabel l =
        new JLabel("<html><u>" + text.replace("&", "&amp;").replace("<", "&lt;") + "</u></html>");
    l.setForeground(dev.homelabinv.desktop.ui.Tokens.ACCENT.color());
    l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    l.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            action.run();
          }
        });
    return l;
  }

  private JComponent overview(Data d) {
    Item i = d.item();
    JPanel p =
        new JPanel(
            new MigLayout("insets 8, wrap 4", "[right]rel[grow,fill]24[right]rel[grow,fill]"));
    field(p, "Category", d.category().name());
    field(p, "Condition", dev.homelabinv.core.i18n.Labels.of(i.condition()));
    field(p, "Manufacturer", d.manufacturer());
    field(p, "Model", i.model());
    field(p, "Part number", i.partNumber());
    field(p, "Serial", i.serialNumber());
    field(p, "Hostname", i.hostname());
    field(p, "IP", i.primaryIp());
    field(p, "OS", i.os());
    field(p, "Firmware", i.firmware());
    field(p, "Power", i.powerDrawW() == null ? null : i.powerDrawW() + " W");
    if (i.consumable()) {
      field(
          p,
          "Quantity",
          i.quantity().stripTrailingZeros().toPlainString()
              + " "
              + i.unit()
              + (i.minQuantity() == null
                  ? ""
                  : " (min " + i.minQuantity().stripTrailingZeros().toPlainString() + ")"));
    }
    field(p, "Tags", d.tags().isEmpty() ? null : String.join(", ", d.tags()));
    if (i.externalUrl() != null) {
      p.add(new JLabel("Link"));
      p.add(link(i.externalUrl(), () -> browse(i.externalUrl())));
    }
    if (!d.fields().isEmpty()) {
      JLabel h = new JLabel("Custom fields");
      h.setFont(h.getFont().deriveFont(Font.BOLD));
      p.add(h, "span 4, gaptop 10, left");
      for (CustomFieldDef f : d.fields()) {
        field(p, f.label(), ItemColumns.custom(f, i.custom().get(f.key())));
      }
    }
    List<java.util.Map<String, Object>> extra =
        dev.homelabinv.core.service.CustomFields.extraOf(i.custom());
    if (!extra.isEmpty()) {
      // FIXES B-04: fields stored on this item only; an editor can move one to the category
      JLabel h = new JLabel("Other fields");
      h.setFont(h.getFont().deriveFont(Font.BOLD));
      p.add(h, "span 4, gaptop 10, left");
      boolean canPromote = ctx.can(dev.homelabinv.core.domain.Action.ADD_CUSTOM_FIELDS);
      for (java.util.Map<String, Object> f : extra) {
        String label = String.valueOf(f.get("label"));
        dev.homelabinv.core.domain.FieldType type =
            dev.homelabinv.core.domain.FieldType.valueOf(
                String.valueOf(f.get("type")).toUpperCase(java.util.Locale.ROOT));
        CustomFieldDef shown =
            new CustomFieldDef(
                null, null, "_extra", label, type, null, List.of(), false, false, false, 0, 0);
        field(p, label, ItemColumns.custom(shown, f.get("value")));
        if (canPromote) {
          p.add(
              link("Add to category " + d.category().name(), () -> promote(i, f, type)),
              "span 2, left");
        } else {
          p.add(new JLabel(""), "span 2");
        }
      }
    }
    if (i.description() != null) {
      JLabel h = new JLabel("Description");
      h.setFont(h.getFont().deriveFont(Font.BOLD));
      p.add(h, "span 4, gaptop 10, left");
      p.add(new dev.homelabinv.desktop.text.ValueArea(i.description()), "span 4, growx");
    }
    for (OverviewSection s : OVERVIEW) {
      s.add(ctx, i, p, this::refresh);
    }
    if (!d.children().isEmpty()) {
      JLabel h = new JLabel("Contains (" + d.children().size() + ")");
      h.setFont(h.getFont().deriveFont(Font.BOLD));
      p.add(h, "span 4, gaptop 10, left");
      for (Item c : d.children()) {
        p.add(
            link(
                c.assetTag() + "  " + c.name() + (c.slot() == null ? "" : "  [" + c.slot() + "]"),
                () -> openItem.accept(c)),
            "span 3, left");
        StatusChipRenderer chip = new StatusChipRenderer();
        chip.setStatus(c.status());
        p.add(chip, "left");
      }
    }
    JScrollPane sp = new JScrollPane(p);
    sp.setBorder(null);
    sp.getVerticalScrollBar().setUnitIncrement(16);
    return sp;
  }

  /** Moves an item-only field into the item's category, keeping its value (FIXES B-04). */
  private void promote(
      Item i, java.util.Map<String, Object> f, dev.homelabinv.core.domain.FieldType type) {
    String label = String.valueOf(f.get("label"));
    String key = dev.homelabinv.desktop.dialogs.AddFieldDialog.keyFor(label);
    Background.run(
        () -> {
          var cats = new dev.homelabinv.core.service.CategoryService(ctx.db());
          int order = cats.fields(i.categoryId()).size() * 10 + 10;
          cats.addField(
              ctx.actor(),
              new CustomFieldDef(
                  null,
                  i.categoryId(),
                  key,
                  label,
                  type,
                  null,
                  List.of(),
                  false,
                  false,
                  false,
                  order,
                  0));
          List<java.util.Map<String, Object>> rest = new ArrayList<>();
          for (var x : dev.homelabinv.core.service.CustomFields.extraOf(i.custom())) {
            if (!label.equals(String.valueOf(x.get("label")))) {
              rest.add(x);
            }
          }
          java.util.Map<String, Object> changes = new java.util.LinkedHashMap<>();
          changes.put(key, f.get("value"));
          changes.put(dev.homelabinv.core.service.CustomFields.EXTRA, rest);
          return new ItemService(ctx.db())
              .update(ctx.actor(), i.id(), i.version(), java.util.Map.of(), changes);
        },
        x -> refresh(),
        e -> ErrorDialog.show(panel, e));
  }

  /** Extra Overview blocks from later phases (pinned notes, warranty chip, ...). */
  public interface OverviewSection {
    void add(AppContext ctx, Item item, JPanel overview, Runnable reload);
  }

  public static final List<OverviewSection> OVERVIEW = new ArrayList<>();

  private static void field(JPanel p, String label, String value) {
    JLabel l = new JLabel(label);
    l.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
    p.add(l);
    if (value == null || value.isBlank()) {
      p.add(new JLabel("—"));
    } else {
      p.add(new dev.homelabinv.desktop.text.ValueField(value));
    }
  }

  private JComponent history(Data d) {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][][grow,fill]"));
    JComboBox<String> filter =
        new JComboBox<>(
            new String[] {
              "All actions",
              "create",
              "update",
              "move",
              "status_change",
              "print",
              "scan",
              "checkout",
              "checkin",
              "delete",
              "restore",
              "code_reassigned",
              "code_reassign_undone"
            });
    DefaultListModel<String> lm = new DefaultListModel<>();
    Runnable fill =
        () -> {
          lm.clear();
          String f = (String) filter.getSelectedItem();
          Instant now = Instant.now();
          for (HistoryEvent e : d.history()) {
            if (f == null || f.startsWith("All") || f.equals(e.action())) {
              lm.addElement(HistoryText.sentence(e) + HistoryText.suffix(e, now));
            }
          }
        };
    filter.addActionListener(e -> fill.run());
    fill.run();
    JList<String> list = new dev.homelabinv.desktop.components.HList<>(lm);
    list.setName("historyList");
    // SPEC-MENUS 7.6: Copy
    dev.homelabinv.desktop.components.Popups.install(
        list,
        () -> {
          if (list.getSelectedValuesList().isEmpty()) {
            return null;
          }
          javax.swing.JPopupMenu pm = new javax.swing.JPopupMenu();
          pm.setName("historyPopup");
          pm.add(
              dev.homelabinv.desktop.components.Popups.item(
                  "Copy",
                  true,
                  () ->
                      dev.homelabinv.desktop.components.Popups.copy(
                          String.join("\n", list.getSelectedValuesList()))));
          return pm;
        });
    p.add(codesSection(d.item()), "growx");
    p.add(filter, "growx 0");
    p.add(new JScrollPane(list), "grow");
    return p;
  }

  /**
   * LABEL-REASSIGN.md 9.3: "Codes" at the top of History: every code this item has had, with dates
   * and how ("HL-000200 · 2025-03-02 to 2026-12-09 · retired when this item took HL-000123").
   */
  private JComponent codesSection(Item item) {
    JPanel p = new JPanel(new MigLayout("insets 0 0 8 0, wrap 1, gap 2", "[grow,fill]"));
    p.setName("codesSection");
    JLabel t = new JLabel("Codes");
    t.setFont(t.getFont().deriveFont(Font.BOLD));
    p.add(t);
    UUID id = item.id();
    Background.run(
        () -> {
          var tags = new dev.homelabinv.core.service.TagService(ctx.db());
          return dev.homelabinv.desktop.tags.CodeHistoryWindow.itemCodeLines(
              tags.itemHistory(id), tags.reassignmentsForItem(id), id);
        },
        lines -> {
          for (String l : lines) {
            JLabel x = new JLabel(l);
            x.setName("codeLine");
            p.add(x, "gapleft 8");
          }
          if (lines.isEmpty()) {
            p.add(new JLabel(item.assetTag() + " (no code history recorded)"), "gapleft 8");
          }
          p.revalidate();
        },
        e -> {});
    return p;
  }

  private void checkVersion() {
    if (item == null || !panel.isShowing()) {
      return;
    }
    Item seen = item;
    Background.run(
        () -> new ItemService(ctx.db()).get(seen.id()).version(),
        v -> {
          if (v != seen.version() && seen == item) {
            staleBar.setVisible(true);
            panel.revalidate();
          }
        },
        e -> {});
  }

  public void edit() {
    if (item == null || !ctx.can(Action.EDIT_ITEMS)) {
      return;
    }
    ItemFormDialog.open(SwingUtilities.getWindowAncestor(panel), ctx, item, null, i -> refresh());
  }

  public void move() {
    if (item == null || !ctx.can(Action.EDIT_ITEMS)) {
      return;
    }
    MoveDialog.open(SwingUtilities.getWindowAncestor(panel), ctx, List.of(item), this::refresh);
  }

  /** Selects the tab titled {@code title} (Item → Show History). */
  public void showTab(String title) {
    for (int i = 0; i < tabs.getTabCount(); i++) {
      if (tabs.getTitleAt(i).equals(title)) {
        tabs.setSelectedIndex(i);
      }
    }
  }

  /** Soft-deletes the open item after asking (Edit → Delete…). */
  public void deleteItem() {
    if (item == null) {
      return;
    }
    if (JOptionPane.showConfirmDialog(
            panel,
            "Delete " + item.assetTag() + " " + item.name() + "?",
            "Delete",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE)
        != JOptionPane.YES_OPTION) {
      return;
    }
    Item i = item;
    Background.run(
        () -> {
          new ItemService(ctx.db()).delete(ctx.actor(), i.id(), i.version());
          return null;
        },
        r -> {
          versionCheck.stop();
          header.removeAll();
          tabs.removeAll();
          header.add(
              new JLabel(
                  i.assetTag()
                      + " "
                      + i.name()
                      + " was deleted. Admins can restore it for 30 days."));
          panel.revalidate();
          panel.repaint();
        },
        e -> ErrorDialog.show(panel, e));
  }

  static void browse(String url) {
    try {
      java.awt.Desktop.getDesktop().browse(java.net.URI.create(url));
    } catch (java.io.IOException | UnsupportedOperationException | IllegalArgumentException e) {
      JOptionPane.showMessageDialog(null, "Can't open " + url + ": " + e.getMessage());
    }
  }
}
