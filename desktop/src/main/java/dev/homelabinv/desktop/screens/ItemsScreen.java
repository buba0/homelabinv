package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.SavedView;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ItemFields;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.QueryParseException;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.ItemColumns;
import dev.homelabinv.desktop.components.ItemTable;
import dev.homelabinv.desktop.components.PagedItemTableModel;
import dev.homelabinv.desktop.dialogs.MoveDialog;
import dev.homelabinv.desktop.filter.FilterBar;
import dev.homelabinv.desktop.filter.FilterHost;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import net.miginfocom.swing.MigLayout;

/**
 * Items (SPEC 10.3): filter-language search box, paged SQL-sorted table, column picker, bulk
 * actions, saved views (10.4).
 */
public final class ItemsScreen
    implements Screen, FilterHost, dev.homelabinv.desktop.filter.HasFilterBar {
  private final AppContext ctx;
  private final JPanel panel =
      new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][][grow,fill]"));
  private final JLabel viewName = new JLabel("All items");

  /** FILTERS.md 2: chips, quick chips, typed filter, count. */
  private final FilterBar bar;

  private FieldRegistry registry = ItemFields.builtInRegistry();
  private ViewService.View openView;
  private boolean restored;
  private String lastSaved;
  private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
      new com.fasterxml.jackson.databind.ObjectMapper();

  /** LABEL-REASSIGN 2.3: "Print labels for all" in the Needs a label view (label: filters). */
  private final JButton printAll = new JButton("Print labels for all");

  private final PagedItemTableModel model;
  private final ItemTable table;
  private final Consumer<Item> openItem;
  private final Runnable viewsChanged;
  private SavedView view;
  private boolean columnsLoaded;
  private final javax.swing.JComboBox<String> viewMode =
      new javax.swing.JComboBox<>(new String[] {"Table", "Tree", "Cards"});
  private final java.awt.CardLayout centreLayout = new java.awt.CardLayout();
  private final JPanel centre = new JPanel(centreLayout);
  private final javax.swing.JTree tree =
      new dev.homelabinv.desktop.components.HTree(
          new javax.swing.tree.DefaultMutableTreeNode("Items"));
  private final javax.swing.DefaultListModel<dev.homelabinv.core.search.ItemRow> cardRows =
      new javax.swing.DefaultListModel<>();
  private final javax.swing.JList<dev.homelabinv.core.search.ItemRow> cards =
      new dev.homelabinv.desktop.components.HList<>(cardRows);
  private final java.util.Map<java.util.UUID, javax.swing.ImageIcon> photos =
      new java.util.concurrent.ConcurrentHashMap<>();

  /**
   * FILTERS 7.2 bulk edit: "Select all N matching" (every row of the filter, not only the loaded
   * page). Null = off; any change of selection or filter turns it off.
   */
  private List<Item> allMatching;

  /** The bar above the table offering / showing "all N matching items selected". */
  private final JLabel selectAllBanner = new JLabel();

  private boolean selectingAll;

  /** Rows the table had at the last load (more rows = the next page was appended). */
  private int loadedRows;

  /** Told when "all matching" turns on or off (the main window's selection for menus). */
  private Runnable onBulkChange = () -> {};

  public void onBulkChange(Runnable r) {
    onBulkChange = r == null ? () -> {} : r;
  }

  /** Tree and Cards show the first rows of the current filter (SPEC 10.3 view switch). */
  static final int VIEW_LIMIT = 1000;

  /** "Table", "Tree" or "Cards" (View → Items As). */
  public String viewMode() {
    return (String) viewMode.getSelectedItem();
  }

  public void setViewMode(String mode) {
    viewMode.setSelectedItem(mode);
  }

  /** View → Filter → Find in List (Edit → Filter This List before). */
  public void focusFilter() {
    bar.focusText();
  }

  @Override
  public FilterBar filterBar() {
    return bar;
  }

  /** Items currently shown in the table (the loaded page), for Export CSV of the list. */
  public List<Item> shownItems() {
    List<Item> out = new java.util.ArrayList<>();
    for (int r = 0; r < model.getRowCount(); r++) {
      out.add(model.row(r).item());
    }
    return out;
  }

  /** A short name for the current filter, for titles ("Overdue", "Items filter", "All items"). */
  public String filterLabel() {
    if (openView != null) {
      return openView.name();
    }
    return bar.spec().isEmpty() ? "All items" : "Items filter";
  }

  /** The current sort (asset tag when none). */
  public Sort currentSort() {
    return model.sort() == null ? Sort.parse("asset_tag") : model.sort();
  }

  /** The columns shown, in order (for CSV export as shown). */
  public List<ItemColumns.Col> shownColumns() {
    return model.columns();
  }

  /** True while "all N matching items" are selected (FILTERS 7.2). */
  public boolean allMatchingSelected() {
    return allMatching != null;
  }

  /**
   * What bulk actions work on: every matching item after "Select all N matching", else the selected
   * rows.
   */
  public List<Item> bulkItems() {
    return allMatching != null ? allMatching : selectedItems();
  }

  /**
   * Selects every row of the current filter, not only the loaded page (FILTERS 7.2): loads them off
   * the EDT, selects the loaded rows and shows "All N matching items are selected".
   */
  public void selectAllMatching() {
    FilterSpec q = bar.spec();
    Sort s = currentSort();
    Background.run(
        () -> new SearchService(ctx.db()).all(q, s).stream().map(ItemRow::item).toList(),
        (List<Item> list) -> {
          selectingAll = true;
          try {
            if (model.getRowCount() > 0) {
              table.table().selectAll();
            }
          } finally {
            selectingAll = false;
          }
          allMatching = list;
          updateBanner();
          onBulkChange.run();
        },
        this::failed);
  }

  /** Turns "all matching" off (a filter change, a click on a row, Clear selection). */
  public void clearAllMatching() {
    if (allMatching != null) {
      allMatching = null;
      updateBanner();
      onBulkChange.run();
    }
  }

  /** The banner: offered when every loaded row is selected and the filter has more. */
  private void updateBanner() {
    int loaded = model.getRowCount();
    int total = model.total();
    if (allMatching != null) {
      selectAllBanner.setText(
          "<html>All <b>"
              + allMatching.size()
              + "</b> matching items are selected. <a href=''>Clear selection</a></html>");
      selectAllBanner.setVisible(true);
      return;
    }
    int selected = table.table().getSelectedRowCount();
    boolean offer = loaded > 0 && selected == loaded && total > loaded;
    if (offer) {
      selectAllBanner.setText(
          "<html>All "
              + loaded
              + " loaded items are selected. <a href=''>Select all "
              + total
              + " matching items</a></html>");
    }
    selectAllBanner.setVisible(offer);
  }

  /**
   * Asks before a bulk action on every matching item ("Change status of all 1 204 matching
   * items?"); true for a normal selection.
   */
  boolean confirmAll(String what, int n) {
    if (allMatching == null) {
      return true;
    }
    return JOptionPane.showConfirmDialog(
            panel,
            what + " all " + n + " matching items?",
            "All matching items",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE)
        == JOptionPane.OK_OPTION;
  }

  /**
   * File → Export CSV… on Items without a selection (FILTERS 7.2): every filtered row in the list's
   * sort, with the visible columns (or all fields for re-import).
   */
  public void exportList() {
    dev.homelabinv.desktop.dialogs.ExtrasDialogs.exportList(
        panel, ctx, bar.spec(), currentSort(), shownColumns(), model.total());
  }

  private void switchView() {
    String mode = (String) viewMode.getSelectedItem();
    centreLayout.show(centre, mode.toLowerCase(java.util.Locale.ROOT));
    if (!"Table".equals(mode)) {
      loadAlt(mode);
    }
  }

  private void loadAlt(String mode) {
    FilterSpec q = bar.spec();
    Sort s = model.sort() == null ? Sort.parse("asset_tag") : model.sort();
    dev.homelabinv.core.service.AttachmentService as =
        new dev.homelabinv.core.service.AttachmentService(ctx.db());
    Background.run(
        () -> {
          List<dev.homelabinv.core.search.ItemRow> rows =
              new SearchService(ctx.db()).page(q, s, null, VIEW_LIMIT).rows();
          if ("Cards".equals(mode)) {
            for (var r : rows) {
              java.util.UUID ph = r.item().photoId();
              if (ph != null && !photos.containsKey(ph)) {
                byte[] t = as.thumb(ph, 256);
                if (t != null) {
                  java.awt.image.BufferedImage img =
                      javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(t));
                  if (img != null) {
                    double k = Math.min(140.0 / img.getWidth(), 120.0 / img.getHeight());
                    photos.put(
                        ph,
                        new javax.swing.ImageIcon(
                            img.getScaledInstance(
                                (int) (img.getWidth() * k),
                                (int) (img.getHeight() * k),
                                java.awt.Image.SCALE_SMOOTH)));
                  }
                }
              }
            }
          }
          return rows;
        },
        rows -> {
          if ("Cards".equals(mode)) {
            cardRows.clear();
            rows.forEach(cardRows::addElement);
          } else {
            javax.swing.tree.DefaultMutableTreeNode root =
                new javax.swing.tree.DefaultMutableTreeNode("Items");
            java.util.Map<String, javax.swing.tree.DefaultMutableTreeNode> byLoc =
                new java.util.TreeMap<>();
            for (var r : rows) {
              String loc = r.locationCode() == null ? "(no location)" : r.locationCode();
              byLoc
                  .computeIfAbsent(loc, javax.swing.tree.DefaultMutableTreeNode::new)
                  .add(
                      new javax.swing.tree.DefaultMutableTreeNode(r) {
                        @Override
                        public String toString() {
                          return r.item().assetTag()
                              + "  "
                              + r.item().name()
                              + "  · "
                              + dev.homelabinv.core.i18n.Labels.of(r.item().status());
                        }
                      });
            }
            byLoc.values().forEach(root::add);
            tree.setModel(new javax.swing.tree.DefaultTreeModel(root));
            for (int i = 0; i < tree.getRowCount(); i++) {
              tree.expandRow(i);
            }
          }
          bar.showCount(rows.size(), model.totalAll(), sortText());
        },
        this::failed);
  }

  /** A photo card: thumbnail (or the category name), tag, name, status. */
  final class CardRenderer extends javax.swing.DefaultListCellRenderer {
    @Override
    public java.awt.Component getListCellRendererComponent(
        javax.swing.JList<?> l, Object v, int i, boolean sel, boolean f) {
      super.getListCellRendererComponent(l, v, i, sel, f);
      if (v instanceof dev.homelabinv.core.search.ItemRow r) {
        setVerticalTextPosition(BOTTOM);
        setHorizontalTextPosition(CENTER);
        setHorizontalAlignment(CENTER);
        javax.swing.ImageIcon ic =
            r.item().photoId() == null ? null : photos.get(r.item().photoId());
        setIcon(ic);
        String n =
            r.item().name().length() > 22
                ? r.item().name().substring(0, 21) + "…"
                : r.item().name();
        setText(
            "<html><center>"
                + (ic == null ? "<br><i>" + esc(r.categoryName()) + "</i><br><br>" : "")
                + "<b>"
                + r.item().assetTag()
                + "</b><br>"
                + esc(n)
                + "<br><small>"
                + dev.homelabinv.core.i18n.Labels.of(r.item().status())
                + "</small></center></html>");
      }
      return this;
    }
  }

  static String esc(String s) {
    return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;");
  }

  public ItemsScreen(AppContext ctx, Consumer<Item> openItem, Runnable viewsChanged) {
    this.ctx = ctx;
    this.openItem = openItem;
    this.viewsChanged = viewsChanged;
    this.model = new PagedItemTableModel(new SearchService(ctx.db()));
    this.table = new ItemTable(model, "items");
    this.bar = new FilterBar(ctx, this, "items", this::reload);
    viewName.setFont(
        viewName.getFont().deriveFont(java.awt.Font.BOLD, viewName.getFont().getSize2D() + 2f));
    JButton bulk = new JButton("Actions ▾");
    bulk.setName("bulkActions");
    viewMode.setName("viewMode");
    viewMode.addActionListener(e -> switchView());
    printAll.setName("printAllLabels");
    printAll.setToolTipText("Print labels for every item in this list, in one job.");
    printAll.setVisible(false);
    printAll.setEnabled(ctx.can(Action.PRINT_LABELS));
    printAll.addActionListener(e -> printAllListed());
    panel.add(viewName, "split 4, growx");
    panel.add(printAll, "growx 0, hidemode 3");
    panel.add(viewMode, "growx 0");
    panel.add(bulk, "growx 0");
    panel.add(bar, "growx");
    selectAllBanner.setName("selectAllBanner");
    selectAllBanner.setVisible(false);
    selectAllBanner.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
    selectAllBanner.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            if (allMatching != null) {
              clearAllMatching();
              table.table().clearSelection();
            } else {
              selectAllMatching();
            }
          }
        });
    panel.add(selectAllBanner, "growx, hidemode 3");
    centre.add(table, "table");
    centre.add(new javax.swing.JScrollPane(tree), "tree");
    javax.swing.JScrollPane cardsScroll = new javax.swing.JScrollPane(cards);
    centre.add(cardsScroll, "cards");
    cards.setLayoutOrientation(javax.swing.JList.HORIZONTAL_WRAP);
    cards.setVisibleRowCount(-1);
    cards.setFixedCellWidth(170);
    cards.setFixedCellHeight(170);
    cards.setName("itemCards");
    cards.setCellRenderer(new CardRenderer());
    tree.setName("itemTree");
    tree.setRootVisible(false);
    java.awt.event.MouseAdapter open2 =
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            if (e.getClickCount() != 2) {
              return;
            }
            Object sel = null;
            if (e.getSource() == cards) {
              sel = cards.getSelectedValue();
            } else if (tree.getSelectionPath() != null) {
              sel =
                  ((javax.swing.tree.DefaultMutableTreeNode)
                          tree.getSelectionPath().getLastPathComponent())
                      .getUserObject();
            }
            if (sel instanceof dev.homelabinv.core.search.ItemRow r) {
              openItem.accept(r.item());
            }
          }
        };
    cards.addMouseListener(open2);
    tree.addMouseListener(open2);
    panel.add(centre, "grow");
    table
        .table()
        .getSelectionModel()
        .addListSelectionListener(
            e -> {
              if (e.getValueIsAdjusting() || selectingAll) {
                return;
              }
              if (allMatching != null
                  && model.getRowCount() == loadedRows
                  && table.table().getSelectedRowCount() != model.getRowCount()) {
                allMatching = null; // the user changed the selection
                onBulkChange.run();
              }
              updateBanner();
            });
    model.onError(this::failed);
    table.onOpen(r -> openItem.accept(r.item()));
    model.onLoaded(this::loaded);
    // FILTERS 2.3: filter from a cell or a column header
    table
        .table()
        .putClientProperty(
            dev.homelabinv.desktop.frame.ItemMenus.CELL_MENU,
            (dev.homelabinv.desktop.frame.ItemMenus.CellMenu) this::cellMenu);
    table.onHeaderMenu(this::headerMenu);
    bulk.addActionListener(e -> bulkMenu().show(bulk, 0, bulk.getHeight()));
    // SPEC-MENUS 7.3 / FIXES F-13: the shared item menu; 6.1–6.3: copy, cut, paste, drag
    dev.homelabinv.desktop.frame.ItemMenus.install(table.table(), this::selectedItems);
    table.table().setDragEnabled(true);
    table
        .table()
        .setTransferHandler(
            new dev.homelabinv.desktop.transfer.ItemTransferHandler(
                r -> model.row(r).item().id(),
                new dev.homelabinv.desktop.transfer.ItemTransferHandler.Target() {
                  @Override
                  public boolean items(
                      javax.swing.JTable t,
                      List<java.util.UUID> ids,
                      int row,
                      boolean cut,
                      boolean drop) {
                    if (row < 0) {
                      return false;
                    }
                    dev.homelabinv.desktop.frame.ItemMoves.putInto(
                        t, ids, model.row(t.convertRowIndexToModel(row)).item().id());
                    return true;
                  }

                  @Override
                  public boolean text(javax.swing.JTable t, String text) {
                    return pasteText(text);
                  }
                }));
    ((dev.homelabinv.desktop.components.HTable) table.table())
        .setCutRows(
            r ->
                r < model.getRowCount()
                    && dev.homelabinv.desktop.transfer.ItemClipboard.isCut(
                        model.row(r).item().id()));
    dev.homelabinv.desktop.transfer.ItemClipboard.onChange(table.table()::repaint);
  }

  /**
   * SPEC-MENUS 6.2: codes pasted onto the list (not a field) filter it to those items ("Show these
   * 14 items"); rows with a tab-separated header line open the CSV import at the mapping step.
   */
  boolean pasteText(String text) {
    List<String> lines =
        text.lines().map(String::strip).filter(l -> !l.isEmpty()).distinct().toList();
    if (lines.isEmpty()) {
      return false;
    }
    if (lines.size() > 1 && lines.get(0).contains("\t")) {
      if (!ctx.can(Action.IMPORT_CSV)) {
        return false;
      }
      if (JOptionPane.showConfirmDialog(
              panel, "Import " + (lines.size() - 1) + " rows?", "Paste", JOptionPane.YES_NO_OPTION)
          == JOptionPane.YES_OPTION) {
        if (dev.homelabinv.desktop.dialogs.CsvImportDialog.openWith(
            SwingUtilities.getWindowAncestor(panel), ctx, text)) {
          refresh();
        }
      }
      return true;
    }
    ItemService s = new ItemService(ctx.db());
    Background.run(
        () -> {
          List<String> tags = new ArrayList<>();
          List<String> missing = new ArrayList<>();
          for (String code : lines) {
            try {
              tags.add(s.resolve(code).assetTag());
            } catch (RuntimeException e) {
              missing.add(code);
            }
          }
          return Map.entry(tags, missing);
        },
        r -> {
          List<String> tags = r.getKey();
          List<String> missing = r.getValue();
          if (!tags.isEmpty()) {
            String q = "asset:" + String.join(",", tags.stream().distinct().toList());
            bar.clearAll();
            bar.typeAndCommit(q);
            viewName.setText("Show these " + tags.size() + " items");
          }
          if (!missing.isEmpty()) {
            dev.homelabinv.desktop.ui.Toast.show(
                SwingUtilities.getWindowAncestor(panel),
                "Not found: "
                    + String.join(", ", missing.stream().limit(10).toList())
                    + (missing.size() > 10 ? " …" : ""));
          }
        },
        e -> ErrorDialog.show(panel, e));
    return true;
  }

  @Override
  public String id() {
    return "items";
  }

  @Override
  public String title() {
    return openView != null ? openView.name() : view == null ? "Items" : view.name();
  }

  @Override
  public JComponent component() {
    return panel;
  }

  /**
   * {@code arg}: null (keep the current filter; the first time, restore the last one, FILTERS 7.3),
   * a filter string (its conditions become chips), a {@link FilterSpec}, a {@link ViewService.View}
   * or an old {@link SavedView}.
   */
  @Override
  public void open(Object arg) {
    loadColumns(
        () -> {
          if (arg == null) {
            if (!restored) {
              restored = true;
              restoreLast();
            } else {
              clearAllMatching();
              model.reload(); // back from an item: same filter, fresh rows (7.3)
            }
          } else {
            restored = true;
            if (arg instanceof ViewService.View v) {
              openView(v);
            } else {
              openView = null;
              bar.setOpenSpec(null);
              view = arg instanceof SavedView sv ? sv : null;
              viewName.setText(view == null ? "All items" : view.name());
              table.setAvailable(
                  available, view == null || view.columns().isEmpty() ? null : view.columns());
              if (view != null) {
                model.resortQuietly(Sort.parse(view.sort()));
              }
              if (arg instanceof FilterSpec fs) {
                bar.setSpec(fs);
              } else {
                bar.clearAll();
                String q = view != null ? view.query() : arg instanceof String st ? st : "";
                if (!q.isBlank()) {
                  bar.typeAndCommit(q);
                }
              }
            }
          }
          SwingUtilities.invokeLater(bar::focusText);
        });
  }

  private java.util.Map<String, ItemColumns.Col> available = ItemColumns.all(List.of());

  private void loadColumns(Runnable then) {
    if (columnsLoaded) {
      then.run();
      return;
    }
    Background.run(
        () ->
            Map.entry(
                new CategoryService(ctx.db())
                    .allFields().stream().filter(CustomFieldDef::showInList).toList(),
                ctx.db().jdbi().withHandle(ItemFields::registry)),
        r -> {
          available = ItemColumns.all(r.getKey());
          registry = r.getValue();
          columnsLoaded = true;
          bar.loadQuick();
          then.run();
        },
        e -> {
          columnsLoaded = true;
          then.run();
        });
  }

  @Override
  public void refresh() {
    clearAllMatching(); // the data changed (e.g. after a bulk action): pick again
    columnsLoaded = false;
    loadColumns(model::reload);
  }

  public void saveState() {
    table.saveState();
  }

  /** The bar's filter changed: reload the list off the EDT (FILTERS 8.6). */
  private void reload(FilterSpec spec) {
    clearAllMatching();
    printAll.setVisible(mentions(spec.root(), "label_state"));
    bar.showCount(-1, -1, null);
    model.load(spec, model.sort());
    String mode = (String) viewMode.getSelectedItem();
    if (!"Table".equals(mode)) {
      loadAlt(mode);
    }
  }

  private static boolean mentions(dev.homelabinv.core.filter.FilterNode n, String field) {
    return switch (n) {
      case dev.homelabinv.core.filter.FilterNode.Cond c -> c.field().equals(field);
      case dev.homelabinv.core.filter.FilterNode.Group g ->
          g.items().stream().anyMatch(i -> mentions(i, field));
    };
  }

  private void loaded() {
    if (allMatching != null && model.getRowCount() > loadedRows) {
      // the next page arrived while "all matching" is on: its rows are selected too
      selectingAll = true;
      try {
        table.table().addRowSelectionInterval(loadedRows, model.getRowCount() - 1);
      } finally {
        selectingAll = false;
      }
    } else if (allMatching != null && table.table().getSelectedRowCount() != model.getRowCount()) {
      clearAllMatching(); // rows reloaded: the selection is gone
    }
    loadedRows = model.getRowCount();
    updateBanner();
    bar.showCount(model.total(), model.totalAll(), sortText());
    bar.refreshModified();
    saveLast();
  }

  /** "Name ↑" for the count line. */
  String sortText() {
    Sort s = model.sort();
    if (s == null) {
      return "";
    }
    String title = s.column();
    for (ItemColumns.Col c : available.values()) {
      if (s.column().equals(c.sortKey()) && !c.title().isEmpty()) {
        title = c.title();
        break;
      }
    }
    return title + (s.descending() ? " ↓" : " ↑");
  }

  private void failed(Throwable e) {
    bar.showCount(0, -1, null);
    if (!(e instanceof QueryParseException)) {
      ErrorDialog.show(panel, e);
    }
  }

  // ------------------------------------------------------------------ last state (7.3)

  private String stateJson() {
    var o = JSON.createObjectNode();
    o.put("spec", bar.base().json());
    o.put("text", bar.textField().getText());
    o.put("sort", model.sort() == null ? "asset_tag" : model.sort().toString());
    var a = o.putArray("columns");
    table.shownKeys().forEach(a::add);
    if (openView != null) {
      o.put("view", openView.id().toString());
    }
    return o.toString();
  }

  /** Saves the last filter, sort and columns per user (off the EDT, only when changed). */
  private void saveLast() {
    if (!restored) {
      return;
    }
    String json = stateJson();
    if (json.equals(lastSaved)) {
      return;
    }
    lastSaved = json;
    Background.run(
        () -> {
          new ViewService(ctx.db()).saveLastState(ctx.actor(), "items", json);
          return null;
        },
        x -> {},
        e -> {});
  }

  /**
   * Restores the last filter, sort and columns (FILTERS 7.3), and the view that was open: its name
   * shows again and "● Modified" compares with it, while the remembered filter (perhaps a changed
   * version of the view's) stays as it was.
   */
  private void restoreLast() {
    Background.run(
        () -> {
          ViewService vs = new ViewService(ctx.db());
          var st = vs.lastState(ctx.actor(), "items");
          return new java.util.AbstractMap.SimpleImmutableEntry<>(
              st, dev.homelabinv.desktop.filter.LastView.find(vs, ctx.actor(), st.orElse(null)));
        },
        r -> {
          var st = r.getKey();
          dev.homelabinv.desktop.filter.LastView lv = r.getValue();
          FilterSpec spec = FilterSpec.empty("items");
          String text = "";
          List<String> cols = null;
          try {
            if (st.isPresent()) {
              var o = JSON.readTree(st.get());
              if (o.hasNonNull("spec")) {
                spec = FilterSpec.parse(o.get("spec").asText());
              }
              text = o.path("text").asText("");
              if (o.hasNonNull("sort")) {
                model.resortQuietly(Sort.parse(o.get("sort").asText()));
              }
              if (o.path("columns").isArray() && o.get("columns").size() > 0) {
                cols = new ArrayList<>();
                for (var c : o.get("columns")) {
                  cols.add(c.asText());
                }
              }
              lastSaved = st.get();
            }
          } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            spec = FilterSpec.empty("items");
          }
          openView = lv == null ? null : lv.view();
          view = null;
          viewName.setText(openView == null ? "All items" : openView.name());
          table.setAvailable(available, cols);
          bar.setSpec(spec);
          bar.setOpenSpec(lv == null ? null : lv.spec());
          if (!text.isBlank()) {
            bar.textField().setText(text);
            bar.recompute();
          }
        },
        e -> {
          table.setAvailable(available, null);
          bar.setSpec(FilterSpec.empty("items"));
        });
  }

  // ------------------------------------------------------------------ FilterHost

  @Override
  public String screen() {
    return "items";
  }

  @Override
  public FieldRegistry registry() {
    return registry;
  }

  @Override
  public FilterSpec spec() {
    return bar.spec();
  }

  @Override
  public void setSpec(FilterSpec spec) {
    bar.setSpec(spec);
  }

  @Override
  public String sort() {
    return model.sort() == null ? null : model.sort().toString();
  }

  @Override
  public void setSort(String sort) {
    model.resort(Sort.parse(sort));
  }

  @Override
  public List<String> columns() {
    return table.shownKeys();
  }

  @Override
  public void setColumns(List<String> columns) {
    table.setAvailable(available, columns);
  }

  @Override
  public ViewService.View openView() {
    return openView;
  }

  @Override
  public void openView(ViewService.View v) {
    openView = v;
    view = null;
    viewName.setText(v == null ? "All items" : v.name());
    if (v == null) {
      bar.setOpenSpec(null);
      bar.clearAll();
      return;
    }
    // a view without columns or sort keeps the list's current ones
    table.setAvailable(
        available, v.columns() == null || v.columns().isEmpty() ? table.shownKeys() : v.columns());
    if (v.sort() != null && !v.sort().isBlank()) {
      try {
        model.resortQuietly(Sort.parse(v.sort()));
      } catch (IllegalArgumentException e) {
        // a sort this build doesn't know: keep the current one
      }
    }
    ViewService vs = new ViewService(ctx.db());
    dev.homelabinv.desktop.filter.LastView.used(ctx, v);
    Background.run(
        () -> vs.spec(v),
        spec -> {
          bar.setSpec(spec);
          bar.setOpenSpec(spec);
        },
        e -> ErrorDialog.show(panel, e));
  }

  @Override
  public int count() {
    return model.total();
  }

  // ------------------------------------------------------------------ filter from the table (2.3)

  boolean cellMenu(JPopupMenu m, int row, int col) {
    if (row >= model.getRowCount() || col >= model.columns().size()) {
      return false;
    }
    ItemColumns.Col c = model.columns().get(col);
    ItemRow r = model.row(row);
    var cond = ItemCellFilters.showOnly(registry, c.key(), r);
    var field = ItemCellFilters.field(registry, c.key());
    if (cond.isEmpty() && field.isEmpty()) {
      return false;
    }
    Object shown = model.getValueAt(row, col);
    String v = shown == null || shown.toString().isBlank() ? "(empty)" : shown.toString();
    if (shown instanceof dev.homelabinv.core.domain.Status st) {
      v = dev.homelabinv.core.i18n.Labels.of(st);
    }
    if (v.length() > 40) {
      v = v.substring(0, 39) + "…";
    }
    if (cond.isPresent()) {
      JMenuItem only = new JMenuItem("Show Only " + v);
      only.setName("showOnly");
      var cd = cond.get();
      only.addActionListener(e -> bar.addCondition(cd));
      JMenuItem hide = new JMenuItem("Hide " + v);
      hide.setName("hideValue");
      hide.addActionListener(e -> bar.addCondition(ItemCellFilters.hide(cd)));
      m.add(only);
      m.add(hide);
    }
    if (field.isPresent()) {
      JMenuItem by = new JMenuItem("Filter by " + c.title() + "…");
      by.setName("filterByColumn");
      var f = field.get();
      by.addActionListener(e -> bar.addFilter(f));
      m.add(by);
    }
    return true;
  }

  private void headerMenu(JPopupMenu m, String colKey) {
    ItemCellFilters.field(registry, colKey)
        .ifPresent(
            f -> {
              JMenuItem by = new JMenuItem("Filter by This Column…");
              by.setName("filterByThisColumn");
              by.addActionListener(e -> bar.addFilter(f));
              m.add(by);
              m.addSeparator();
            });
  }

  public List<Item> selectedItems() {
    List<Item> out = new ArrayList<>();
    for (ItemRow r : table.selected()) {
      out.add(r.item());
    }
    return out;
  }

  private JPopupMenu bulkMenu() {
    JPopupMenu m = new JPopupMenu();
    // FILTERS 7.2: the count the actions work on, and "select all matching"
    int n = bulkItems().size();
    JMenuItem count =
        new JMenuItem(
            n == 0
                ? "No items selected"
                : allMatching != null
                    ? "All " + n + " matching items selected"
                    : n + (n == 1 ? " item selected" : " items selected"));
    count.setName("bulkCount");
    count.setEnabled(false);
    m.add(count);
    int total = model.total();
    JMenuItem selAll = new JMenuItem("Select All " + Math.max(total, 0) + " Matching");
    selAll.setName("bulkSelectAll");
    selAll.setEnabled(total > 0 && (allMatching == null || allMatching.size() != total));
    selAll.addActionListener(e -> selectAllMatching());
    m.add(selAll);
    m.addSeparator();
    JMenuItem open = new JMenuItem("Open");
    open.addActionListener(e -> selectedItems().stream().findFirst().ifPresent(openItem));
    JMenuItem move =
        new JMenuItem(dev.homelabinv.desktop.actions.Shortcuts.tip("Move to…", "item.move"));
    move.setEnabled(ctx.can(Action.EDIT_ITEMS));
    move.addActionListener(e -> moveSelected());
    JMenuItem addTag = new JMenuItem("Add tag…");
    addTag.setEnabled(ctx.can(Action.EDIT_ITEMS));
    addTag.addActionListener(e -> editTags(true));
    JMenuItem rmTag = new JMenuItem("Remove tag…");
    rmTag.setEnabled(ctx.can(Action.EDIT_ITEMS));
    rmTag.addActionListener(e -> editTags(false));
    JMenuItem del = new JMenuItem("Delete…");
    del.setEnabled(ctx.can(Action.SOFT_DELETE));
    del.addActionListener(e -> deleteSelected());
    m.add(open);
    m.add(move);
    m.add(addTag);
    m.add(rmTag);
    m.addSeparator();
    m.add(del);
    JMenuItem all = new JMenuItem("Print labels for all listed…");
    all.setName("bulkPrintAll");
    all.setEnabled(ctx.can(Action.PRINT_LABELS));
    all.addActionListener(e -> printAllListed());
    m.add(all);
    for (BulkAction b : BULK) {
      JMenuItem it = new JMenuItem(b.label());
      it.setEnabled(ctx.can(b.needs()) && n > 0);
      it.addActionListener(
          e -> {
            List<Item> items = bulkItems();
            String what = b.label().replaceAll("<[^>]*>", "").replace("…", "").strip();
            if (confirmAll(what + ":", items.size())) {
              b.run(this, items);
            }
          });
      m.add(it);
    }
    return m;
  }

  /**
   * LABEL-REASSIGN 2.3: prints every item matching the current filter (not just the selection) in
   * one job, e.g. "Print labels for all" in the Needs a label view.
   */
  public void printAllListed() {
    dev.homelabinv.desktop.views.FilterUses.printAll(panel, ctx, bar.spec());
  }

  /** Bulk actions added by later phases (status change, print, export). */
  public record BulkAction(
      String label, Action needs, java.util.function.BiConsumer<ItemsScreen, List<Item>> action) {
    void run(ItemsScreen s, List<Item> items) {
      action.accept(s, items);
    }
  }

  public static final List<BulkAction> BULK = new ArrayList<>();

  public AppContext ctx() {
    return ctx;
  }

  public JComponent panel() {
    return panel;
  }

  /** The filter in use as text syntax (empty when none). */
  public String currentQuery() {
    return bar.textField().getText();
  }

  public void moveSelected() {
    List<Item> sel = bulkItems();
    if (sel.isEmpty() || !ctx.can(Action.EDIT_ITEMS) || !confirmAll("Move", sel.size())) {
      return;
    }
    MoveDialog.open(SwingUtilities.getWindowAncestor(panel), ctx, sel, this::refresh);
  }

  /** Add or remove tags on the selected items (Item → Tags). */
  public void editTags(boolean add) {
    List<Item> sel = bulkItems();
    if (sel.isEmpty()) {
      return;
    }
    String t =
        JOptionPane.showInputDialog(
            panel,
            (add ? "Add" : "Remove") + " tags (comma-separated) on " + sel.size() + " item(s)");
    if (t == null || t.isBlank()) {
      return;
    }
    List<String> names = List.of(t.split("\\s*,\\s*"));
    ItemService s = new ItemService(ctx.db());
    Background.run(
        () -> {
          for (Item i : sel) {
            if (add) {
              s.addTags(ctx.actor(), i.id(), names);
            } else {
              s.removeTags(ctx.actor(), i.id(), names);
            }
          }
          return null;
        },
        r -> refresh(),
        e -> ErrorDialog.show(panel, e));
  }

  /** Soft-deletes the selected items after asking (Edit → Delete…). */
  public void deleteSelected() {
    List<Item> sel = bulkItems();
    if (sel.isEmpty()) {
      return;
    }
    if (JOptionPane.showConfirmDialog(
            panel,
            "Delete " + sel.size() + " item(s)? Admins can restore them for 30 days.",
            "Delete",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE)
        != JOptionPane.YES_OPTION) {
      return;
    }
    ItemService s = new ItemService(ctx.db());
    Background.run(
        () -> {
          for (Item i : sel) {
            s.delete(ctx.actor(), i.id(), i.version());
          }
          return null;
        },
        r -> {
          dev.homelabinv.desktop.actions.ItemUndo.deleted(ctx, sel); // SPEC-MENUS 6.4
          refresh();
        },
        e -> {
          refresh();
          ErrorDialog.show(panel, e);
        });
  }
}
