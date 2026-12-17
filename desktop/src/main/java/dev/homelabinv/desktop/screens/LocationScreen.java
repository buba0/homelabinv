package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.Node;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.dialogs.ItemFormDialog;
import dev.homelabinv.desktop.dialogs.LocationDialog;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.theme.StatusChipRenderer;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Font;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import net.miginfocom.swing.MigLayout;

/**
 * Location screen (SPEC 4.5): breadcrumb, sub-locations with counts, items (optionally including
 * sub-locations), totals, buttons. Later phases add the rack view, notes and photos.
 */
public final class LocationScreen implements Screen {
  /** A block contributed by later phases (RackPanel, notes, photos), shown above the items. */
  public interface Section {
    JComponent build(AppContext ctx, Location location, Runnable reload);
  }

  /** Buttons contributed by later phases (Print label, Start audit here). */
  public interface Button {
    String label();

    Action needs();

    void run(LocationScreen screen, Location location);
  }

  public static final List<Section> SECTIONS = new ArrayList<>();
  public static final List<Button> BUTTONS = new ArrayList<>();

  record Data(
      Location location,
      List<Location> crumb,
      List<Node> children,
      List<Item> items,
      java.util.Map<UUID, java.math.BigDecimal> prices) {}

  private final AppContext ctx;
  private final Consumer<Item> openItem;
  private final Consumer<Location> openLocation;
  private final Runnable treeChanged;
  private final JPanel panel =
      new JPanel(
          new MigLayout("insets 8, wrap 1, hidemode 3", "[grow,fill]", "[][][][][grow,fill][]"));
  private final JCheckBox includeSub = new JCheckBox("Include sub-locations");
  private final ItemsModel itemsModel = new ItemsModel();
  private final dev.homelabinv.desktop.components.HTable itemsTable =
      new dev.homelabinv.desktop.components.HTable(itemsModel);
  private UUID id;
  private Location location;
  private Runnable onShown = () -> {};
  private UUID highlight;
  private String title = "Location";

