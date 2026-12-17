package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Agent;
import dev.homelabinv.core.domain.LabelJob;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.label.LabelData;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.dialogs.PrinterDialog;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.table.AbstractTableModel;
import net.miginfocom.swing.MigLayout;

/**
 * Labels (SPEC 12.4): templates with a preview, printers (test print, calibrate, edit), agents with
 * online state, the print queue (retry, cancel) and the tag pool (generate, void).
 */
public final class LabelsScreen implements Screen, dev.homelabinv.desktop.filter.HasFilterBar {
  static DateTimeFormatter time() {
    return dev.homelabinv.desktop.ui.DisplayZone.fmt("yyyy-MM-dd HH:mm:ss");
  }

  private final AppContext ctx;
  private final PrintService ps;
  private final JTabbedPane tabs = new JTabbedPane();
  private final Rows<LabelTemplate> templates =
      new Rows<>(
          List.of("Name", "For", "Printer family", "Media", "Size (mm)", "Built-in"),
          t ->
              new Object[] {
                t.name(),
                dev.homelabinv.core.i18n.Labels.of("label_target", t.target()),
                dev.homelabinv.core.i18n.Labels.of("printer_family", t.printerFamily()),
                dev.homelabinv.core.i18n.Labels.of("media", t.media()),
                (t.widthMm() == null ? "auto" : t.widthMm().stripTrailingZeros().toPlainString())
                    + " × "
                    + t.heightMm().stripTrailingZeros().toPlainString(),
                t.builtin() ? "yes" : ""
              });
  private final Rows<Printer> printers =
      new Rows<>(
          List.of("Name", "Driver", "Connection", "Media", "DPI", "Agent", "Default"),
          p ->
              new Object[] {
                p.name(),
                dev.homelabinv.core.i18n.Labels.of("printer_driver", p.driver()),
                p.connection(),
                dev.homelabinv.core.i18n.Labels.of("media", p.media()),
                p.dpi(),
                p.viaAgent() ? p.agentName() : "(direct)",
                p.isDefault() ? "yes" : ""
              });
  private final Rows<Agent> agents =
      new Rows<>(
          List.of("Name", "OS", "Version", "Last seen", "State", "Scheduler", "Update"),
          a ->
              new Object[] {
                a.name(),
                a.os(),
                a.version(),
                a.lastSeenAt() == null ? "never" : time().format(a.lastSeenAt()),
                a.online(Instant.now()) ? "online" : "OFFLINE",
                a.holdsScheduler() ? "holder" : "",
                updateText(a)
              });

  /** SPEC-UPDATE 5.4 Agents tab: up to date, update available, waiting…, restarting, failed. */
  static String updateText(Agent a) {
    String s = a.updateState();
    String t =
        s == null
            ? "Up to date"
            : s.startsWith("failed:")
                ? "Update failed: " + s.substring("failed:".length())
                : dev.homelabinv.core.i18n.Labels.of("update_state", s);
    return a.updateRequested() ? t + " (update requested)" : t;
  }

  private final Rows<LabelJob> jobs =
      new Rows<>(
          List.of("Created", "Printer", "Template", "Status", "Agent", "Error"),
          j ->
              new Object[] {
                time().format(j.createdAt()),
                j.printerName(),
                j.templateName(),
                dev.homelabinv.core.i18n.Labels.of("job_status", j.status()),
                j.claimedBy() == null ? "" : j.claimedBy(),
                j.error() == null ? "" : j.error()
              });
  private final JLabel templatePreview = new JLabel();
  private final Timer queueTimer;

  public LabelsScreen(AppContext ctx) {
    this.ctx = ctx;
    this.ps = new PrintService(ctx.db());
    tabs.setName("labelsTabs");
    jobFilter =
        new dev.homelabinv.desktop.filter.ListFilter(
            ctx, "labelJobs", "state:failed printer:\"Zebra\" created:today", this::loadQueue);
    tabs.addTab("Templates", templatesTab());
    tabs.addTab("Printers", printersTab());
    tabs.addTab("Agents", agentsTab());
    tabs.addTab("Queue", queueTab());
    tabs.addTab("Tag pool", poolTab());
    queueTimer = new Timer(5000, e -> loadQueue());
    tabs.addChangeListener(
        e -> {
          if (tabs.getSelectedIndex() == 3) {
            queueTimer.start();
          } else {
            queueTimer.stop();
          }
        });
  }

