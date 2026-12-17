package dev.homelabinv.desktop.labels;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.Label;
import dev.homelabinv.core.service.LabelPoolService.State;
import dev.homelabinv.core.service.LabelPoolService.VoidReason;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Picker;
import dev.homelabinv.desktop.components.Pickers;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.ui.Buttons;
import dev.homelabinv.desktop.ui.Toast;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import javax.swing.ButtonGroup;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import net.miginfocom.swing.MigLayout;

/**
 * The actions on pending labels (PENDING-LABELS.md 4.2 context menu, 5.4, 7.5, 7.7): Void…, Print
 * Again, Mark as (Not) Printed, Set Draft Fields…, Clear Draft, Export, Undo Fill.
 */
public final class PendingLabelActions {
  private PendingLabelActions() {}

  /** Runs {@code work} off the EDT; then a toast, a refresh and {@code after}. */
  static <T> void run(Window owner, Callable<T> work, String toast, Runnable after) {
    Background.run(
        work,
        x -> {
          if (toast != null) {
            Toast.show(owner, toast);
          }
          FillWindow.changed();
          after.run();
        },
        e -> {
          ErrorDialog.show(owner, e);
          after.run();
        });
  }

  static List<String> codes(List<Label> ls) {
    return ls.stream().map(Label::code).toList();
  }

  static String count(int n) {
    return n + (n == 1 ? " label" : " labels");
  }

  // ---------------------------------------------------------------- mark (not) printed

  static void markPrinted(Window owner, AppContext ctx, List<Label> ls, Runnable after) {
    LabelPoolService pool = new LabelPoolService(ctx.db());
    run(
        owner,
        () -> pool.markPrinted(ctx.actor(), codes(ls)),
        count(ls.size()) + " marked as printed",
        after);
  }

  static void markNotPrinted(Window owner, AppContext ctx, List<Label> ls, Runnable after) {
    LabelPoolService pool = new LabelPoolService(ctx.db());
    run(
        owner,
        () -> pool.markNotPrinted(ctx.actor(), codes(ls)),
        count(ls.size()) + " marked as not printed",
        after);
  }

  // ---------------------------------------------------------------- void (7.7)

