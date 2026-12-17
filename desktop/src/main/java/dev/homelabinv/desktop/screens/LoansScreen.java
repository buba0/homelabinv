package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Loan;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.service.LoanService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.dialogs.StatusDialog;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.util.Background;
import java.awt.Color;
import java.awt.Component;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import net.miginfocom.swing.MigLayout;

/** Loans (SPEC 12.4): open loans, overdue first, and the history of returned ones. */
public final class LoansScreen implements Screen, dev.homelabinv.desktop.filter.HasFilterBar {
  private final AppContext ctx;
  private final Consumer<Item> openItem;
  private final JPanel panel =
      new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][][grow,fill][][grow,fill]"));
  private final Model open = new Model(true);
  private final Model returned = new Model(false);
  private final dev.homelabinv.desktop.components.HTable openTable =
      new dev.homelabinv.desktop.components.HTable(open);
  private final dev.homelabinv.desktop.filter.ListFilter filter;
  private int loads;

  public LoansScreen(AppContext ctx, Consumer<Item> openItem) {
    this.ctx = ctx;
    this.openItem = openItem;
    JButton back = new JButton("Record return…");
    back.setEnabled(ctx.can(Action.EDIT_LOANS));
    back.addActionListener(
        e -> {
          int r = openTable.selectedModelRow();
          if (r >= 0) {
            Item i = open.items.get(open.rows.get(r).itemId());
            StatusDialog.open(
                SwingUtilities.getWindowAncestor(panel), ctx, List.of(i), this::refresh);
          }
        });
    openTable.setDefaultRenderer(
        Object.class,
        new DefaultTableCellRenderer() {
          @Override
          public Component getTableCellRendererComponent(
              JTable t, Object v, boolean sel, boolean f, int row, int col) {
            Component c = super.getTableCellRendererComponent(t, v, sel, f, row, col);
            if (!sel) {
              c.setForeground(
                  open.rows.get(row).overdue(LocalDate.now())
                      ? new Color(0xdc2626)
                      : t.getForeground());
            }
            return c;
          }
        });
    dev.homelabinv.desktop.components.HTable retTable =
        new dev.homelabinv.desktop.components.HTable(returned);
    openTable.setEmptyText("Nothing is lent out · Item › Lend… starts a loan");
    retTable.setEmptyText("No returned loans yet");
    for (JTable t : List.of(openTable, retTable)) {
      Model m = (Model) t.getModel();
      t.addMouseListener(
          new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
              if (e.getClickCount() == 2 && t.getSelectedRow() >= 0) {
                Item i =
                    m.items.get(m.rows.get(t.convertRowIndexToModel(t.getSelectedRow())).itemId());
                if (i != null) {
                  openItem.accept(i);
                }
              }
            }
          });
    }
    filter =
        new dev.homelabinv.desktop.filter.ListFilter(
            ctx, "loans", "overdue:yes borrower:alice due:next7d", this::refresh);
    filter.table(openTable);
    panel.add(filter.bar(), "growx");
    panel.add(new JLabel("Open loans (overdue in red)"), "split 2, growx");
    panel.add(back, "growx 0");
    panel.add(new JScrollPane(openTable), "grow");
    panel.add(new JLabel("Returned"));
    panel.add(new JScrollPane(retTable), "grow");
  }

  @Override
  public String id() {
    return "loans";
  }

  @Override
  public String title() {
    return "Loans";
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

  /** The filter bar (tests, View → Filter). */
  @Override
  public dev.homelabinv.desktop.filter.FilterBar filterBar() {
    return filter.bar();
  }

  /** Keeps the rows the filter matched, in its order (FILTERS.md 7.1). */
  private static List<Loan> keep(List<Loan> all, Map<Object, Integer> order) {
    return all.stream()
        .filter(l -> order.containsKey(l.id()))
        .sorted(java.util.Comparator.comparingInt(l -> order.get(l.id())))
        .toList();
  }

  @Override
  public void refresh() {
    int run = ++loads;
    dev.homelabinv.core.filter.FilterSpec spec = filter.spec();
    String sort = filter.sort();
    Background.run(
        () -> {
          LoanService s = new LoanService(ctx.db());
          List<Loan> o0 = s.open();
          List<Loan> r0 = s.returned(200);
          Map<Object, Integer> order = new HashMap<>();
          List<Object> keys = filter.latestKeys(spec, sort, 10_000);
          for (int k = 0; k < keys.size(); k++) {
            order.put(keys.get(k), k);
          }
          List<Loan> o = keep(o0, order);
          List<Loan> r = keep(r0, order);
          int all = o0.size() + r0.size();
          Map<UUID, Item> items = new HashMap<>();
          ctx.db()
              .jdbi()
              .useHandle(
                  h -> {
                    ItemDao dao = new ItemDao(h);
                    for (Loan l : o) {
                      dao.findAnyById(l.itemId()).ifPresent(i -> items.put(i.id(), i));
                    }
                    for (Loan l : r) {
                      dao.findAnyById(l.itemId()).ifPresent(i -> items.put(i.id(), i));
                    }
                  });
          return new Object[] {o, r, items, all};
        },
        x -> {
          if (run != loads) {
            return;
          }
          @SuppressWarnings("unchecked")
          Map<UUID, Item> items = (Map<UUID, Item>) x[2];
          @SuppressWarnings("unchecked")
          List<Loan> o = (List<Loan>) x[0];
          @SuppressWarnings("unchecked")
          List<Loan> r = (List<Loan>) x[1];
          open.set(o, items);
          returned.set(r, items);
          filter.loaded(o.size() + r.size(), (int) x[3]);
        },
        e -> {
          if (run == loads) {
            filter.failed(e);
          }
        });
  }

  /** Loans table. */
  static final class Model extends AbstractTableModel {
    private final boolean openOnes;
    List<Loan> rows = new ArrayList<>();
    Map<UUID, Item> items = new HashMap<>();

    Model(boolean openOnes) {
      this.openOnes = openOnes;
    }

    void set(List<Loan> r, Map<UUID, Item> i) {
      rows = r;
      items = i;
      fireTableDataChanged();
    }

    @Override
    public int getRowCount() {
      return rows.size();
    }

    @Override
    public int getColumnCount() {
      return 6;
    }

    @Override
    public String getColumnName(int c) {
      return switch (c) {
        case 0 -> "Item";
        case 1 -> "Borrower";
        case 2 -> "Contact";
        case 3 -> "Since";
        case 4 -> openOnes ? "Due" : "Returned";
        default -> "Condition";
      };
    }

    @Override
    public Object getValueAt(int r, int c) {
      Loan l = rows.get(r);
      Item i = items.get(l.itemId());
      return switch (c) {
        case 0 -> i == null ? "?" : i.assetTag() + "  " + i.name();
        case 1 -> l.borrowerName();
        case 2 -> l.borrowerContact();
        case 3 -> l.loanedOn();
        case 4 -> openOnes ? l.dueOn() : l.returnedOn();
        default ->
            (l.conditionOut() == null ? "" : dev.homelabinv.core.i18n.Labels.of(l.conditionOut()))
                + (l.conditionIn() == null
                    ? ""
                    : " → " + dev.homelabinv.core.i18n.Labels.of(l.conditionIn()));
      };
    }
  }
}