  /** A read-only table model from a row function. */
  static final class Rows<T> extends AbstractTableModel {
    final List<String> cols;
    final Function<T, Object[]> f;
    List<T> rows = new ArrayList<>();

    Rows(List<String> cols, Function<T, Object[]> f) {
      this.cols = cols;
      this.f = f;
    }

    void set(List<T> r) {
      rows = r;
      fireTableDataChanged();
    }

    T at(JTable t) {
      int r = t.getSelectedRow();
      return r < 0 ? null : rows.get(t.convertRowIndexToModel(r));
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
      return f.apply(rows.get(r))[c];
    }
  }

  private static JTable table(Rows<?> m, String name) {
    JTable t = new dev.homelabinv.desktop.components.HTable(m);
    t.setName(name);
    t.setAutoCreateRowSorter(true);
    t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    return t;
  }

  private JComponent tableTab(Rows<?> m, String name) {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[grow,fill]"));
    p.add(new JScrollPane(table(m, name)));
    return p;
  }

  /** Agents with the admin's "Update now" (SPEC-UPDATE 5.4). */
  private JComponent agentsTab() {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[grow,fill][]"));
    JTable t = table(agents, "agentsTable");
    p.add(new JScrollPane(t));
    JButton now = new JButton("Update now");
    now.setName("agentUpdateNow");
    now.setEnabled(ctx.can(dev.homelabinv.core.domain.Action.MANAGE_AGENTS));
    now.setToolTipText(
        "The agent installs the newest release within a minute, outside its window too");
    now.addActionListener(
        e -> {
          Agent a = agents.at(t);
          if (a == null) {
            return;
          }
          Background.run(
              () -> {
                dev.homelabinv.core.service.Permissions.require(
                    ctx.actor(), dev.homelabinv.core.domain.Action.MANAGE_AGENTS);
                ctx.db()
                    .jdbi()
                    .useExtension(
                        dev.homelabinv.core.repo.AgentDao.class,
                        d -> d.setUpdateRequested(a.name(), true));
                return true;
              },
              x -> refresh(),
              ex -> ErrorDialog.show(p, ex));
        });
    p.add(now, "growx 0");
    return p;
  }

  private Window window() {
    return SwingUtilities.getWindowAncestor(tabs);
  }

  private JComponent templatesTab() {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[grow,fill][]"));
    JTable t = table(templates, "templatesTable");
    t.getSelectionModel()
        .addListSelectionListener(
            e -> {
              LabelTemplate lt = templates.at(t);
              if (lt != null && !e.getValueIsAdjusting()) {
                showPreview(lt);
              }
            });
    p.add(new JScrollPane(t));
    p.add(templatePreview, Ui.h(150) + ", center");
    return p;
  }

  private void showPreview(LabelTemplate lt) {
    Printer p =
        printers.rows.stream()
            .filter(x -> x.family().equals(lt.printerFamily()))
            .findFirst()
            .orElse(null);
    if (p == null) {
      templatePreview.setText("No printer of family " + lt.printerFamily());
      return;
    }
    Map<String, Object> sample =
        "location".equals(lt.target())
            ? Map.of("code", "HOME-LAB-RACKA", "qr", "HOME-LAB-RACKA", "name", "Rack A")
            : "connection".equals(lt.target())
                ? Map.of("label_text", "pve02 eno1 ↔ sw1 p12")
                : sampleItem();
    Background.run(
        () ->
            PrintService.renderEach(
                    p,
                    List.of(lt),
                    List.of(new PrintService.Target("item", null, "", null, sample)),
                    1)
                .previews()
                .get(0),
        img -> {
          templatePreview.setText(null);
          templatePreview.setIcon(
              new ImageIcon(dev.homelabinv.desktop.dialogs.PrintDialog.scaled(img, 600, 140)));
        },
        e -> templatePreview.setText(e.getMessage()));
  }

