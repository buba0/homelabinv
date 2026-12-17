package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.CsvService;
import dev.homelabinv.core.util.Csv;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Picker;
import dev.homelabinv.desktop.components.Pickers;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.CardLayout;
import java.awt.Window;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import net.miginfocom.swing.MigLayout;

/**
 * CSV import wizard (SPEC 13.5): pick a file → map columns (auto-matched, editable) → dry-run
 * report → Import. SPEC-MENUS 9.1: categories in the file that don't exist are listed under the
 * columns, each with a category picker (editors can create one there).
 */
public final class CsvImportDialog extends JDialog {
  private final AppContext ctx;
  private final CardLayout cards = new CardLayout();
  private final JPanel body = new JPanel(cards);
  private String text;
  private final Map<String, JComboBox<String>> combos = new LinkedHashMap<>();
  private final JPanel mapPanel = new JPanel(new MigLayout("wrap 2", "[right][grow,fill,260]"));

  /** SPEC-MENUS 9.1: the file's unknown categories (lower case) → the picker choosing for it. */
  private final Map<String, Picker<Category>> catPickers = new LinkedHashMap<>();

  private final Map<String, String> catValues = new LinkedHashMap<>();
  private final JPanel catPanel =
      new JPanel(new MigLayout("insets 0, wrap 3", "[right][grow,fill][]"));
  private final List<Category> allCats = new ArrayList<>();
  private final List<Category> shownCats = new ArrayList<>();
  private final JTextArea report = new JTextArea(18, 70);
  private final JCheckBox createMissing =
      new JCheckBox("Create missing categories, vendors, manufacturers and tags");
  private final JButton importBtn = new JButton("Import");

  /** LABEL-REASSIGN 6.7: when the file has no exported_at column, the date it was exported. */
  private final javax.swing.JTextField exportedOn = new javax.swing.JTextField(10);

  private final JLabel exportedOnLabel =
      new JLabel("Exported on (YYYY-MM-DD, optional; checks for labels moved since)");

  /** LABEL-REASSIGN 6.7: rows whose code changed owner after the export update the owner now. */
  private final JCheckBox matchCurrent = new JCheckBox("Match the current owner");

  private boolean imported;

