package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.service.ReportService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;
import net.miginfocom.swing.MigLayout;

/**
 * Reports (SPEC 10.6): pick one, see the table, export CSV or PDF. "Limit to" (FILTERS 7.2) runs
 * the report on the items of a saved view, the current Items filter, or a typed filter.
 */
public final class ReportsScreen implements Screen {
  /** One entry of the "Limit to" combo. */
  record Limit(String label, String kind, dev.homelabinv.core.filter.ViewService.View view) {
    @Override
    public String toString() {
      return label;
    }
  }

  static final Limit ALL = new Limit("All items", "all", null);
  static final Limit CURRENT = new Limit("Current Items filter", "current", null);
  static final Limit CUSTOM = new Limit("Custom filter…", "custom", null);

  final JComboBox<Limit> limit = new JComboBox<>(new Limit[] {ALL, CURRENT, CUSTOM});
  final javax.swing.JTextField limitText = new javax.swing.JTextField(24);
  private final java.util.function.Supplier<dev.homelabinv.core.filter.FilterSpec> itemsFilter;
  private boolean viewsLoaded;
  private final AppContext ctx;
  private final ReportService rs;
  private final JPanel panel =
      new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow,fill]"));
  private final JComboBox<String> which =
      new JComboBox<>(new String[] {"value", "power", "disks", "insurance"});
  private final JLabel title = new JLabel(" ");
  private final JTable table = new dev.homelabinv.desktop.components.HTable();
  private ReportService.Table current;

  public ReportsScreen(AppContext ctx) {
    this(ctx, () -> dev.homelabinv.core.filter.FilterSpec.empty("items"));
  }

  /** {@code itemsFilter}: the Items list's current filter, for "Limit to: Current Items filter". */
  public ReportsScreen(
      AppContext ctx,
      java.util.function.Supplier<dev.homelabinv.core.filter.FilterSpec> itemsFilter) {
    this.ctx = ctx;
    this.itemsFilter = itemsFilter;
    limit.setName("reportLimit");
    limitText.setName("reportLimitText");
    limitText.setToolTipText(
        "A filter in the Items filter syntax, e.g. status:deployed loc:RACK-A");
    limitText.setVisible(false);
    limit.addActionListener(
        e -> {
          limitText.setVisible(limit.getSelectedItem() == CUSTOM);
          panel.revalidate();
          if (limit.getSelectedItem() != CUSTOM || !limitText.getText().isBlank()) {
            refresh();
          }
        });
    limitText.addActionListener(e -> refresh());
    this.rs = new ReportService(ctx.db());
    which.setName("reportPicker");
    table.setName("reportTable");
    table.setAutoCreateRowSorter(true);
    which.addActionListener(e -> refresh());
    JButton csv = new JButton("Export CSV…");
    JButton pdf = new JButton("Export PDF…");
    csv.addActionListener(e -> export(false));
    pdf.addActionListener(e -> export(true));
    title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD, title.getFont().getSize2D() + 2f));
    panel.add(which, "split 7, growx 0");
    panel.add(new JLabel("Limit to:"), "gapleft 12, growx 0");
    panel.add(limit, "growx 0");
    panel.add(limitText, "growx 0, hidemode 3");
    panel.add(title, "growx");
    panel.add(csv, "growx 0");
    panel.add(pdf, "growx 0");
    panel.add(new JScrollPane(table));
  }

  void export(boolean pdf) {
    if (current == null) {
      return;
    }
    JFileChooser fc = new JFileChooser();
    fc.setSelectedFile(new File(which.getSelectedItem() + (pdf ? ".pdf" : ".csv")));
    if (fc.showSaveDialog(panel) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    File f = fc.getSelectedFile();
    ReportService.Table t = current;
    Background.run(
        () -> {
          if (pdf) {
            Files.write(f.toPath(), rs.pdf(t));
          } else {
            Files.writeString(f.toPath(), t.csv(), StandardCharsets.UTF_8);
          }
          return f;
        },
        x -> {},
        e -> ErrorDialog.show(panel, e));
  }

  @Override
  public String id() {
    return "reports";
  }

  @Override
  public String title() {
    return "Reports";
  }

  @Override
  public JComponent component() {
    return panel;
  }

  @Override
  public void open(Object arg) {
    if (arg instanceof String s) {
      which.setSelectedItem(s);
    }
    refresh();
  }

  /** Adds the saved views to "Limit to" once (between Current and Custom). */
  private void loadViews() {
    if (viewsLoaded) {
      return;
    }
    viewsLoaded = true;
    Background.run(
        () -> new dev.homelabinv.core.filter.ViewService(ctx.db()).list(ctx.actor(), "items"),
        views -> {
          int at = 2;
          for (var v : views) {
            limit.insertItemAt(new Limit("View: " + v.name(), "view", v), at++);
          }
        },
        e -> {});
  }

  @Override
  public void refresh() {
    loadViews();
    String name = (String) which.getSelectedItem();
    Limit l = (Limit) limit.getSelectedItem();
    String typed = limitText.getText();
    dev.homelabinv.core.filter.FilterSpec itemsNow = itemsFilter.get();
    Background.run(
        () -> {
          if (l == null || l == ALL) {
            return rs.report(name);
          }
          return switch (l.kind()) {
            case "current" -> rs.report(name, itemsNow, "current Items filter");
            case "view" ->
                rs.report(
                    name,
                    new dev.homelabinv.core.filter.ViewService(ctx.db()).spec(l.view()),
                    l.view().name());
            default ->
                typed.isBlank()
                    ? rs.report(name)
                    : rs.report(
                        name,
                        new dev.homelabinv.core.search.SearchService(ctx.db()).parse(typed),
                        typed.strip());
          };
        },
        t -> {
          current = t;
          title.setText(t.title());
          DefaultTableModel m =
              new DefaultTableModel(t.headers().toArray(), 0) {
                private static final long serialVersionUID = 1L;

                @Override
                public boolean isCellEditable(int r, int c) {
                  return false;
                }
              };
          t.rows().forEach(r -> m.addRow(r.toArray()));
          table.setModel(m);
        },
        e -> ErrorDialog.show(panel, e));
  }
}
