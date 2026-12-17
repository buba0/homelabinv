package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.HistoryEvent;
import dev.homelabinv.core.service.HistoryText;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.table.AbstractTableModel;
import net.miginfocom.swing.MigLayout;

/** Activity (SPEC 9.3): all history events, filterable by user, action, entity type, dates; CSV. */
public final class ActivityScreen implements Screen, dev.homelabinv.desktop.filter.HasFilterBar {
  private static ZoneId zone() {
    return dev.homelabinv.desktop.ui.DisplayZone.zone();
  }

  private static DateTimeFormatter time() {
    return dev.homelabinv.desktop.ui.DisplayZone.fmt("yyyy-MM-dd HH:mm:ss");
  }

  private final AppContext ctx;
  private final JPanel panel =
      new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow,fill][]"));
  private final Model model = new Model();
  private final dev.homelabinv.desktop.filter.ListFilter filter;
  private int loads;
  private final JLabel status = new JLabel(" ");

  public ActivityScreen(AppContext ctx) {
    this.ctx = ctx;
    JButton csv = new JButton("Export CSV");
    csv.setName("activityCsv");
    filter =
        new dev.homelabinv.desktop.filter.ListFilter(
            ctx, "activity", "items:\"cat:Network\" when:last7d action:move", this::refresh);
    JPanel f = new JPanel(new MigLayout("insets 0, wrap 1", "[grow,fill]"));
    f.add(filter.bar(), "growx");
    f.add(csv, "growx 0");
    panel.add(f);
    dev.homelabinv.desktop.components.HTable t =
        new dev.homelabinv.desktop.components.HTable(model);
    t.setEmptyText("No activity matches these filters");
    t.getColumnModel().getColumn(3).setPreferredWidth(Ui.px(520));
    // SPEC-MENUS 7.6: Copy, Open Item
    dev.homelabinv.desktop.components.Popups.install(
        t,
        () -> {
          int r = t.getSelectedRow();
          if (r < 0) {
            return null;
          }
          HistoryEvent ev = model.rows.get(t.convertRowIndexToModel(r));
          javax.swing.JPopupMenu pm = new javax.swing.JPopupMenu();
          pm.setName("activityPopup");
          pm.add(
              dev.homelabinv.desktop.components.Popups.item(
                  "Copy",
                  true,
                  () -> dev.homelabinv.desktop.transfer.RowTransferHandler.copyRows(t)));
          pm.add(
              dev.homelabinv.desktop.components.Popups.item(
                  "Open Item",
                  "item".equals(ev.entityType()),
                  () -> {
                    if (javax.swing.SwingUtilities.getWindowAncestor(panel)
                        instanceof dev.homelabinv.desktop.frame.MainFrame mf) {
                      mf.nav().go("item", ev.entityId());
                    }
                  }));
          return pm;
        });
    panel.add(new JScrollPane(t), "grow");
    panel.add(status);
    filter.table(t);
    csv.addActionListener(e -> exportCsv());
  }

  @Override
  public String id() {
    return "activity";
  }

  @Override
  public String title() {
    return "Activity";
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

  @Override
  public void refresh() {
    int run = ++loads;
    dev.homelabinv.core.filter.FilterSpec spec = filter.spec();
    String sort = filter.sort();
    status.setText("Loading…");
    Background.run(
        () -> new dev.homelabinv.core.filter.ListFilterService(ctx.db()).activity(spec, sort, 2000),
        rows -> {
          if (run != loads) {
            return;
          }
          model.set(rows);
          status.setText(rows.size() == 2000 ? "Showing the first 2000 events" : " ");
          filter.loaded(rows.size(), -1);
        },
        e -> {
          if (run == loads) {
            status.setText(" ");
            filter.failed(e);
          }
        });
  }

  private void exportCsv() {
    JFileChooser fc = new JFileChooser();
    fc.setSelectedFile(new java.io.File("activity.csv"));
    if (fc.showSaveDialog(panel) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    try (Writer w =
        Files.newBufferedWriter(fc.getSelectedFile().toPath(), StandardCharsets.UTF_8)) {
      w.write("occurred_at,actor,source,host,entity_type,entity_id,action,text,changes\n");
      for (HistoryEvent e : model.rows) {
        w.write(
            String.join(
                    ",",
                    csv(e.occurredAt().toString()),
                    csv(e.actorName()),
                    csv(e.source()),
                    csv(e.host()),
                    csv(e.entityType()),
                    csv(e.entityId().toString()),
                    csv(e.action()),
                    csv(HistoryText.sentence(e)),
                    csv(e.changesJson()))
                + "\n");
      }
      status.setText("Saved " + fc.getSelectedFile());
    } catch (IOException ex) {
      ErrorDialog.show(panel, ex);
    }
  }

  static String csv(String s) {
    if (s == null) {
      return "";
    }
    return s.contains(",") || s.contains("\"") || s.contains("\n")
        ? "\"" + s.replace("\"", "\"\"") + "\""
        : s;
  }

  /** Events table. */
  static final class Model extends AbstractTableModel {
    private static final String[] COLS = {"When", "Who", "Type", "What", "Where"};
    List<HistoryEvent> rows = new ArrayList<>();

    void set(List<HistoryEvent> r) {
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
      HistoryEvent e = rows.get(r);
      return switch (c) {
        case 0 -> time().format(e.occurredAt());
        case 1 -> e.actorName() == null ? "system" : e.actorName();
        case 2 -> dev.homelabinv.core.i18n.Labels.of("entity_type", e.entityType());
        case 3 -> HistoryText.sentence(e);
        default ->
            (e.source() == null ? "" : e.source()) + (e.host() == null ? "" : " on " + e.host());
      };
    }
  }
}