  public LocationScreen(
      AppContext ctx,
      Consumer<Item> openItem,
      Consumer<Location> openLocation,
      Runnable treeChanged) {
    this.ctx = ctx;
    this.openItem = openItem;
    this.openLocation = openLocation;
    this.treeChanged = treeChanged;
    itemsTable.setDefaultRenderer(
        dev.homelabinv.core.domain.Status.class, new StatusChipRenderer());
    itemsTable.setName("locationItems");
    // SPEC-MENUS 7.3 / FIXES F-13 menu; 6.3: paste onto a row = Put Into, onto the list = move here
    dev.homelabinv.desktop.frame.ItemMenus.install(itemsTable, this::selectedItems);
    itemsTable.setDragEnabled(true);
    itemsTable.setDropMode(javax.swing.DropMode.ON);
    itemsTable.setTransferHandler(
        new dev.homelabinv.desktop.transfer.ItemTransferHandler(
            r -> r < itemsModel.rows.size() ? itemsModel.rows.get(r).id() : null,
            (t, ids, row, cut, drop) -> {
              if (location == null) {
                return false;
              }
              java.util.UUID onto =
                  row < 0 ? null : itemsModel.rows.get(t.convertRowIndexToModel(row)).id();
              if (onto != null && !ids.contains(onto)) {
                dev.homelabinv.desktop.frame.ItemMoves.putInto(t, ids, onto);
              } else {
                dev.homelabinv.desktop.frame.ItemMoves.moveTo(t, ids, location, !cut && !drop);
              }
              return true;
            }));
    itemsTable.setCutRows(
        r ->
            r < itemsModel.rows.size()
                && dev.homelabinv.desktop.transfer.ItemClipboard.isCut(
                    itemsModel.rows.get(r).id()));
    dev.homelabinv.desktop.transfer.ItemClipboard.onChange(itemsTable::repaint);
    itemsTable.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            int r = itemsTable.selectedModelRow(); // FIXES F-12: model row, not view row
            if (e.getClickCount() == 2 && r >= 0) {
              openItem.accept(itemsModel.rows.get(r));
            }
          }
        });
    includeSub.addActionListener(e -> refresh());
  }

  @Override
  public String id() {
    return "location";
  }

  @Override
  public String title() {
    return title;
  }

  @Override
  public JComponent component() {
    return panel;
  }

  @Override
  public void open(Object arg) {
    id = arg instanceof Location l ? l.id() : (UUID) arg;
    refresh();
  }

  @Override
  public void refresh() {
    if (id == null) {
      return;
    }
    UUID lid = id;
    boolean sub = includeSub.isSelected();
    Background.run(
        () -> {
          LocationService locs = new LocationService(ctx.db());
          Location l = locs.get(lid);
          List<Node> kids =
              locs.tree().stream().filter(n -> lid.equals(n.location().parentId())).toList();
          List<Item> items = new ItemService(ctx.db()).inLocation(lid, sub);
          var prices =
              new dev.homelabinv.core.service.PurchaseService(ctx.db())
                  .latestUnitPrices(items.stream().map(Item::id).toList());
          return new Data(l, locs.breadcrumb(lid), kids, items, prices);
        },
        d -> {
          if (lid.equals(id)) {
            show(d);
            if (highlight != null) {
              for (int r = 0; r < itemsModel.rows.size(); r++) {
                if (itemsModel.rows.get(r).id().equals(highlight)) {
                  int v = itemsTable.convertRowIndexToView(r);
                  itemsTable.setRowSelectionInterval(v, v);
                  itemsTable.scrollRectToVisible(itemsTable.getCellRect(v, 0, true));
                }
              }
              highlight = null;
            }
            onShown.run();
          }
        },
        e -> ErrorDialog.show(panel, e));
  }

  private void show(Data d) {
    location = d.location();
    title = d.location().code();
    panel.removeAll();
    JPanel crumb = new JPanel(new MigLayout("insets 0, gap 2"));
    for (int k = 0; k < d.crumb().size(); k++) {
      Location l = d.crumb().get(k);
      if (k < d.crumb().size() - 1) {
        crumb.add(ItemScreen.link(l.name(), () -> openLocation.accept(l)));
        crumb.add(new JLabel("›"));
      } else {
        JLabel me = new JLabel(l.name());
        me.setFont(me.getFont().deriveFont(Font.BOLD, me.getFont().getSize2D() + 6f));
        crumb.add(me);
      }
    }
    panel.add(crumb);
    Location l = d.location();
    List<Item> active = d.items().stream().filter(i -> !i.archived()).toList();
    int watts = active.stream().mapToInt(i -> i.powerDrawW() == null ? 0 : i.powerDrawW()).sum();
    JLabel info =
        new JLabel(
            l.code()
                + " · "
                + l.type()
                + (l.isRack() ? " · " + l.rackUnits() + "U" : "")
                + (l.offsite() ? " · off-site" : "")
                + "   ·   "
                + active.size()
                + " item(s) · "
                + watts
                + " W");
    info.setName("locationInfo");
    panel.add(info);
    JPanel buttons = new JPanel(new MigLayout("insets 0"));
    JButton addItem = new JButton("Add item here");
    addItem.setEnabled(ctx.can(Action.EDIT_ITEMS));
    addItem.addActionListener(
        e ->
            ItemFormDialog.open(
                SwingUtilities.getWindowAncestor(panel), ctx, null, location, i -> refresh()));
    JButton addSub = new JButton("Add sub-location");
    addSub.setEnabled(ctx.can(Action.EDIT_LOCATIONS));
    addSub.addActionListener(
        e ->
            LocationDialog.open(
                SwingUtilities.getWindowAncestor(panel),
                ctx,
                null,
                location,
                x -> {
                  refresh();
                  treeChanged.run();
                }));
    JButton edit = new JButton("Edit location");
    edit.setEnabled(ctx.can(Action.EDIT_LOCATIONS));
    edit.addActionListener(
        e ->
            LocationDialog.open(
                SwingUtilities.getWindowAncestor(panel),
                ctx,
                location,
                null,
                x -> {
                  refresh();
                  treeChanged.run();
                }));
    JButton delete = new JButton("Delete");
    delete.setEnabled(ctx.can(Action.SOFT_DELETE));
    delete.addActionListener(e -> deleteLocation());
    buttons.add(addItem);
    buttons.add(addSub);
    buttons.add(edit);
    for (Button b : BUTTONS) {
      JButton jb = new JButton(b.label());
      jb.setEnabled(ctx.can(b.needs()));
      jb.addActionListener(e -> b.run(this, location));
      buttons.add(jb);
    }
    buttons.add(delete);
    panel.add(buttons);
    if (!d.children().isEmpty()) {
      JPanel subs = new JPanel(new MigLayout("insets 0, wrap 4", "[]16[]16[]16[]"));
      for (Node n : d.children()) {
        subs.add(
            ItemScreen.link(
                n.location().name() + " (" + n.totalItems() + ")",
                () -> openLocation.accept(n.location())));
      }
      panel.add(new JLabel("Sub-locations"));
      panel.add(subs);
    }
    for (Section s : SECTIONS) {
      JComponent c = s.build(ctx, l, this::refresh);
      if (c != null) {
        panel.add(c);
      }
    }
    panel.add(includeSub, "split 2");
    panel.add(new JLabel(""), "growx");
    itemsModel.set(d.items(), d.prices());
    panel.add(new JScrollPane(itemsTable), "grow, push, h 200::");
    panel.revalidate();
    panel.repaint();
  }

  /** Runs after each load (the main window republishes the selection). */
  public void onShown(Runnable r) {
    onShown = r;
    itemsTable
        .getSelectionModel()
        .addListSelectionListener(
            e -> {
              if (!e.getValueIsAdjusting()) {
                r.run();
              }
            });
  }

  /** Selects item {@code itemId} after the next load (Item → Show in Location). */
  public void highlight(UUID itemId) {
    highlight = itemId;
  }

  /** The location's item list. */
  public dev.homelabinv.desktop.components.HTable itemsTable() {
    return itemsTable;
  }

  /** Items selected in the location's item list. */
  public List<Item> selectedItems() {
    List<Item> out = new ArrayList<>();
    for (int r : itemsTable.getSelectedRows()) {
      out.add(itemsModel.rows.get(itemsTable.convertRowIndexToModel(r)));
    }
    return out;
  }

  public Location location() {
    return location;
  }

  public AppContext ctx() {
    return ctx;
  }

  /** Deletes the open location after asking (Edit → Delete…). */
  public void deleteLocation() {
    deleteLocation(location);
  }

  /** Delete… for any location (the location tree's menu too). */
  public void deleteLocation(Location location) {
    if (location == null) {
      return;
    }
    Object[] opts = {"Delete", "Move contents to the parent, then delete", "Cancel"};
    int r =
        JOptionPane.showOptionDialog(
            panel,
            "Delete " + location.code() + "?",
            "Delete location",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null,
            opts,
            opts[2]);
    if (r != 0 && r != 1) {
      return;
    }
    Location l = location;
    Background.run(
        () -> {
          new LocationService(ctx.db()).delete(ctx.actor(), l.id(), l.version(), r == 1);
          return null;
        },
        x -> {
          treeChanged.run();
          if (l.parentId() != null && l.id().equals(id)) {
            open(l.parentId());
          }
        },
        e -> ErrorDialog.show(panel, e));
  }

  /** Items in the location. */
  static final class ItemsModel extends AbstractTableModel {
    private static final String[] COLS = {"Tag", "Name", "Status", "Where", "Serial", "Price"};
    List<Item> rows = new ArrayList<>();
    java.util.Map<UUID, java.math.BigDecimal> prices = java.util.Map.of();

    void set(List<Item> r, java.util.Map<UUID, java.math.BigDecimal> p) {
      rows = r;
      prices = p;
      fireTableDataChanged();
    }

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
    public Class<?> getColumnClass(int c) {
      return switch (c) {
        case 2 -> dev.homelabinv.core.domain.Status.class;
        case 5 -> java.math.BigDecimal.class;
        default -> String.class;
      };
    }

    @Override
    public Object getValueAt(int r, int c) {
      Item i = rows.get(r);
      return switch (c) {
        case 0 -> i.assetTag();
        case 1 -> i.name();
        case 2 -> i.status();
        case 3 ->
            (i.racked()
                    ? "U" + i.rackUStart() + (i.rackUHeight() > 1 ? "–U" + i.rackUEnd() : "")
                    : "")
                + (i.parentId() != null ? " (inside another item)" : "");
        case 4 -> i.serialNumber();
        default -> prices.get(i.id());
      };
    }
  }
}