  private CsvImportDialog(Window owner, AppContext ctx) {
    super(owner, "Import CSV", ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    setName("csvImportDialog");
    catPanel.setName("csvCategories");
    JPanel pick = new JPanel(new MigLayout("insets 16, wrap 1", "[grow,fill]"));
    JButton choose = new JButton("Choose a CSV file…");
    choose.setName("chooseCsv");
    pick.add(
        new JLabel(
            "<html>Columns: "
                + String.join(", ", CsvService.COLUMNS)
                + ", custom.&lt;key&gt;…<br>"
                + "Empty asset_tag = create; filled = update only the cells that differ. UTF-8, comma or semicolon.</html>"));
    pick.add(choose, "growx 0");
    choose.addActionListener(e -> choose());
    JPanel map = new JPanel(new MigLayout("insets 10, wrap 1", "[grow,fill]", "[][grow,fill][]"));
    map.add(new JLabel("Map the file's columns (blank = ignore):"));
    map.add(new JScrollPane(mapPanel));
    JButton dry = new JButton("Dry run");
    dry.setName("dryRun");
    dry.addActionListener(e -> run(true));
    exportedOn.setName("csvExportedOn");
    exportedOn.setToolTipText(
        "The file has no exported_at column. Enter the day it was exported to flag rows whose"
            + " label code moved to another item since; leave empty to skip the check.");
    map.add(exportedOnLabel, "split 2");
    map.add(exportedOn, "growx 0");
    map.add(createMissing, "split 2");
    map.add(dry, "growx 0");
    JPanel rep = new JPanel(new MigLayout("insets 10, wrap 1", "[grow,fill]", "[grow,fill][]"));
    report.setEditable(false);
    report.setName("csvReport");
    report.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, 12));
    rep.add(new JScrollPane(report));
    JButton back = new JButton("Back");
    back.addActionListener(e -> cards.show(body, "map"));
    importBtn.setName("doImport");
    importBtn.addActionListener(e -> run(false));
    JButton close = new JButton("Close");
    close.addActionListener(e -> dispose());
    matchCurrent.setName("csvMatchCurrentOwner");
    matchCurrent.setToolTipText(
        "Rows whose code changed owner after the file was exported update the item that has"
            + " the code now. Run the dry run again to check.");
    matchCurrent.setVisible(false);
    matchCurrent.addActionListener(e -> run(true));
    rep.add(matchCurrent);
    rep.add(back, "split 3, growx 0");
    rep.add(importBtn, "growx 0");
    rep.add(close, "growx 0, gapleft push");
    body.add(pick, "pick");
    body.add(map, "map");
    body.add(rep, "report");
    setContentPane(body);
    setSize(820, 560);
    setLocationRelativeTo(owner);
  }

  void choose() {
    JFileChooser fc = new JFileChooser();
    fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("CSV", "csv", "txt"));
    if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    File f = fc.getSelectedFile();
    try {
      load(Files.readString(f.toPath(), StandardCharsets.UTF_8));
    } catch (Exception e) {
      ErrorDialog.show(this, e);
    }
  }

  void load(String csv) {
    text = csv;
    List<List<String>> rows = Csv.parse(csv, Csv.detect(csv));
    if (rows.isEmpty()) {
      return;
    }
    List<String> header = rows.get(0);
    boolean hasExportedAt = header.stream().anyMatch(x -> x.trim().equalsIgnoreCase("exported_at"));
    exportedOn.setVisible(!hasExportedAt);
    exportedOnLabel.setVisible(!hasExportedAt);
    matchCurrent.setSelected(false);
    matchCurrent.setVisible(false);
    Map<String, String> suggested = CsvService.suggestMapping(header);
    List<String> options = new ArrayList<>();
    options.add("");
    options.addAll(CsvService.COLUMNS);
    options.addAll(CsvService.EXTRA_COLUMNS);
    options.addAll(new CsvService(ctx.db()).customKeys());
    allCats.clear();
    allCats.addAll(new CategoryService(ctx.db()).list());
    Set<UUID> hidden = new CategoryService(ctx.db()).hidden();
    shownCats.clear();
    allCats.stream().filter(c -> !hidden.contains(c.id())).forEach(shownCats::add);
    mapPanel.removeAll();
    combos.clear();
    catPickers.clear();
    catValues.clear();
    for (String h : header) {
      JComboBox<String> c = new JComboBox<>(options.toArray(new String[0]));
      c.setEditable(true);
      c.setSelectedItem(suggested.getOrDefault(h, ""));
      c.setName("csvColumn." + h);
      c.addActionListener(e -> refreshCategories());
      combos.put(h, c);
      mapPanel.add(new JLabel(h));
      mapPanel.add(c);
    }
    mapPanel.add(catPanel, "span 2, growx, gaptop 12");
    refreshCategories();
    cards.show(body, "map");
    mapPanel.revalidate();
  }

  Map<String, String> mapping() {
    Map<String, String> mapping = new LinkedHashMap<>();
    combos.forEach(
        (h, c) ->
            mapping.put(
                h, c.getSelectedItem() == null ? "" : c.getSelectedItem().toString().trim()));
    return mapping;
  }

  /**
   * SPEC-MENUS 9.1: one row per category value in the file that names no category: a picker (hidden
   * categories left out) to import it as, with "Create category …" for editors. Blank keeps the
   * value (then "Create missing…" decides). Rows already filled in keep their choice.
   */
  void refreshCategories() {
    if (text == null) {
      return;
    }
    List<String> unknown = new CsvService(ctx.db()).unknownCategories(text, mapping());
    Map<String, Picker<Category>> keep = new LinkedHashMap<>(catPickers);
    catPickers.clear();
    catValues.clear();
    catPanel.removeAll();
    if (!unknown.isEmpty()) {
      catPanel.add(
          new JLabel(
              "<html>Categories in the file that don't exist yet: pick one to use instead,"
                  + " or leave blank.</html>"),
          "span 3, growx");
    }
    boolean canCreate = ctx.can(Action.EDIT_CATEGORIES);
    int i = 0;
    for (String v : unknown) {
      String key = v.toLowerCase(Locale.ROOT);
      String name = "csvCat" + i++;
      Picker<Category> p = keep.get(key);
      if (p == null) {
        p =
            Pickers.categoryCreating(
                ctx, name, shownCats, allCats, made -> allCats.add(made.category()));
      }
      catPickers.put(key, p);
      catValues.put(key, v);
      catPanel.add(new JLabel("\u201c" + v + "\u201d \u2192"));
      catPanel.add(p);
      if (canCreate) {
        Picker<Category> target = p;
        JButton create = new JButton("Create\u2026");
        create.setName(name + "Create");
        create.setToolTipText("Create category \"" + v + "\"\u2026");
        create.addActionListener(e -> target.runCreate(v));
        catPanel.add(create);
      } else {
        catPanel.add(new JLabel());
      }
    }
    catPanel.setVisible(!unknown.isEmpty());
    catPanel.revalidate();
    catPanel.repaint();
  }

  /** The picked replacements, or null when a typed name matches nothing (the picker says why). */
  Map<String, String> categoryMap() {
    Map<String, String> out = new LinkedHashMap<>();
    boolean ok = true;
    for (var e : catPickers.entrySet()) {
      Picker<Category> p = e.getValue();
      if (!p.typedText().isBlank() && !p.resolveTyped()) {
        ok = false;
      } else if (p.value() != null) {
        out.put(catValues.get(e.getKey()), p.value().name());
      }
    }
    return ok ? out : null;
  }

  void run(boolean dry) {
    Map<String, String> mapping = mapping();
    Map<String, String> catMap = categoryMap();
    if (catMap == null) {
      cards.show(body, "map");
      return;
    }
    boolean cm = createMissing.isSelected();
    java.time.Instant since = null;
    String day = exportedOn.isVisible() ? exportedOn.getText().trim() : "";
    if (!day.isEmpty()) {
      try {
        since =
            java.time.LocalDate.parse(day)
                .atStartOfDay(dev.homelabinv.desktop.ui.DisplayZone.zone())
                .toInstant();
      } catch (java.time.format.DateTimeParseException ex) {
        javax.swing.JOptionPane.showMessageDialog(
            this, "Exported on: use YYYY-MM-DD, e.g. 2026-12-01.");
        cards.show(body, "map");
        return;
      }
    }
    CsvService.ImportCheck check = new CsvService.ImportCheck(since, matchCurrent.isSelected());
    report.setText(dry ? "Checking…" : "Importing…");
    cards.show(body, "report");
    importBtn.setEnabled(false);
    Background.run(
        () ->
            new CsvService(ctx.db()).importCsv(ctx.actor(), text, mapping, catMap, cm, dry, check),
        r -> {
          StringBuilder sb = new StringBuilder();
          sb.append(dry ? "Dry run: " : "Imported: ")
              .append(r.created())
              .append(" to create, ")
              .append(r.updated())
              .append(" to update, ")
              .append(r.unchanged())
              .append(" unchanged.\n");
          if (!r.ok()) {
            sb.append("\n").append(r.errors().size()).append(" error(s); nothing was changed:\n");
            r.errors()
                .forEach(
                    e ->
                        sb.append("  line ")
                            .append(e.line())
                            .append(e.column().isEmpty() ? "" : " [" + e.column() + "]")
                            .append(": ")
                            .append(e.message())
                            .append('\n'));
          } else if (!dry) {
            sb.append("\nDone.");
            imported = true;
          }
          if (!r.ownerChanged().isEmpty()) {
            matchCurrent.setText(
                "Match the current owner ("
                    + r.ownerChanged().size()
                    + " row(s) whose code changed owner after the export)");
            matchCurrent.setVisible(true);
          }
          report.setText(sb.toString());
          importBtn.setEnabled(dry && r.ok());
        },
        e -> {
          report.setText(e.getMessage());
          ErrorDialog.show(this, e);
        });
  }

  /** SPEC-MENUS 6.2: rows pasted into the Items table, starting at the column-mapping step. */
  public static boolean openWith(Window owner, AppContext ctx, String pasted) {
    CsvImportDialog d = new CsvImportDialog(owner, ctx);
    d.setTitle("Import " + Math.max(0, pasted.strip().split("\n").length - 1) + " pasted rows");
    d.load(pasted);
    d.setVisible(true);
    return d.imported;
  }

  /** Returns true when an import was committed. */
  public static boolean open(Window owner, AppContext ctx) {
    CsvImportDialog d = new CsvImportDialog(owner, ctx);
    d.setVisible(true);
    return d.imported;
  }
}
