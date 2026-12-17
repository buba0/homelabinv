package dev.homelabinv.desktop.labels;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.BatchRequest;
import dev.homelabinv.core.service.LabelPoolService.Reserved;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Picker;
import dev.homelabinv.desktop.components.Pickers;
import dev.homelabinv.desktop.ui.Buttons;
import dev.homelabinv.desktop.ui.FieldHelp;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Image;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.Timer;
import net.miginfocom.swing.MigLayout;

/**
 * Print New Labels… (PENDING-LABELS.md 3.2): how many, prefix, printer (or PDF sheet, or None: mark
 * as printed), a blank-label template, copies, an optional draft for every label and a note. Below
 * the fields a real-size preview and the exact numbers it will reserve. Print reserves the batch,
 * then prints it (3.3): the DYMO one label at a time (3.6), anything else in one job.
 */
public final class PrintNewLabelsDialog extends JDialog {
  private static final long serialVersionUID = 1L;

  /** "None (mark as printed)" in the printer combo (3.4). */
  static final String NONE = "None (mark as printed)";

  private final AppContext ctx;
  private final LabelPoolService pool;
  private final JSpinner count = new JSpinner(new SpinnerNumberModel(50, 1, 500, 1));
  private final JComboBox<String> prefix = new JComboBox<>();
  private final JComboBox<Object> printer = new JComboBox<>();
  private final JComboBox<LabelTemplate> template = new JComboBox<>();
  private final JSpinner copies = new JSpinner(new SpinnerNumberModel(1, 1, 3, 1));
  private final JLabel copiesWarning = new JLabel();
  private final JSpinner pdfStart = new JSpinner(new SpinnerNumberModel(1, 1, 200, 1));
  private final JLabel pdfStartLabel = new JLabel("Start at position");
  private final Picker<Category> category;
  private final Picker<Location> location;
  private final JTextField draftNote = new JTextField();
  private final JTextField note = new JTextField();
  private final JLabel preview = new JLabel();
  private final JLabel summary = new JLabel(" ");
  private final JLabel dymoHint = new JLabel();
  private final JButton print = Buttons.primary("Print");
  private final Timer debounce;
  private List<LabelTemplate> allTemplates = List.of();
  private PendingSettings.Values settings;
  private int previewRun;
  private boolean done;

