package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.Node;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.dialogs.LocationDialog;
import dev.homelabinv.desktop.filter.FilterBar;
import dev.homelabinv.desktop.filter.ListFilter;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.util.Background;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import net.miginfocom.swing.MigLayout;

/**
 * All locations as an indented table with item counts; double-click opens one. The filter bar
 * (FILTERS.md 7.1) narrows it: a filtered or re-sorted list is flat, in the filter's order.
 */
public final class LocationsScreen implements Screen, dev.homelabinv.desktop.filter.HasFilterBar {
  private final AppContext ctx;
  private final JPanel panel =
      new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][][grow,fill]"));
  private final Model model = new Model();
  private final ListFilter filter;
  private int loads;
  private int shown;

  public LocationsScreen(AppContext ctx, Consumer<Location> open, Runnable treeChanged) {
    this.ctx = ctx;
    JButton add = new JButton("New location");
    add.setEnabled(ctx.can(Action.EDIT_LOCATIONS));
    add.addActionListener(
        e ->
            LocationDialog.open(
                SwingUtilities.getWindowAncestor(panel),
                ctx,
                null,
                null,
                l -> {
                  refresh();
                  treeChanged.run();
                }));
    dev.homelabinv.desktop.components.HTable t =
        new dev.homelabinv.desktop.components.HTable(model);
    t.setName("locationsTable");
    t.setEmptyText("No locations match this filter");
    filter = new ListFilter(ctx, "locations", "type:rack free>=4 parent:LAB", this::refresh);
    filter.table(t);
    t.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2 && t.getSelectedRow() >= 0) {
              open.accept(model.rows.get(t.convertRowIndexToModel(t.getSelectedRow())).location());
            }
          }
        });
    panel.add(add, "growx 0");
    panel.add(filter.bar(), "growx");
    panel.add(new JScrollPane(t), "grow");
  }

  @Override
  public String id() {
    return "locations";
  }

  @Override
  public String title() {
    return "Locations";
  }

  @Override
  public JComponent component() {
    return panel;
  }

  @Override
  public void open(Object arg) {
    if (!filter.open(arg)) {
      refresh();
    }
  }

  @Override
  public void refresh() {
    int run = ++loads;
    FilterSpec spec = filter.spec();
    String sort = filter.sort();
    boolean flat = !spec.isEmpty() || !"code".equals(sort);
    Background.run(
        () -> {
          List<Node> all = new LocationService(ctx.db()).tree();
          if (!flat) {
            return Map.entry(all, all.size());
          }
          Map<Object, Node> byId = new HashMap<>();
          all.forEach(n -> byId.put(n.location().id(), n));
          List<Node> out = new ArrayList<>();
          for (Object k : filter.latestKeys(spec, sort, 10_000)) {
            Node n = byId.get(k);
            if (n != null) {
              out.add(n);
            }
          }
          return Map.entry(out, all.size());
        },
        r -> {
          if (run != loads) {
            return;
          }
          shown++;
          model.flat = flat;
          model.set(r.getKey());
          filter.loaded(r.getKey().size(), r.getValue());
        },
        e -> {
          if (run == loads) {
            filter.failed(e);
          }
        });
  }

  /** The filter bar (tests, View → Filter). */
  @Override
  public FilterBar filterBar() {
    return filter.bar();
  }

  /** Codes listed, in view order (tests). */
  public List<String> shownCodes() {
    List<String> out = new ArrayList<>();
    for (int i = 0; i < model.getRowCount(); i++) {
      out.add(model.rows.get(i).location().code());
    }
    return out;
  }

  /** Finished loads (tests wait for it to grow). */
  public int shown() {
    return shown;
  }

  /** Table rows. */
  static final class Model extends AbstractTableModel {
    private static final String[] COLS = {"Name", "Code", "Type", "Items here", "Items in total"};
    List<Node> rows = new ArrayList<>();
    boolean flat;

    void set(List<Node> r) {
      rows = r;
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
    public Object getValueAt(int r, int c) {
      Node n = rows.get(r);
      Location l = n.location();
      return switch (c) {
        case 0 -> (flat ? "" : "    ".repeat(l.depth())) + l.name();
        case 1 -> l.code();
        case 2 ->
            dev.homelabinv.core.i18n.Labels.of(l.type())
                + (l.isRack() ? " " + l.rackUnits() + "U" : "");
        case 3 -> n.directItems();
        default -> n.totalItems();
      };
    }
  }
}
