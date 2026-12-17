package dev.homelabinv.desktop.tags;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.i18n.Labels;
import dev.homelabinv.core.service.ReassignPlan;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.dialogs.ItemFormDialog;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.ui.InlineMessage;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.miginfocom.swing.MigLayout;

/**
 * Tools → Swap Labels… (LABEL-REASSIGN.md 5.1): scan label 1, scan label 2, where are the stickers.
 * The same as Reassign Label with Swap chosen; both owners must be active.
 */
public final class SwapLabelsDialog extends JDialog {
  private final AppContext ctx;
  private final TagService tags;
  private final Runnable onChanged;
  private final Runnable openReassign;
  private final JTextField code1 = new JTextField(16);
  private final JTextField code2 = new JTextField(16);
  private final JLabel card1 = new JLabel(" ");
  private final JLabel card2 = new JLabel(" ");
  private final JRadioButton inPlace =
      new JRadioButton("Already on the right devices, fix the records only", true);
  private final JRadioButton swapToo = new JRadioButton("I'll swap the stickers too");
  private final JPanel prints = new JPanel(new MigLayout("insets 0, wrap 1, gap 2"));
  private final Map<String, JCheckBox> printBoxes = new LinkedHashMap<>();
  private final InlineMessage refusal = new InlineMessage(InlineMessage.Kind.ERROR, null);
  private final JButton toReassign = new JButton("Reassign Label…");
  private final InlineMessage warnings = new InlineMessage(InlineMessage.Kind.WARNING, null);
  private final JTextArea summary = new JTextArea(5, 48);
  private final JButton swap = new JButton("Swap");
  private final Timer debounce;
  private int generation;
  private ReassignPlan plan;