  static Map<String, Object> sampleItem() {
    Map<String, Object> d = new HashMap<>(LabelData.blank("HL-000123"));
    d.put("name", "Dell R730 #2");
    d.put("serial_number", "CN0X1234");
    d.put("hostname", "pve02");
    d.put("primary_ip", "192.168.1.12");
    d.put("model", "PowerEdge R730");
    d.put("location", Map.of("code", "HOME-LAB-RACKA", "name", "Rack A"));
    d.put("custom", Map.of("capacity_bytes", 8_001_563_222_016L, "zfs_pool", "tank"));
    return d;
  }

  private JComponent printersTab() {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[grow,fill][]"));
    JTable t = table(printers, "printersTable");
    p.add(new JScrollPane(t));
    JButton test = new JButton("Test print");
    test.setName("testPrint");
    test.setEnabled(ctx.can(Action.PRINT_LABELS));
    test.addActionListener(
        e -> {
          Printer pr = printers.at(t);
          if (pr != null) {
            Background.run(
                () -> ps.test(ctx.actor(), pr), o -> outcome(pr, o), ex -> ErrorDialog.show(p, ex));
          }
        });
    JButton cal = new JButton("Calibrate (~JC)");
    cal.addActionListener(
        e -> {
          Printer pr = printers.at(t);
          if (pr != null) {
            Background.run(
                () -> ps.calibrate(ctx.actor(), pr),
                o -> outcome(pr, o),
                ex -> ErrorDialog.show(p, ex));
          }
        });
    JButton edit = new JButton("Edit…");
    edit.setEnabled(ctx.can(Action.MANAGE_PRINTERS));
    edit.addActionListener(
        e -> {
          Printer pr = printers.at(t);
          if (pr != null && PrinterDialog.edit(window(), ctx, pr)) {
            refresh();
          }
        });
    JButton add = new JButton("Add printer…");
    add.setEnabled(ctx.can(Action.MANAGE_PRINTERS));
    add.addActionListener(
        e -> {
          if (PrinterDialog.edit(window(), ctx, null)) {
            refresh();
          }
        });
    p.add(test, "split 4, growx 0");
    p.add(cal, "growx 0");
    p.add(edit, "growx 0");
    p.add(add, "growx 0");
    return p;
  }

  private void outcome(Printer p, PrintService.Outcome o) {
    String msg =
        switch (o.mode()) {
          case "sent" -> "Sent to " + p.name() + ".";
          case "pdf" -> "PDF saved: " + o.pdf();
          default ->
              "Queued for agent "
                  + p.agentName()
                  + "."
                  + (o.warning() == null ? "" : "\n" + o.warning());
        };
    JOptionPane.showMessageDialog(tabs, msg);
    loadQueue();
  }