  /** Void…: a reason (misprinted, damaged, lost, other with text); drafts stay in the record. */
  public static void voidLabels(Window owner, AppContext ctx, List<Label> ls, Runnable after) {
    JDialog d =
        new JDialog(owner, "Void " + count(ls.size()), JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("voidDialog");
    ButtonGroup g = new ButtonGroup();
    List<JRadioButton> reasons = new ArrayList<>();
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1", "[grow,fill,320:]"));
    p.add(
        new JLabel(
            ls.size() == 1
                ? "Why is " + ls.get(0).code() + " thrown away?"
                : "Why are these " + ls.size() + " labels thrown away?"));
    for (VoidReason r : VoidReason.values()) {
      JRadioButton b = new JRadioButton(LabelText.reason(r.db()), r == VoidReason.MISPRINTED);
      b.setName("void." + r.db());
      g.add(b);
      reasons.add(b);
      p.add(b);
    }
    JTextField note = new JTextField();
    note.setName("voidNote");
    note.putClientProperty("JTextField.placeholderText", "Why (needed for Other)");
    p.add(note);
    long drafts = ls.stream().filter(Label::hasDraft).count();
    if (drafts > 0) {
      JLabel w =
          new JLabel(
              drafts
                  + (drafts == 1 ? " label has a draft" : " labels have drafts")
                  + ". The draft is kept in the label's record.");
      w.setForeground(Tokens.WARNING.color());
      p.add(w);
    }
    p.add(Ui.secondaryLabel("A voided code is never used again. An admin can bring it back."));
    JButton ok = Buttons.danger("Void");
    ok.setName("voidOk");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(e -> d.dispose());
    ok.addActionListener(
        e -> {
          VoidReason reason = VoidReason.values()[0];
          for (int i = 0; i < reasons.size(); i++) {
            if (reasons.get(i).isSelected()) {
              reason = VoidReason.values()[i];
            }
          }
          VoidReason r = reason;
          String n = note.getText();
          d.dispose();
          LabelPoolService pool = new LabelPoolService(ctx.db());
          run(
              owner,
              () -> pool.voidLabels(ctx.actor(), codes(ls), r, n),
              count(ls.size()) + " voided (" + r.db() + ")",
              after);
        });
    p.add(Buttons.bar(d.getRootPane(), ok, cancel));
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
  }

  /** Bring back (admin, 7.7). */
  static void bringBack(Window owner, AppContext ctx, List<String> codes, Runnable after) {
    LabelPoolService pool = new LabelPoolService(ctx.db());
    run(owner, () -> pool.bringBack(ctx.actor(), codes), codes.size() + " brought back", after);
  }

  // ---------------------------------------------------------------- drafts (5.4)

  /** Clear Draft (asks first). */
  static void clearDraft(Window owner, AppContext ctx, Label l, Runnable after) {
    if (JOptionPane.showConfirmDialog(
            owner,
            "Clear the draft of " + l.code() + "? " + l.draft().summary(null),
            "Clear Draft",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.WARNING_MESSAGE)
        != JOptionPane.OK_OPTION) {
      return;
    }
    LabelPoolService pool = new LabelPoolService(ctx.db());
    run(
        owner,
        () -> pool.saveDraft(ctx.actor(), l.code(), null, l.draftUpdatedAt()),
        "Draft of " + l.code() + " cleared",
        after);
  }

  /**
   * Set Draft Fields… on several labels: the same category, type, location or note on all of them;
   * fields left empty aren't changed.
   */
  public static void setDraftFields(Window owner, AppContext ctx, List<Label> ls, Runnable after) {
    Background.run(
        () -> {
          CategoryService cs = new CategoryService(ctx.db());
          return new Object[] {cs.list(), cs.allTypes()};
        },
        r -> {
          @SuppressWarnings("unchecked")
          List<Category> cats = (List<Category>) r[0];
          @SuppressWarnings("unchecked")
          java.util.Map<UUID, List<dev.homelabinv.core.domain.CategoryType>> types =
              (java.util.Map<UUID, List<dev.homelabinv.core.domain.CategoryType>>) r[1];
          setDraftFields(owner, ctx, ls, cats, types, after);
        },
        e -> ErrorDialog.show(owner, e));
  }

  private static void setDraftFields(
      Window owner,
      AppContext ctx,
      List<Label> ls,
      List<Category> cats,
      java.util.Map<UUID, List<dev.homelabinv.core.domain.CategoryType>> types,
      Runnable after) {
    JDialog d = new JDialog(owner, "Set Draft Fields", JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("setDraftFields");
    Picker<Category> cat = Pickers.category(ctx, "sdCategory", cats);
    JComboBox<Object> type = new JComboBox<>();
    type.setName("sdType");
    type.setRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l,
                v instanceof dev.homelabinv.core.domain.CategoryType t ? t.name() : "(unchanged)",
                i,
                s,
                f);
          }
        });
    type.setEnabled(false);
    cat.onChange(
        c -> {
          DefaultComboBoxModel<Object> m = new DefaultComboBoxModel<>();
          m.addElement("");
          if (c != null) {
            types.getOrDefault(c.id(), List.of()).forEach(m::addElement);
          }
          type.setModel(m);
          type.setEnabled(m.getSize() > 1);
        });
    Picker<Location> loc = Pickers.location(ctx, "sdLocation");
    JTextField note = new JTextField();
    note.setName("sdNote");
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 2", "[right][grow,fill,320:]"));
    p.add(new JLabel("For " + count(ls.size()) + ". Fields left empty aren't changed."), "span 2");
    p.add(new JLabel("Category"));
    p.add(cat);
    p.add(new JLabel("Type"));
    p.add(type);
    p.add(new JLabel("Location"));
    p.add(loc);
    p.add(new JLabel("Note"));
    p.add(note);
    JButton ok = Buttons.primary("Set");
    ok.setName("sdOk");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(e -> d.dispose());
    ok.addActionListener(
        e -> {
          if (!cat.resolveTyped() || !loc.resolveTyped()) {
            return;
          }
          LabelDraft f = LabelDraft.empty();
          if (cat.value() != null) {
            f = f.with(LabelDraft.CATEGORY, cat.value().id());
          }
          if (type.getSelectedItem() instanceof dev.homelabinv.core.domain.CategoryType t) {
            f = f.with(LabelDraft.TYPE, t.id());
          }
          if (loc.value() != null) {
            f = f.with(LabelDraft.LOCATION, loc.value().id());
          }
          if (!note.getText().isBlank()) {
            f = f.with(LabelDraft.NOTE, note.getText().trim());
          }
          if (f.isEmpty()) {
            d.dispose();
            return;
          }
          LabelDraft fields = f;
          d.dispose();
          LabelPoolService pool = new LabelPoolService(ctx.db());
          run(
              owner,
              () -> pool.setDraftFields(ctx.actor(), codes(ls), fields),
              "Draft set on " + count(ls.size()),
              after);
        });
    p.add(Buttons.bar(d.getRootPane(), ok, cancel), "span 2");
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
  }

  // ---------------------------------------------------------------- print again (3.4)

  /**
   * Print Again on labels: a printer and template (the batch's by default), a warning when a label
   * was printed before ("Throw the old sticker away."), then the batch printer.
   */
  public static void printAgain(
      Window owner,
      AppContext ctx,
      List<Label> ls,
      UUID printerId,
      UUID templateId,
      Runnable after) {
    if (ls.isEmpty()) {
      return;
    }
    Background.run(
        () -> {
          PrintService ps = new PrintService(ctx.db());
          return new Object[] {ps.printers(), ps.templates(), PendingSettings.load(ctx)};
        },
        r -> {
          @SuppressWarnings("unchecked")
          List<Printer> printers = (List<Printer>) r[0];
          @SuppressWarnings("unchecked")
          List<LabelTemplate> templates = (List<LabelTemplate>) r[1];
          printAgain(
              owner,
              ctx,
              ls,
              printers,
              templates,
              (PendingSettings.Values) r[2],
              printerId,
              templateId,
              after);
        },
        e -> ErrorDialog.show(owner, e));
  }

  private static void printAgain(
      Window owner,
      AppContext ctx,
      List<Label> ls,
      List<Printer> printers,
      List<LabelTemplate> templates,
      PendingSettings.Values settings,
      UUID printerId,
      UUID templateId,
      Runnable after) {
    JDialog d = new JDialog(owner, "Print Again", JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("printAgain");
    JComboBox<Printer> printer = new JComboBox<>();
    printer.setName("paPrinter");
    printers.forEach(printer::addItem);
    if (printers.stream().noneMatch(x -> "sheet".equals(x.family()))) {
      printer.addItem(BatchPrinter.PDF_SHEET);
    }
    JComboBox<LabelTemplate> template = new JComboBox<>();
    template.setName("paTemplate");
    DefaultListCellRenderer names =
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l,
                v instanceof Printer x ? x.name() : v instanceof LabelTemplate t ? t.name() : v,
                i,
                s,
                f);
          }
        };
    printer.setRenderer(names);
    template.setRenderer(names);
    Runnable fill =
        () -> {
          Printer p = (Printer) printer.getSelectedItem();
          DefaultComboBoxModel<LabelTemplate> m = new DefaultComboBoxModel<>();
          List<LabelTemplate> fit = PendingSettings.blankTemplates(templates, p);
          fit.forEach(m::addElement);
          template.setModel(m);
          UUID want =
              templateId != null ? templateId : settings.templateFor(PendingSettings.key(p));
          fit.stream()
              .filter(t -> t.id().equals(want))
              .findFirst()
              .ifPresent(template::setSelectedItem);
        };
    printer.addActionListener(e -> fill.run());
    Printer start = null;
    for (Printer x : printers) {
      if (x.id().equals(printerId)
          || (start == null && PendingSettings.samePrinter(settings.blankPrinter(), x))) {
        start = x;
      }
    }
    if (start != null) {
      printer.setSelectedItem(start);
    }
    fill.run();
    JSpinner copies = new JSpinner(new SpinnerNumberModel(1, 1, 3, 1));
    copies.setName("paCopies");
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 2", "[right][grow,fill,300:]"));
    p.add(new JLabel("Print " + count(ls.size()) + " again"), "span 2");
    p.add(new JLabel("Printer"));
    p.add(printer);
    p.add(new JLabel("Template"));
    p.add(template);
    p.add(new JLabel("Copies"));
    p.add(copies, "growx 0, " + Ui.w(80));
    List<String> before = ls.stream().filter(l -> l.printCount() > 0).map(Label::code).toList();
    if (!before.isEmpty()) {
      JLabel w =
          new JLabel(
              "<html>"
                  + (before.size() == 1
                      ? before.get(0) + " was printed before."
                      : String.join(", ", before.subList(0, Math.min(5, before.size())))
                          + (before.size() > 5 ? " …" : "")
                          + " were printed before.")
                  + " Throw the old sticker away.</html>");
      w.setName("paWarning");
      w.setForeground(Tokens.WARNING.color());
      p.add(w, "span 2");
    }
    JButton ok = Buttons.primary("Print");
    ok.setName("paOk");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(e -> d.dispose());
    ok.addActionListener(
        e -> {
          Printer pr = (Printer) printer.getSelectedItem();
          LabelTemplate t = (LabelTemplate) template.getSelectedItem();
          if (pr == null || t == null) {
            return;
          }
          d.dispose();
          BatchPrinter.print(owner, ctx, pr, t, codes(ls), (Integer) copies.getValue(), 0, after);
        });
    p.add(Buttons.bar(d.getRootPane(), ok, cancel), "span 2");
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
  }

  // ---------------------------------------------------------------- export

  /** A CSV of label rows: code, state, draft, tagged at, printed, batch, filled item. */
  static String csv(List<Label> ls) {
    StringBuilder b =
        new StringBuilder("code,state,draft,tagged_at,printed,print_count,batch,filled_item\n");
    for (Label l : ls) {
      b.append(cell(l.code()))
          .append(',')
          .append(cell(l.state().db()))
          .append(',')
          .append(cell(l.hasDraft() ? l.draft().summary(null) : ""))
          .append(',')
          .append(cell(l.draftLocationCode()))
          .append(',')
          .append(cell(LabelText.date(l.printedAt())))
          .append(',')
          .append(l.printCount())
          .append(',')
          .append(cell(LabelText.batch(l.batchCreatedAt(), l.batchNote())))
          .append(',')
          .append(cell(l.filledItemName()))
          .append('\n');
    }
    return b.toString();
  }

  static String cell(String s) {
    if (s == null) {
      return "";
    }
    if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
      return "\"" + s.replace("\"", "\"\"") + "\"";
    }
    return s;
  }

  /** Asks where to save {@code csv} and writes it. */
  static void saveCsv(Window owner, String suggested, String csv) {
    JFileChooser fc = new JFileChooser();
    fc.setDialogTitle("Export");
    fc.setSelectedFile(new java.io.File(suggested));
    if (fc.showSaveDialog(owner) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    Path f = fc.getSelectedFile().toPath();
    try {
      Files.writeString(f, csv, StandardCharsets.UTF_8);
      Toast.show(owner, "Exported to " + f.getFileName());
    } catch (IOException e) {
      ErrorDialog.show(owner, e);
    }
  }

  // ---------------------------------------------------------------- undo fill (7.5)

  /** Item → Label ▸ Undo Fill: while the item is untouched, it goes back to a pending label. */
  public static void undoFillOf(MainFrame f, Item item) {
    AppContext ctx = f.ctx();
    LabelPoolService pool = new LabelPoolService(ctx.db());
    Background.run(
        () -> {
          Label l = pool.find(item.assetTag()).orElse(null);
          if (l == null || l.state() != State.FILLED || !item.id().equals(l.filledItemId())) {
            return new Object[] {null, item.assetTag() + " wasn't filled from a pending label."};
          }
          if (!pool.mayUndo(ctx.actor(), l)) {
            return new Object[] {
              null, "Only who filled it (within 24 hours) or an admin can undo this fill."
            };
          }
          return new Object[] {l, pool.touched(l.code()).orElse(null)};
        },
        r -> {
          Label l = (Label) r[0];
          String why = (String) r[1];
          if (l == null || why != null) {
            JOptionPane.showMessageDialog(f, why, "Undo Fill", JOptionPane.INFORMATION_MESSAGE);
            return;
          }
          if (JOptionPane.showConfirmDialog(
                  f,
                  "Undo the fill of "
                      + l.code()
                      + "? "
                      + item.name()
                      + " is removed and the label waits to be filled again. Everything typed is"
                      + " kept in its draft.",
                  "Undo Fill",
                  JOptionPane.OK_CANCEL_OPTION)
              != JOptionPane.OK_OPTION) {
            return;
          }
          FillWindow.undo(f, ctx, l.code(), null);
          f.nav().go("pendingLabels", null);
        },
        e -> ErrorDialog.show(f, e));
  }

  /** True when {@code ctx} may change labels (editor). */
  static boolean canEdit(AppContext ctx) {
    return ctx.can(Action.EDIT_ITEMS);
  }
}