  private SwapLabelsDialog(
      Window owner, AppContext ctx, Runnable onChanged, Runnable openReassign) {
    super(owner, "Swap Labels", ModalityType.MODELESS);
    this.ctx = ctx;
    this.tags = new TagService(ctx.db());
    this.onChanged = onChanged == null ? () -> {} : onChanged;
    this.openReassign = openReassign;
    setName("swapLabelsDialog");
    setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    debounce = new Timer(ReassignLabelWindow.DELAY_MS, e -> replan());
    debounce.setRepeats(false);
    code1.setName("swapCode1");
    code2.setName("swapCode2");
    card1.setName("swapCard1");
    card2.setName("swapCard2");
    inPlace.setName("stickersInPlace");
    swapToo.setName("stickersSwap");
    ButtonGroup g = new ButtonGroup();
    g.add(inPlace);
    g.add(swapToo);
    refusal.setName("swapRefusal");
    toReassign.setName("toReassign");
    toReassign.setVisible(false);
    toReassign.addActionListener(
        e -> {
          dispose();
          if (openReassign != null) {
            openReassign.run();
          }
        });
    warnings.setName("swapWarnings");
    summary.setName("swapSummary");
    summary.setEditable(false);
    summary.setLineWrap(true);
    summary.setWrapStyleWord(true);
    summary.setFont(new JLabel().getFont());
    swap.setName("swapButton");
    swap.setEnabled(false);
    swap.addActionListener(e -> confirm());
    JButton cancel = new JButton("Cancel");
    cancel.setName("cancelButton");
    cancel.addActionListener(e -> dispose());

    JPanel p = new JPanel(new MigLayout("insets 12, wrap 2, gap 8", "[right][grow,fill,420]"));
    p.add(new JLabel("Label 1"));
    p.add(code1);
    p.add(card1, "skip 1");
    p.add(new JLabel("Label 2"));
    p.add(code2);
    p.add(card2, "skip 1");
    JLabel where = new JLabel("Where are the stickers?");
    where.setFont(where.getFont().deriveFont(Font.BOLD));
    p.add(where, "span 2, gaptop 8, left");
    p.add(inPlace, "span 2, gapleft 12, left");
    p.add(swapToo, "span 2, gapleft 12, left");
    p.add(prints, "span 2, hidemode 3, left");
    p.add(refusal, "span 2, hidemode 3");
    p.add(toReassign, "span 2, hidemode 3, left, growx 0");
    p.add(warnings, "span 2, hidemode 3");
    p.add(new JScrollPane(summary), "span 2, h 90:120:");
    p.add(cancel, "span 2, split 2, tag cancel, growx 0");
    p.add(swap, "tag ok, growx 0");
    setContentPane(p);
    getRootPane().setDefaultButton(swap);

    DocumentListener dl =
        new DocumentListener() {
          @Override
          public void insertUpdate(DocumentEvent e) {
            debounce.restart();
          }

          @Override
          public void removeUpdate(DocumentEvent e) {
            debounce.restart();
          }

          @Override
          public void changedUpdate(DocumentEvent e) {}
        };
    code1.getDocument().addDocumentListener(dl);
    code2.getDocument().addDocumentListener(dl);
    // a scanner ends with Enter: label 1 → label 2
    code1.addActionListener(
        e -> {
          code2.requestFocusInWindow();
          replanNow();
        });
    code2.addActionListener(e -> replanNow());
    inPlace.addActionListener(e -> replanNow());
    swapToo.addActionListener(e -> replanNow());
    getRootPane()
        .registerKeyboardAction(
            e -> {
              if (swap.isEnabled()) {
                swap.doClick();
              }
            },
            KeyStroke.getKeyStroke(
                KeyEvent.VK_ENTER, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()),
            JComponent.WHEN_IN_FOCUSED_WINDOW);
    getRootPane()
        .registerKeyboardAction(
            e -> dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
    pack();
    setLocationRelativeTo(owner);
  }

  public static void open(MainFrame frame) {
    show(
        frame,
        frame.ctx(),
        () -> ReassignLabelWindow.refreshScreens(frame),
        () -> ReassignLabelWindow.open(frame));
  }

  /** Opens the dialog over {@code owner} (tests, other windows). */
  public static SwapLabelsDialog show(
      Window owner, AppContext ctx, Runnable onChanged, Runnable openReassign) {
    SwapLabelsDialog d = new SwapLabelsDialog(owner, ctx, onChanged, openReassign);
    d.setVisible(true);
    SwingUtilities.invokeLater(d.code1::requestFocusInWindow);
    return d;
  }

  private void replanNow() {
    debounce.stop();
    replan();
  }

  /** What the two codes are and the swap's plan. */
  private record Look(
      String refusal, boolean pointToReassign, String c1, String c2, ReassignPlan p) {}

  private void replan() {
    String a = code1.getText().strip();
    String b = code2.getText().strip();
    boolean stickers = inPlace.isSelected();
    int gen = ++generation;
    Background.run(
        () -> look(a, b, stickers),
        l -> {
          if (gen == generation && isDisplayable()) {
            apply(l);
          }
        },
        e -> {
          if (gen == generation && isDisplayable()) {
            apply(new Look(e.getMessage(), false, " ", " ", null));
          }
        });
  }

  private Look look(String a, String b, boolean stickers) {
    TagService.CodeState s1 = a.isEmpty() ? null : tags.stateOf(a);
    TagService.CodeState s2 = b.isEmpty() ? null : tags.stateOf(b);
    String c1 = card(s1);
    String c2 = card(s2);
    String refuse = check(s1);
    if (refuse == null) {
      refuse = check(s2);
    }
    if (refuse != null) {
      return new Look(refuse, refuse.contains("Reassign Label"), c1, c2, null);
    }
    if (s1 == null || s2 == null) {
      return new Look(null, false, c1, c2, null);
    }
    Item other = ((TagService.Owned) s2).item();
    ReassignPlan p = tags.plan(ctx.actor(), ReassignRequest.swap(s1.code(), other.id(), stickers));
    return new Look(p.ok() ? null : p.refusal().message(), false, c1, c2, p);
  }

  /** Both codes must be owned by active items (5.1). */
  private static String check(TagService.CodeState s) {
    if (s == null) {
      return null;
    }
    return switch (s) {
      case TagService.Owned o when o.active() -> null;
      case TagService.Owned o ->
          o.item().name()
              + " is "
              + (o.deleted()
                  ? "deleted"
                  : Labels.of(o.item().status()).toLowerCase(java.util.Locale.ROOT))
              + ". Swapping needs two active items; use Reassign Label instead.";
      case TagService.NotAnItemCode x -> x.message();
      default -> s.code() + " isn't on an item. Use Reassign Label instead.";
    };
  }

  private static String card(TagService.CodeState s) {
    if (s instanceof TagService.Owned o) {
      return o.item().name() + " · " + Labels.of(o.item().status());
    }
    return s == null ? " " : "Not on an item";
  }

  private void apply(Look l) {
    plan = l.p();
    card1.setText(l.c1());
    card2.setText(l.c2());
    refusal.setMessage(l.refusal());
    toReassign.setVisible(l.pointToReassign() && openReassign != null);
    ReassignPlan p = l.p();
    Map<String, Boolean> was = new LinkedHashMap<>();
    printBoxes.forEach((k, v) -> was.put(k, v.isSelected()));
    printBoxes.clear();
    prints.removeAll();
    if (p != null && p.ok() && ctx.can(Action.PRINT_LABELS)) {
      for (ReassignPlan.Print pr : p.prints()) {
        JCheckBox cb = new JCheckBox(pr.what(), was.getOrDefault(pr.what(), pr.defaultOn()));
        cb.setName("swapPrint." + printBoxes.size());
        printBoxes.put(pr.what(), cb);
        prints.add(cb);
      }
    }
    prints.setVisible(!printBoxes.isEmpty());
    List<String> w =
        p == null ? List.of() : p.warnings().stream().map(ReassignPlan.Warning::text).toList();
    warnings.setMessage(w.isEmpty() ? null : String.join("\n", w));
    summary.setText(p == null || !p.ok() ? "" : p.summary());
    summary.setCaretPosition(0);
    boolean ok = p != null && p.ok();
    if (ok) {
      for (Item i : new Item[] {p.from(), p.to()}) {
        if (i != null && ItemFormDialog.unsavedFor(i.id()) != null) {
          refusal.setMessage("Save or close the open edit window for " + i.name() + " first.");
          ok = false;
        }
      }
    }
    swap.setEnabled(ok);
    pack();
  }

  private void confirm() {
    ReassignPlan p = plan;
    if (p == null || !p.ok() || p.to() == null) {
      return;
    }
    swap.setEnabled(false);
    ReassignRequest req =
        ReassignRequest.swap(p.code(), p.to().id(), inPlace.isSelected())
            .withAcceptWarnings(true)
            .withVersions(p.from().version(), p.to().version());
    Background.run(
        () -> tags.reassign(ctx.actor(), req),
        res -> {
          UUID[] id = {res.reassignmentId()};
          Window owner = getOwner() != null && getOwner().isShowing() ? getOwner() : null;
          dev.homelabinv.desktop.ui.Toast.show(
              owner,
              res.from().name() + " and " + res.to().name() + " swapped codes",
              "Undo",
              () -> ReassignLabelWindow.undo(ctx, tags, id[0], owner, onChanged));
          ReassignLabelWindow.pushUndo(ctx, tags, p.code(), res, id, onChanged);
          onChanged.run();
          ItemFormDialog.reloadClean(ctx, List.of(res.from().id(), res.to().id()));
          List<UUID> toPrint = new ArrayList<>();
          for (ReassignPlan.Print pr : res.plan().prints()) {
            JCheckBox cb = printBoxes.get(pr.what());
            if (pr.itemId() != null && (cb == null ? pr.defaultOn() : cb.isSelected())) {
              toPrint.add(pr.itemId());
            }
          }
          if (!ctx.can(Action.PRINT_LABELS)) {
            toPrint.clear();
          }
          dispose();
          ReassignLabelWindow.printAfter(owner, ctx, toPrint);
        },
        e -> {
          swap.setEnabled(true);
          if (e instanceof dev.homelabinv.core.error.ConflictException
              || e instanceof dev.homelabinv.core.error.ValidationException) {
            refusal.setMessage(e.getMessage());
            replanNow();
          } else {
            ErrorDialog.show(this, e);
          }
        });
  }
}