  private JComponent queueTab() {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow,fill][]"));
    JTable t = table(jobs, "jobsTable");
    jobFilter.table((dev.homelabinv.desktop.components.HTable) t);
    p.add(jobFilter.bar(), "growx");
    p.add(new JScrollPane(t));
    JButton retry = new JButton("Retry");
    retry.setName("retryJob");
    retry.addActionListener(
        e -> {
          LabelJob j = jobs.at(t);
          if (j != null) {
            Background.run(
                () -> {
                  ps.retry(ctx.actor(), j.id());
                  return true;
                },
                ok -> loadQueue(),
                ex -> ErrorDialog.show(p, ex));
          }
        });
    JButton cancel = new JButton("Cancel job");
    cancel.addActionListener(
        e -> {
          LabelJob j = jobs.at(t);
          if (j != null) {
            Background.run(
                () -> {
                  ps.cancel(ctx.actor(), j.id());
                  return true;
                },
                ok -> loadQueue(),
                ex -> ErrorDialog.show(p, ex));
          }
        });
    retry.setEnabled(ctx.can(Action.PRINT_LABELS));
    cancel.setEnabled(ctx.can(Action.PRINT_LABELS));
    // SPEC-MENUS 7.6: Retry, Cancel, Copy Error
    dev.homelabinv.desktop.components.Popups.install(
        t,
        () -> {
          LabelJob j = jobs.at(t);
          if (j == null) {
            return null;
          }
          javax.swing.JPopupMenu pm = new javax.swing.JPopupMenu();
          pm.setName("jobPopup");
          boolean can = ctx.can(Action.PRINT_LABELS);
          pm.add(dev.homelabinv.desktop.components.Popups.item("Retry", can, retry::doClick));
          pm.add(dev.homelabinv.desktop.components.Popups.item("Cancel", can, cancel::doClick));
          pm.add(
              dev.homelabinv.desktop.components.Popups.item(
                  "Copy Error",
                  j.error() != null && !j.error().isBlank(),
                  () -> dev.homelabinv.desktop.components.Popups.copy(j.error())));
          return pm;
        });
    p.add(retry, "split 2, growx 0");
    p.add(cancel, "growx 0");
    return p;
  }

  /**
   * PENDING-LABELS 4.1 / SPEC 12.4: the old "Tag pool" tab is a link to the Pending Labels screen,
   * where batches are made, printed and filled.
   */
  private JComponent poolTab() {
    JPanel p = new JPanel(new MigLayout("insets 16, wrap 1", "[grow,fill]"));
    p.add(
        new JLabel(
            "<html>Pre-printed labels and their batches live in <b>Pending Labels</b> now:"
                + " print new labels, fill them, see what was filled or thrown away.</html>"));
    JButton go = new JButton("Open Pending Labels");
    go.setName("openPendingLabels");
    go.addActionListener(
        e -> {
          if (window() instanceof dev.homelabinv.desktop.frame.MainFrame f) {
            f.nav().go("pendingLabels", null);
          }
        });
    p.add(go, "growx 0");
    return p;
  }

  // FILTERS.md 7.1: the print queue's filter bar (printer, state, created, user, template)
  private final dev.homelabinv.desktop.filter.ListFilter jobFilter;
  private int queueLoads;

  private void loadQueue() {
    int run = ++queueLoads;
    dev.homelabinv.core.filter.FilterSpec spec = jobFilter.spec();
    String sort = jobFilter.sort();
    Background.run(
        () -> {
          List<LabelJob> all = ps.jobs(null, 200);
          java.util.Map<Object, LabelJob> byId = new java.util.HashMap<>();
          all.forEach(j -> byId.put(j.id(), j));
          List<LabelJob> out = new java.util.ArrayList<>();
          for (Object k :
              dev.homelabinv.desktop.filter.ListFilter.keys(ctx, "labelJobs", spec, sort, 10_000)) {
            LabelJob j = byId.get(k);
            if (j != null) {
              out.add(j);
            }
          }
          return java.util.Map.entry(out, all.size());
        },
        r -> {
          if (run != queueLoads) {
            return;
          }
          jobs.set(r.getKey());
          jobFilter.loaded(r.getKey().size(), r.getValue());
        },
        e -> {
          if (run == queueLoads) {
            jobFilter.failed(e);
          }
        });
  }

  /** The print queue's filter bar (tests). */
  public dev.homelabinv.desktop.filter.FilterBar jobFilterBar() {
    return jobFilter.bar();
  }

  /** View → Filter works on the print queue while its tab is in front. */
  @Override
  public dev.homelabinv.desktop.filter.FilterBar filterBar() {
    return tabs.getSelectedIndex() == 3 ? jobFilter.bar() : null;
  }

  @Override
  public String id() {
    return "labels";
  }

  @Override
  public String title() {
    return "Labels";
  }

  @Override
  public JComponent component() {
    return tabs;
  }

  @Override
  public void open(Object arg) {
    if (arg instanceof dev.homelabinv.core.filter.ViewService.View v
        && "labelJobs".equals(v.screen())) {
      tabs.setSelectedIndex(3);
    }
    jobFilter.open(arg);
    refresh();
  }

  @Override
  public void refresh() {
    Background.run(
        () -> new Object[] {ps.templates(), ps.printers(), ps.agents()},
        r -> {
          @SuppressWarnings("unchecked")
          List<LabelTemplate> lt = (List<LabelTemplate>) r[0];
          @SuppressWarnings("unchecked")
          List<Printer> pr = (List<Printer>) r[1];
          @SuppressWarnings("unchecked")
          List<Agent> ag = (List<Agent>) r[2];
          templates.set(lt);
          printers.set(pr);
          agents.set(ag);
          loadQueue();
        },
        e -> ErrorDialog.show(tabs, e));
  }
}