  private PrintNewLabelsDialog(Window owner, AppContext ctx) {
    super(owner, "Print New Labels", ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    this.pool = new LabelPoolService(ctx.db());
    setName("printNewLabels");
    count.setName("plCount");
    prefix.setName("plPrefix");
    printer.setName("plPrinter");
    template.setName("plTemplate");
    copies.setName("plCopies");
    copiesWarning.setName("plCopiesWarning");
    pdfStart.setName("plPdfStart");
    draftNote.setName("plDraftNote");
    note.setName("plNote");
    preview.setName("plPreview");
    summary.setName("plSummary");
    dymoHint.setName("plDymoHint");
    print.setName("plPrint");
    category = Pickers.category(ctx, "plCategory", null);
    location = Pickers.location(ctx, "plLocation");
    copiesWarning.setForeground(Tokens.WARNING.color());
    dymoHint.setForeground(Tokens.MUTED_TEXT.color());
    summary.setFont(summary.getFont().deriveFont(java.awt.Font.BOLD));
    printer.setRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l, v instanceof Printer p ? p.name() : v, i, s, f);
          }
        });
    template.setRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l, v instanceof LabelTemplate t ? t.name() : v, i, s, f);
          }
        });
    count.setToolTipText(
        FieldHelp.tip("How many", "Labels in this batch, 1–500.", "50 for a Zebra roll"));
    prefix.setToolTipText(
        FieldHelp.tip(
            "Prefix",
            "Printed on every label, so it can't change once printed.",
            "HL, or a category's own prefix like CBL"));
    copies.setToolTipText(FieldHelp.tip("Copies per label", "Stickers per code, 1–3.", "1"));
    note.setToolTipText(FieldHelp.tip("Note", "Stored on the batch.", "Order 1234"));
    draftNote.setToolTipText(
        FieldHelp.tip(
            "Draft note", "Copied into every label's draft (2.3).", "Delivery of 10 disks"));

    JPanel p =
        new JPanel(
            new MigLayout(Ui.dialogInsets() + ", wrap 2, hidemode 3", "[right][grow,fill,320:]"));
    p.add(new JLabel("How many"));
    p.add(count, "growx 0, " + Ui.w(90));
    p.add(new JLabel("Prefix"));
    p.add(prefix, "growx 0, " + Ui.w(120));
    p.add(new JLabel("Printer"));
    p.add(printer);
    p.add(new JLabel("Template"));
    p.add(template);
    p.add(pdfStartLabel);
    p.add(pdfStart, "growx 0, " + Ui.w(90));
    p.add(new JLabel("Copies per label"));
    p.add(copies, "growx 0, " + Ui.w(90));
    p.add(copiesWarning, "skip 1");
    p.add(Ui.headingLabel("Draft for every label (optional)"), "span 2, left, gaptop 8");
    p.add(new JLabel("Category"));
    p.add(category);
    p.add(new JLabel("Location"));
    p.add(location);
    p.add(new JLabel("Draft note"));
    p.add(draftNote);
    p.add(new JLabel("Batch note"), "gaptop 8");
    p.add(note, "gaptop 8");
    p.add(preview, "span 2, center, gaptop 8");
    p.add(summary, "span 2, left");
    p.add(dymoHint, "span 2, left");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(e -> dispose());
    p.add(Buttons.bar(getRootPane(), print, cancel), "span 2");
    setContentPane(p);
    debounce = new Timer(300, e -> refreshPreview());
    debounce.setRepeats(false);
    count.addChangeListener(e -> changed());
    copies.addChangeListener(e -> changed());
    prefix.addActionListener(e -> changed());
    printer.addActionListener(
        e -> {
          fillTemplates();
          changed();
        });
    template.addActionListener(e -> changed());
    print.addActionListener(e -> go());
    print.setEnabled(false);
    Background.run(this::load, this::loaded, e -> ErrorDialog.show(this, e));
    pack();
    setLocationRelativeTo(owner);
  }

  /** Opens the dialog; true when a batch was made. */
  public static boolean open(Window owner, AppContext ctx) {
    PrintNewLabelsDialog d = new PrintNewLabelsDialog(owner, ctx);
    d.setVisible(true);
    return d.done;
  }

  private Object[] load() {
    PrintService ps = new PrintService(ctx.db());
    List<Printer> printers = ps.printers();
    List<LabelTemplate> templates = ps.templates();
    Set<String> prefixes = new LinkedHashSet<>();
    prefixes.add(
        ctx.db().jdbi().withHandle(h -> SettingsService.getString(h, "tag.prefix", "INV")));
    for (Category c : new CategoryService(ctx.db()).list()) {
      if (c.tagPrefix() != null && !c.tagPrefix().isBlank()) {
        prefixes.add(c.tagPrefix());
      }
    }
    return new Object[] {printers, templates, new ArrayList<>(prefixes), PendingSettings.load(ctx)};
  }

  @SuppressWarnings("unchecked")
  private void loaded(Object[] r) {
    List<Printer> printers = (List<Printer>) r[0];
    allTemplates = (List<LabelTemplate>) r[1];
    List<String> prefixes = (List<String>) r[2];
    settings = (PendingSettings.Values) r[3];
    prefixes.forEach(prefix::addItem);
    count.setValue(Math.max(1, Math.min(500, settings.batchSize())));
    DefaultComboBoxModel<Object> m = new DefaultComboBoxModel<>();
    printers.forEach(m::addElement);
    boolean pdfPrinter = printers.stream().anyMatch(x -> "sheet".equals(x.family()));
    if (!pdfPrinter) {
      m.addElement(BatchPrinter.PDF_SHEET);
    }
    m.addElement(NONE);
    printer.setModel(m);
    // the blank-label printer (labels.blank_printer), else the first Zebra, else the first
    Object pick = null;
    String want = settings.blankPrinter();
    if (PendingSettings.NONE.equals(want)) {
      pick = NONE;
    } else if (PendingSettings.PDF.equals(want)) {
      pick =
          printers.stream()
              .filter(x -> "sheet".equals(x.family()))
              .findFirst()
              .map(Object.class::cast)
              .orElse(BatchPrinter.PDF_SHEET);
    } else {
      for (Printer x : printers) {
        if (PendingSettings.samePrinter(want, x)) {
          pick = x;
        }
      }
    }
    if (pick == null) {
      pick =
          printers.stream()
              .filter(x -> "zebra".equals(x.family()))
              .findFirst()
              .map(Object.class::cast)
              .orElse(m.getSize() > 0 ? m.getElementAt(0) : NONE);
    }
    printer.setSelectedItem(pick);
    fillTemplates();
    print.setEnabled(true);
    changed();
    pack();
  }

  private Printer selectedPrinter() {
    return printer.getSelectedItem() instanceof Printer p ? p : null;
  }

  private void fillTemplates() {
    Printer p = selectedPrinter();
    List<LabelTemplate> fit = PendingSettings.blankTemplates(allTemplates, p);
    DefaultComboBoxModel<LabelTemplate> m = new DefaultComboBoxModel<>();
    fit.forEach(m::addElement);
    template.setModel(m);
    java.util.UUID def = settings == null ? null : settings.templateFor(PendingSettings.key(p));
    for (LabelTemplate t : fit) {
      if (t.id().equals(def)) {
        template.setSelectedItem(t);
      }
    }
    if (def == null) {
      fit.stream()
          .filter(t -> "blank_tag".equals(t.target()))
          .findFirst()
          .ifPresent(template::setSelectedItem);
    }
    template.setEnabled(p != null);
    boolean pdf = p != null && "sheet".equals(p.family());
    pdfStart.setVisible(pdf);
    pdfStartLabel.setVisible(pdf);
  }

  private void changed() {
    int n = (Integer) count.getValue();
    int c = (Integer) copies.getValue();
    copiesWarning.setText(
        c > 1
            ? "Each code will exist on "
                + c
                + " stickers. Only use the extra ones as spares for the same device."
            : "");
    copiesWarning.setVisible(c > 1);
    Printer p = selectedPrinter();
    boolean dymo = p != null && "dymo_d1".equals(p.family());
    dymoHint.setText("That's " + n + " labels to cut by hand. The Zebra prints them die-cut.");
    dymoHint.setVisible(dymo && n > 20); // a hint only (3.6)
    summary.setText("Working out the numbers…");
    debounce.restart();
    pack();
  }

  BatchRequest request() {
    Printer p = selectedPrinter();
    LabelTemplate t = template.getSelectedItem() instanceof LabelTemplate x ? x : null;
    LabelDraft d = LabelDraft.empty();
    if (category.value() != null) {
      d = d.with(LabelDraft.CATEGORY, category.value().id());
    }
    if (location.value() != null) {
      d = d.with(LabelDraft.LOCATION, location.value().id());
    }
    if (!draftNote.getText().isBlank()) {
      d = d.with(LabelDraft.NOTE, draftNote.getText().trim());
    }
    return new BatchRequest(
        (Integer) count.getValue(),
        (String) prefix.getSelectedItem(),
        (Integer) copies.getValue(),
        p == null ? null : p.id(),
        t == null ? null : t.id(),
        d.isEmpty() ? null : d,
        note.getText().isBlank() ? null : note.getText().trim(),
        p == null);
  }

  /** The preview of the first label and the exact numbers (a rolled-back reserve, 3.2). */
  private void refreshPreview() {
    int run = ++previewRun;
    BatchRequest req = request();
    Printer p = selectedPrinter();
    LabelTemplate t = template.getSelectedItem() instanceof LabelTemplate x ? x : null;
    Background.run(
        () -> {
          Reserved r = pool.preview(ctx.actor(), req);
          BufferedImage img = null;
          if (p != null && t != null) {
            List<BufferedImage> imgs =
                PrintService.renderEach(
                        p, List.of(t), List.of(PrintService.blankTarget(r.codes().get(0))), 1)
                    .previews();
            img = imgs.isEmpty() ? null : imgs.get(0);
          }
          return new Object[] {r, img, p == null ? 300 : p.dpi()};
        },
        x -> {
          if (run != previewRun) {
            return; // a newer change is on its way
          }
          Reserved r = (Reserved) x[0];
          summary.setText(summaryText(r));
          BufferedImage img = (BufferedImage) x[1];
          preview.setIcon(img == null ? null : new ImageIcon(realSize(img, (Integer) x[2])));
          pack();
        },
        e -> {
          if (run == previewRun) {
            summary.setText(e.getMessage());
          }
        });
  }

  /** "Reserves 50 numbers: HL-000600 to HL-000651 (2 skipped because already in use)". */
  static String summaryText(Reserved r) {
    List<String> c = r.codes();
    String range = c.size() == 1 ? c.get(0) : c.get(0) + " to " + c.get(c.size() - 1);
    return "Reserves "
        + c.size()
        + (c.size() == 1 ? " number: " : " numbers: ")
        + range
        + (r.skipped() == 0 ? "" : " (" + r.skipped() + " skipped because already in use)");
  }

  /** The image at real size on this screen. */
  static Image realSize(BufferedImage img, int dpi) {
    int screen = 96;
    try {
      screen = java.awt.Toolkit.getDefaultToolkit().getScreenResolution();
    } catch (java.awt.HeadlessException e) {
      // keep 96
    }
    double k = (double) screen / Math.max(1, dpi);
    int w = Math.max(1, (int) Math.round(img.getWidth() * k));
    int h = Math.max(1, (int) Math.round(img.getHeight() * k));
    return img.getScaledInstance(w, h, Image.SCALE_SMOOTH);
  }

  private void go() {
    debounce.stop();
    print.setEnabled(false);
    BatchRequest req = request();
    Printer p = selectedPrinter();
    LabelTemplate t = template.getSelectedItem() instanceof LabelTemplate x ? x : null;
    if (p != null && t == null) {
      summary.setText("Pick a template for " + p.name() + ".");
      print.setEnabled(true);
      return;
    }
    int start = (Integer) pdfStart.getValue() - 1;
    Window owner = getOwner();
    Background.run(
        () -> pool.reserve(ctx.actor(), req),
        r -> {
          done = true;
          FillWindow.changed();
          dispose();
          BatchPrinter.print(owner, ctx, p, t, r.codes(), req.copies(), start, FillWindow::changed);
        },
        e -> {
          print.setEnabled(true);
          ErrorDialog.show(this, e);
        });
  }

  /** The summary text shown (tests). */
  public String summary() {
    return summary.getText();
  }
}
