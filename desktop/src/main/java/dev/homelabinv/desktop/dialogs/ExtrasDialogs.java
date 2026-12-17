package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.notify.WebhookService;
import dev.homelabinv.core.notify.WebhookService.Webhook;
import dev.homelabinv.core.service.CsvService;
import dev.homelabinv.core.service.SmartImport;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Rows;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Component;
import java.awt.Window;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import net.miginfocom.swing.MigLayout;

/** Phase 9 dialogs: webhooks admin (SPEC 13.2), SMART import (13.3), CSV export (13.5). */
public final class ExtrasDialogs {
  private ExtrasDialogs() {}

  // ---------- CSV export ----------

  /** Saves the given items as CSV (the same columns the import reads). */
  public static void exportCsv(Component parent, AppContext ctx, List<Item> items) {
    JFileChooser fc = new JFileChooser();
    fc.setSelectedFile(new File("items.csv"));
    // LABEL-REASSIGN 6.7: optional columns
    JCheckBox prev = new JCheckBox("Previous codes");
    prev.setName("csvPreviousCodes");
    prev.setToolTipText("Adds previous_codes: the codes each item had before its current one.");
    JCheckBox when = new JCheckBox("Export time", true);
    when.setName("csvExportedAt");
    when.setToolTipText(
        "Adds exported_at, so importing this file later can spot labels that moved since.");
    JPanel extra = new JPanel(new MigLayout("insets 4, wrap 1"));
    extra.add(new JLabel("Extra columns"));
    extra.add(prev);
    extra.add(when);
    fc.setAccessory(extra);
    if (fc.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    File f = fc.getSelectedFile();
    CsvService.ExportOptions opts =
        new CsvService.ExportOptions(prev.isSelected(), when.isSelected());
    Background.run(
        () -> {
          Files.writeString(
              f.toPath(),
              new CsvService(ctx.db()).exportItems(ctx.actor(), items, opts),
              StandardCharsets.UTF_8);
          return f;
        },
        x -> {},
        e -> ErrorDialog.show(parent, e));
  }

  /**
   * FILTERS 7.2: File → Export CSV… on Items: exactly the filtered rows, in the list's sort (F-12),
   * either with the visible columns as shown or with all fields in the import columns.
   */
  public static void exportList(
      Component parent,
      AppContext ctx,
      dev.homelabinv.core.filter.FilterSpec spec,
      dev.homelabinv.core.search.ItemSearchDao.Sort sort,
      List<dev.homelabinv.desktop.components.ItemColumns.Col> columns,
      int count) {
    JFileChooser fc = new JFileChooser();
    fc.setSelectedFile(new File("items.csv"));
    javax.swing.JRadioButton shown = new javax.swing.JRadioButton("Columns as shown", true);
    shown.setName("csvAsShown");
    shown.setToolTipText("The columns the list shows, in its order.");
    javax.swing.JRadioButton all = new javax.swing.JRadioButton("All fields (for import)");
    all.setName("csvAllFields");
    all.setToolTipText("Every field, in the columns Import CSV reads.");
    javax.swing.ButtonGroup g = new javax.swing.ButtonGroup();
    g.add(shown);
    g.add(all);
    JCheckBox prev = new JCheckBox("Previous codes");
    prev.setName("csvPreviousCodes");
    JCheckBox when = new JCheckBox("Export time", true);
    when.setName("csvExportedAt");
    Runnable sync =
        () -> {
          prev.setEnabled(all.isSelected());
          when.setEnabled(all.isSelected());
        };
    shown.addActionListener(e -> sync.run());
    all.addActionListener(e -> sync.run());
    sync.run();
    JPanel extra = new JPanel(new MigLayout("insets 4, wrap 1"));
    extra.add(new JLabel(count >= 0 ? count + (count == 1 ? " item" : " items") : "Items"));
    extra.add(shown);
    extra.add(all);
    extra.add(prev, "gapleft 16");
    extra.add(when, "gapleft 16");
    fc.setAccessory(extra);
    if (fc.showSaveDialog(parent) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    File f = fc.getSelectedFile();
    boolean asShown = shown.isSelected();
    CsvService.ExportOptions opts =
        new CsvService.ExportOptions(prev.isSelected(), when.isSelected());
    Background.run(
        () -> {
          String csv =
              asShown
                  ? listCsv(ctx, spec, sort, columns)
                  : new CsvService(ctx.db()).export(ctx.actor(), spec, sort, opts);
          Files.writeString(f.toPath(), csv, StandardCharsets.UTF_8);
          return f;
        },
        x -> {},
        e -> ErrorDialog.show(parent, e));
  }

  /**
   * The Items list as CSV: every row of {@code spec} in {@code sort}, the given columns with their
   * titles and the values as the table shows them (readable status, no photo marker column).
   */
  public static String listCsv(
      AppContext ctx,
      dev.homelabinv.core.filter.FilterSpec spec,
      dev.homelabinv.core.search.ItemSearchDao.Sort sort,
      List<dev.homelabinv.desktop.components.ItemColumns.Col> columns) {
    List<dev.homelabinv.desktop.components.ItemColumns.Col> cols =
        columns.stream().filter(c -> !c.key().equals("photo")).toList();
    List<String> headers =
        cols.stream().map(c -> c.title().isBlank() ? c.key() : c.title()).toList();
    List<List<String>> rows = new ArrayList<>();
    for (var r : new dev.homelabinv.core.search.SearchService(ctx.db()).all(spec, sort)) {
      List<String> cells = new ArrayList<>();
      for (var c : cols) {
        Object v = c.value().apply(r);
        cells.add(
            v == null
                ? ""
                : v instanceof dev.homelabinv.core.domain.Status st
                    ? dev.homelabinv.core.i18n.Labels.of(st)
                    : v.toString());
      }
      rows.add(cells);
    }
    return new CsvService(ctx.db()).exportTable(ctx.actor(), headers, rows);
  }

  // ---------- SMART import ----------

  /** Picks smartctl JSON files and imports them; shows one line per file. */
  public static void smartImport(Window owner, AppContext ctx) {
    JFileChooser fc = new JFileChooser();
    fc.setMultiSelectionEnabled(true);
    fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("smartctl JSON", "json"));
    if (fc.showOpenDialog(owner) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    File[] files = fc.getSelectedFiles();
    Background.run(
        () -> {
          Map<String, String> m = new LinkedHashMap<>();
          for (File f : files) {
            m.put(f.getName(), Files.readString(f.toPath(), StandardCharsets.UTF_8));
          }
          return new SmartImport(ctx.db()).importFiles(ctx.actor(), m);
        },
        results -> {
          StringBuilder sb = new StringBuilder();
          for (SmartImport.Result r : results) {
            sb.append(r.file())
                .append(": ")
                .append(r.item() == null ? "" : r.item().assetTag() + " ")
                .append(r.status() == null ? "" : r.status() + " ")
                .append(r.message())
                .append('\n');
          }
          JTextArea a = new JTextArea(sb.toString(), 12, 70);
          a.setEditable(false);
          JOptionPane.showMessageDialog(
              owner, new JScrollPane(a), "SMART import", JOptionPane.INFORMATION_MESSAGE);
        },
        e -> ErrorDialog.show(owner, e));
  }

  // ---------- webhooks ----------

  /** Admin → Webhooks…: list, add, edit, delete. */
  public static void webhooks(Window owner, AppContext ctx) {
    WebhookService ws = new WebhookService(ctx.db());
    JDialog d = new JDialog(owner, "Webhooks", JDialog.ModalityType.APPLICATION_MODAL);
    Rows<Webhook> rows =
        new Rows<>(
            List.of("URL", "Events", "Active", "Last status", "Last called"),
            w ->
                new Object[] {
                  w.url(),
                  w.events().isEmpty() ? "all" : String.join(", ", w.events()),
                  w.active() ? "yes" : "no",
                  w.lastStatus() == null ? "" : w.lastStatus(),
                  w.lastCalledAt() == null ? "" : w.lastCalledAt().toString()
                });
    JTable table = rows.table("webhooksTable", false);
    Runnable reload = () -> Background.run(ws::list, rows::set, e -> ErrorDialog.show(d, e));
    JButton add = new JButton("Add…");
    JButton edit = new JButton("Edit…");
    JButton del = new JButton("Delete");
    add.addActionListener(e -> edit(d, ctx, ws, null, reload));
    edit.addActionListener(
        e -> {
          Webhook w = rows.at(table);
          if (w != null) {
            edit(d, ctx, ws, w, reload);
          }
        });
    del.addActionListener(
        e -> {
          Webhook w = rows.at(table);
          if (w != null
              && JOptionPane.showConfirmDialog(
                      d, "Delete " + w.url() + "?", "Delete webhook", JOptionPane.OK_CANCEL_OPTION)
                  == JOptionPane.OK_OPTION) {
            Background.run(
                () -> {
                  ws.delete(ctx.actor(), w.id());
                  return true;
                },
                x -> reload.run(),
                ex -> ErrorDialog.show(d, ex));
          }
        });
    JPanel p = new JPanel(new MigLayout("insets 10, wrap 1", "[grow,fill]", "[][grow,fill][]"));
    p.add(
        new JLabel(
            "<html>POSTs JSON for item events, signed with HMAC-SHA256 of the body in"
                + " <code>X-HomelabInv-Signature</code>. Sent by the agent every 30 s.</html>"));
    p.add(new JScrollPane(table));
    p.add(add, "split 3, growx 0");
    p.add(edit, "growx 0");
    p.add(del, "growx 0");
    d.setContentPane(p);
    d.setSize(760, 380);
    d.setLocationRelativeTo(owner);
    reload.run();
    d.setVisible(true);
  }

  private static void edit(
      Window owner, AppContext ctx, WebhookService ws, Webhook w, Runnable reload) {
    JTextField url = new JTextField(w == null ? "https://" : w.url(), 40);
    JTextField secret =
        new JTextField(w == null ? UUID.randomUUID().toString().replace("-", "") : w.secret(), 40);
    JCheckBox active = new JCheckBox("Active", w == null || w.active());
    List<JCheckBox> boxes = new ArrayList<>();
    JPanel p = new JPanel(new MigLayout("wrap 2", "[right][grow,fill]"));
    p.add(new JLabel("URL"));
    p.add(url);
    p.add(new JLabel("Secret"));
    p.add(secret);
    p.add(new JLabel("Events (none = all)"), "top");
    JPanel ev = new JPanel(new MigLayout("insets 0, wrap 2"));
    for (String e : WebhookService.EVENTS) {
      JCheckBox b = new JCheckBox(e, w != null && w.events().contains(e));
      boxes.add(b);
      ev.add(b);
    }
    p.add(ev);
    p.add(new JLabel(""));
    p.add(active);
    if (JOptionPane.showConfirmDialog(
            owner, p, w == null ? "Add webhook" : "Edit webhook", JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) {
      return;
    }
    List<String> events =
        boxes.stream().filter(JCheckBox::isSelected).map(JCheckBox::getText).toList();
    Background.run(
        () ->
            ws.save(
                ctx.actor(),
                w == null ? null : w.id(),
                url.getText().trim(),
                secret.getText().trim(),
                events,
                active.isSelected()),
        x -> reload.run(),
        e -> ErrorDialog.show(owner, e));
  }
}
