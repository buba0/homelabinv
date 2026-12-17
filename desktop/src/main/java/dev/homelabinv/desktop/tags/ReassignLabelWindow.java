package dev.homelabinv.desktop.tags;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.i18n.Labels;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.ReassignPlan;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Picker;
import dev.homelabinv.desktop.components.Pickers;
import dev.homelabinv.desktop.dialogs.ClaimDialog;
import dev.homelabinv.desktop.dialogs.ItemFormDialog;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.ui.InlineMessage;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import javax.swing.BorderFactory;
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
 * Reassign Label (LABEL-REASSIGN.md 4.1–4.5): scan a label, choose who gets it, confirm. Non-modal.
 * Entry points: Tools → Reassign Label… (nothing filled), Item → Label ▸ Give This Label to Another
 * Item… (step 1 = the item), Put an Existing Label on This Item… (step 2 = the item), and the info
 * bar after scanning an unclaimed or retired code.
 *
 * <p>Everything the window shows comes from {@link TagService#plan}, a rolled-back dry run of the
 * same transaction: step 1 is valid when the plan isn't refused at the label, step 3 unlocks when
 * it isn't refused at the target, and the summary is {@link ReassignPlan#summary()}.
 */
public final class ReassignLabelWindow extends JDialog {
  private static final DateTimeFormatter DAY =
      DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault());

  /** Debounce for the live summary (4.3). */
  static final int DELAY_MS = 250;

  private final AppContext ctx;
  private final TagService tags;
  private final Runnable onChanged;

  // ---- step 1
  private final JPanel step1 = step();
  private final JTextField code = new JTextField(16);
  private final JLabel labelCard = card("labelCard");
  private final InlineMessage labelRefusal = new InlineMessage(InlineMessage.Kind.ERROR, null);
  private final JPanel adminButtons = new JPanel(new MigLayout("insets 0, gap 8"));
  private ReassignRequest.Override override = ReassignRequest.Override.NONE;

  // ---- step 2
  private final JPanel step2 = step();
  private final JLabel step2Title = title("2 · Who gets this label");
  private final JRadioButton existing = new JRadioButton("An existing item", true);
  private final JRadioButton newItem = new JRadioButton("A new item");
  private final Picker<Item> target;
  private final JLabel targetCard = card("targetCard");
  private final InlineMessage targetRefusal = new InlineMessage(InlineMessage.Kind.ERROR, null);

  // ---- step 3
  private final JPanel step3 = step();
  private final JLabel ownerTitle = new JLabel();
  private final JRadioButton ownerNewCode = new JRadioButton();
  private final JRadioButton ownerSwap = new JRadioButton();
  private final JLabel ownerLine = new JLabel();
  private final JLabel fateTitle = new JLabel();
  private final JRadioButton fateRetire = new JRadioButton();
  private final JRadioButton fatePool = new JRadioButton("Keep the sticker as a blank tag");
  private final JLabel poolNote = new JLabel();
  private final JPanel prints = new JPanel(new MigLayout("insets 0, wrap 1, gap 2"));
  private final Map<String, JCheckBox> printBoxes = new LinkedHashMap<>();
  private final JTextField reason = new JTextField();
  private final InlineMessage detailsRefusal = new InlineMessage(InlineMessage.Kind.ERROR, null);
  private final InlineMessage warnings = new InlineMessage(InlineMessage.Kind.WARNING, null);
  private final JCheckBox understand = new JCheckBox("I understand");

  // ---- bottom
  private final JTextArea summary = new JTextArea(6, 50);
  private final JLabel blocked = new JLabel();
  private final JButton reassign = new JButton("Reassign");
  private final JButton cancel = new JButton("Cancel");
  private final InlineMessage failure = new InlineMessage(InlineMessage.Kind.ERROR, null);
  private final JButton reload;

  private final JPanel form;
  private final Timer debounce;
  private int generation;
  private ReassignPlan plan;
  private boolean planFailed;
  private volatile TagService.ReassignResult created;

  /** What one dry run found, for the cards. */
  private record Look(
      ReassignPlan plan,
      boolean failed,
      TagService.LabelInfo fromLabel,
      String fromWhere,
      TagService.LabelInfo toLabel,
      String toWhere) {}

  private ReassignLabelWindow(
      Window owner, AppContext ctx, String startCode, Item to, Runnable onChanged) {
    super(owner, "Reassign Label", ModalityType.MODELESS);
    this.ctx = ctx;
    this.tags = new TagService(ctx.db());
    this.onChanged = onChanged == null ? () -> {} : onChanged;
    setName("reassignLabelWindow");
    setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    debounce = new Timer(DELAY_MS, e -> replan());
    debounce.setRepeats(false);
    target = Pickers.item(ctx, "reassignTarget");

    // step 1
    code.setName("reassignCode");
    labelRefusal.setName("labelRefusal");
    adminButtons.setName("adminButtons");
    step1.add(title("1 · The label"), "wrap");
    step1.add(new JLabel("Scan or type the label's code"), "split 2");
    step1.add(code, "growx, wrap");
    step1.add(labelCard, "growx, wrap");
    step1.add(labelRefusal, "growx, hidemode 3, wrap");
    step1.add(adminButtons, "hidemode 3");
    adminButtons.setVisible(false);

    // step 2
    existing.setName("targetExisting");
    newItem.setName("targetNew");
    ButtonGroup g2 = new ButtonGroup();
    g2.add(existing);
    g2.add(newItem);
    targetRefusal.setName("targetRefusal");
    step2.add(step2Title, "wrap");
    step2.add(existing, "split 2");
    step2.add(target, "growx, wmin 260, wrap");
    step2.add(targetCard, "growx, gapleft 24, hidemode 3, wrap");
    step2.add(newItem, "wrap");
    step2.add(targetRefusal, "growx, hidemode 3");

    // step 3
    ownerNewCode.setName("ownerNewCode");
    ownerSwap.setName("ownerSwap");
    ownerLine.setName("ownerLine");
    ButtonGroup g3 = new ButtonGroup();
    g3.add(ownerNewCode);
    g3.add(ownerSwap);
    ownerNewCode.setSelected(true);
    fateRetire.setName("fateRetire");
    fatePool.setName("fatePool");
    poolNote.setName("poolNote");
    poolNote.setFont(poolNote.getFont().deriveFont(Font.ITALIC));
    ButtonGroup g4 = new ButtonGroup();
    g4.add(fateRetire);
    g4.add(fatePool);
    fateRetire.setSelected(true);
    prints.setName("printChoices");
    reason.setName("reassignReason");
    detailsRefusal.setName("detailsRefusal");
    warnings.setName("reassignWarnings");
    understand.setName("understand");
    step3.add(title("3 · Details"), "wrap");
    step3.add(ownerTitle, "hidemode 3, wrap");
    step3.add(ownerNewCode, "gapleft 12, hidemode 3, wrap");
    step3.add(ownerSwap, "gapleft 12, hidemode 3, wrap");
    step3.add(ownerLine, "gapleft 12, hidemode 3, wrap");
    step3.add(fateTitle, "hidemode 3, gaptop 6, wrap");
    step3.add(fateRetire, "gapleft 12, hidemode 3, wrap");
    step3.add(fatePool, "gapleft 12, hidemode 3, wrap");
    step3.add(poolNote, "gapleft 36, hidemode 3, wrap");
    step3.add(prints, "hidemode 3, gaptop 6, wrap");
    step3.add(new JLabel("Reason (optional)"), "split 2, gaptop 6");
    step3.add(reason, "growx, wrap");
    step3.add(detailsRefusal, "growx, hidemode 3, wrap");
    step3.add(warnings, "growx, hidemode 3, wrap");
    step3.add(understand, "hidemode 3");

    // bottom
    summary.setName("reassignSummary");
    summary.setEditable(false);
    summary.setLineWrap(true);
    summary.setWrapStyleWord(true);
    summary.setFont(new JLabel().getFont());
    blocked.setName("reassignBlocked");
    blocked.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
    reassign.setName("reassignButton");
    cancel.setName("cancelButton");
    failure.setName("reassignFailure");
    reload = failure.action("Reload and try again", this::replanNow);
    reload.setName("reloadButton");
    cancel.addActionListener(e -> dispose());
    reassign.addActionListener(e -> confirm());

    form = new JPanel(new MigLayout("insets 12, wrap 1, gap 8", "[grow,fill,560]"));
    form.add(step1);
    form.add(step2);
    form.add(step3);
    form.add(title("Summary"));
    JScrollPane sp = new JScrollPane(summary);
    form.add(sp, "h 110:150:");
    form.add(failure, "hidemode 3");
    form.add(blocked, "split 3, growx");
    form.add(cancel, "tag cancel");
    form.add(reassign, "tag ok");
    setContentPane(form);
    getRootPane().setDefaultButton(reassign);

    // every input re-plans (debounced)
    code.getDocument().addDocumentListener(changed(() -> override = ReassignRequest.Override.NONE));
    code.addActionListener(e -> replanNow());
    target.onChange(i -> replanNow());
    existing.addActionListener(e -> replanNow());
    newItem.addActionListener(e -> replanNow());
    ownerNewCode.addActionListener(e -> replanNow());
    ownerSwap.addActionListener(e -> replanNow());
    fateRetire.addActionListener(e -> replanNow());
    fatePool.addActionListener(e -> replanNow());
    reason.getDocument().addDocumentListener(changed(() -> {}));
    understand.addActionListener(e -> updateButton());
    // Mod+Enter confirms once everything is valid (4.2)
    getRootPane()
        .registerKeyboardAction(
            e -> {
              if (reassign.isEnabled()) {
                reassign.doClick();
              }
            },
            KeyStroke.getKeyStroke(
                KeyEvent.VK_ENTER, Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()),
            JComponent.WHEN_IN_FOCUSED_WINDOW);
    getRootPane()
        .registerKeyboardAction(
            e -> dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
    // an edit window may have been saved or closed meanwhile
    addWindowFocusListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowGainedFocus(java.awt.event.WindowEvent e) {
            updateButton();
          }
        });
    addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowOpened(java.awt.event.WindowEvent e) {
            code.requestFocusInWindow();
          }
        });

    if (to != null) {
      target.setValue(to);
    }
    reset(startCode);
    pack();
    setLocationRelativeTo(owner);
  }

  // ==================================================================== entry points

  /** Tools → Reassign Label…: empty, scan field focused. */
  public static void open(MainFrame frame) {
    openFor(frame, null, null, null);
  }

  /** Step 1 filled with {@code from}'s code. */
  public static void giveAway(MainFrame frame, Item from) {
    openFor(frame, from.assetTag(), null, null);
  }

  /** Step 2 filled with {@code to}; the scan field waits for the label. */
  public static void putOn(MainFrame frame, Item to) {
    openFor(frame, null, to, null);
  }

  /** From a scan: step 1 filled with {@code code}. */
  public static void forCode(MainFrame frame, String code) {
    openFor(frame, code, null, null);
  }

  /**
   * Opens the window. {@code code}: step 1, {@code to}: step 2, {@code onDone}: called after a
   * reassignment (may be null).
   */
  public static void openFor(MainFrame frame, String code, Item to, Runnable onDone) {
    show(
        frame,
        frame.ctx(),
        code,
        to,
        () -> {
          refreshScreens(frame);
          if (onDone != null) {
            onDone.run();
          }
        });
  }

  /** Opens the window over {@code owner} (tests, other windows). */
  public static ReassignLabelWindow show(
      Window owner, AppContext ctx, String code, Item to, Runnable onChanged) {
    ReassignLabelWindow w = new ReassignLabelWindow(owner, ctx, code, to, onChanged);
    w.setVisible(true);
    return w;
  }

  /** Every open screen showing an item refreshes (4.4 step 3). */
  static void refreshScreens(MainFrame frame) {
    if (frame == null) {
      return;
    }
    frame.nav().refresh();
    frame.reloadLocations();
    frame.reloadViews();
  }

  // ==================================================================== planning

  /** Clears the window for a new label (Reassign another), keeping it open. */
  private void reset(String startCode) {
    override = ReassignRequest.Override.NONE;
    plan = null;
    reason.setText("");
    understand.setSelected(false);
    ownerNewCode.setSelected(true);
    fateRetire.setSelected(true);
    printBoxes.clear();
    failure.setMessage(null);
    code.setText(startCode == null ? "" : startCode);
    if (form.getParent() == null) {
      setContentPane(form);
      revalidate();
    }
    setTitle("Reassign Label");
    replanNow();
    SwingUtilities.invokeLater(code::requestFocusInWindow);
  }

  private DocumentListener changed(Runnable also) {
    return new DocumentListener() {
      @Override
      public void insertUpdate(DocumentEvent e) {
        also.run();
        debounce.restart();
      }

      @Override
      public void removeUpdate(DocumentEvent e) {
        also.run();
        debounce.restart();
      }

      @Override
      public void changedUpdate(DocumentEvent e) {}
    };
  }

  private void replanNow() {
    debounce.stop();
    replan();
  }

  /** The request for what is chosen now; {@code forPlan}: a new B gets placeholder fields. */
  private ReassignRequest request(Map<String, Object> placeholder) {
    String c = code.getText().strip();
    ReassignRequest r;
    if (newItem.isSelected()) {
      r = ReassignRequest.toNew(c, new ReassignRequest.NewItem(placeholder, null, null));
    } else if (ownerSwap.isSelected() && ownerSwap.isVisible()) {
      r = ReassignRequest.swap(c, target.valueId(), false);
    } else {
      r = ReassignRequest.move(c, target.valueId());
    }
    if (!ownerSwap.isSelected() || !ownerSwap.isVisible()) {
      r =
          r.withFate(
              fatePool.isSelected()
                  ? ReassignRequest.OldCodeFate.POOL
                  : ReassignRequest.OldCodeFate.RETIRE);
    }
    String why = reason.getText().strip();
    if (why.length() > 200) {
      why = why.substring(0, 200);
    }
    return r.withReason(why).withAcceptWarnings(understand.isSelected()).withOverride(override);
  }

  /** Runs the dry run in the background; stale answers are dropped. */
  private void replan() {
    String c = code.getText().strip();
    int gen = ++generation;
    if (c.isEmpty()) {
      apply(null);
      return;
    }
    boolean forNew = newItem.isSelected();
    ReassignRequest moveReq = request(null);
    Background.run(
        () -> look(moveReq, forNew),
        l -> {
          if (gen == generation && isDisplayable()) {
            apply(l);
          }
        },
        e -> {
          if (gen == generation && isDisplayable()) {
            apply(null);
            summary.setText("Could not check this label: " + e.getMessage());
          }
        });
  }

  /** Off the EDT: the plan, plus label facts and locations for the cards. */
  private Look look(ReassignRequest req, boolean forNew) {
    ReassignPlan p;
    boolean failed = false;
    if (forNew) {
      ReassignPlan first =
          tags.plan(
              ctx.actor(), ReassignRequest.move(req.code(), null).withOverride(req.override()));
      if (first.refusal() != null && "label".equals(first.refusal().step())
          || first.state() instanceof TagService.Unclaimed) {
        p = first;
      } else {
        try {
          p =
              tags.plan(
                  ctx.actor(),
                  new ReassignRequest(
                      req.code(),
                      null,
                      new ReassignRequest.NewItem(placeholder(first.from()), null, null),
                      req.oldOwner(),
                      null,
                      req.reason(),
                      req.acceptWarnings(),
                      null,
                      null,
                      req.override(),
                      true));
        } catch (RuntimeException e) {
          // a category with required fields etc.: the form checks them; show what is known
          p = first;
          failed = true;
        }
      }
    } else {
      p = tags.plan(ctx.actor(), req);
    }
    TagService.LabelInfo fl = null;
    String fw = null;
    if (p.state() instanceof TagService.Owned o) {
      fl = tags.labelInfo(o.item().id());
      fw = where(o.item());
    }
    TagService.LabelInfo tl = null;
    String tw = null;
    Item b = p.to();
    if (b == null && req.toItemId() != null) {
      b = new ItemService(ctx.db()).get(req.toItemId());
    }
    if (b != null) {
      tl = tags.labelInfo(b.id());
      tw = where(b);
    }
    return new Look(p, failed, fl, fw, tl, tw);
  }

  /** Fields for the dry run of "A new item": the old owner's category and place, or any. */
  private Map<String, Object> placeholder(Item from) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", "the new item");
    if (from != null) {
      f.put("category_id", from.categoryId());
      if (from.locationId() != null) {
        f.put("location_id", from.locationId());
      } else if (from.parentId() != null) {
        f.put("parent_id", from.parentId().toString());
      }
      return f;
    }
    var cats = new dev.homelabinv.core.service.CategoryService(ctx.db()).list();
    if (!cats.isEmpty()) {
      f.put("category_id", cats.get(0).id());
    }
    var locs = new LocationService(ctx.db()).tree();
    if (!locs.isEmpty()) {
      f.put("location_id", locs.get(0).location().id());
    }
    return f;
  }

  private String where(Item i) {
    try {
      if (i.locationId() != null) {
        Location l = new LocationService(ctx.db()).get(i.locationId());
        return l.code() != null ? l.code() : l.name();
      }
      if (i.parentId() != null) {
        Item p = new ItemService(ctx.db()).get(i.parentId());
        return "in " + p.assetTag() + " " + p.name();
      }
    } catch (RuntimeException e) {
      // a card without a location is fine
    }
    return null;
  }

  // ==================================================================== showing the plan

  private void apply(Look l) {
    plan = l == null ? null : l.plan();
    planFailed = l != null && l.failed();
    ReassignPlan p = plan;
    ReassignPlan.Refusal r = p == null ? null : p.refusal();
    String step = r == null ? null : r.step();

    // step 1
    boolean labelOk = p != null && !"label".equals(step);
    labelCard.setText(p == null ? "" : labelCardText(p.state(), l.fromLabel(), l.fromWhere()));
    labelCard.setVisible(p != null);
    labelRefusal.setMessage("label".equals(step) ? r.message() : null);
    adminButtons.removeAll();
    if ("label".equals(step) && r.adminOption() != null && ctx.can(Action.ADMIN_LABELS)) {
      JButton b = new JButton(optionText(r.adminOption()));
      b.setName("adminOption");
      ReassignRequest.Override o = r.adminOption();
      b.addActionListener(
          e -> {
            override = o;
            replanNow();
          });
      adminButtons.add(b);
    }
    adminButtons.setVisible(adminButtons.getComponentCount() > 0);

    // step 2: a blank tag switches the window to "Use this blank tag" (5.2)
    boolean blank = p != null && p.state() instanceof TagService.Unclaimed;
    setTitle(blank ? "Use this blank tag" : "Reassign Label");
    step2Title.setText(blank ? "2 · Use this blank tag for…" : "2 · Who gets this label");
    enable(step2, labelOk);
    target.setEnabled(labelOk && existing.isSelected());
    boolean targetOk = labelOk && (newItem.isSelected() || target.valueId() != null);
    boolean targetRefused = "target".equals(step) && !"target_required".equals(r.code());
    if (newItem.isSelected() && blank) {
      targetRefused = false; // the existing Claim Tag flow takes over
    }
    targetRefusal.setMessage(labelOk && targetRefused ? r.message() : null);
    targetOk &= !targetRefused;
    Item b = existing.isSelected() && p != null ? p.to() : null;
    targetCard.setVisible(b != null && l.toLabel() != null);
    if (b != null && l.toLabel() != null) {
      targetCard.setText(itemCard(b, false, l.toLabel(), l.toWhere()));
    }

    // step 3
    enable(step3, targetOk);
    fillDetails(p, blank, targetOk);

    // summary
    if (p == null) {
      summary.setText("");
    } else if (newItem.isSelected() && blank) {
      summary.setText(
          p.code()
              + " is a blank tag. Reassign opens Claim Tag to add the new item with this code.");
    } else if (planFailed) {
      summary.setText(
          "1. "
              + p.code()
              + " moves from "
              + (p.from() == null ? "its owner" : p.from().name())
              + " to the new item you add next.\n"
              + (p.from() == null ? "" : "2. " + p.from().name() + " gets a new code.\n")
              + "Notes, photos, history and everything else stay with each item.");
    } else if (r != null && ("target_required".equals(r.code()) || "label".equals(step))) {
      summary.setText(p.summary().isEmpty() ? "" : p.summary());
    } else {
      summary.setText(p.summary());
    }
    summary.setCaretPosition(0);
    reassign.setText(
        newItem.isSelected()
            ? (blank ? "Claim for a New Item…" : "Add the New Item…")
            : "Reassign");
    updateButton();
    pack();
  }

  private void fillDetails(ReassignPlan p, boolean blank, boolean on) {
    boolean details = on && p != null && (p.ok() || "details".equals(p.refusal().step()));
    Item a = p == null ? null : p.from();
    boolean aActive = p != null && p.state() instanceof TagService.Owned o && o.active();
    boolean swap = ownerSwap.isSelected();
    // the old owner (3.3)
    boolean showOwner = details && a != null && !newItemBlank(blank);
    ownerTitle.setVisible(showOwner);
    ownerTitle.setText(a == null ? "" : "The old owner (" + a.name() + ")");
    boolean radios = showOwner && aActive && "move".equals(p.mode()) || showOwner && swap;
    String newCode = p == null ? null : p.fromNewCode();
    ownerNewCode.setText(
        "Give "
            + (a == null ? "it" : a.name())
            + " a new code"
            + (newCode != null && !swap ? " (" + newCode + ")" : ""));
    ownerSwap.setText(
        "Swap: "
            + (a == null ? "it" : a.name())
            + " takes "
            + (p == null || p.to() == null ? "the other item's" : p.to().assetTag())
            + (p == null || p.to() == null ? " code" : ""));
    ownerNewCode.setVisible(radios);
    ownerSwap.setVisible(radios && !newItem.isSelected() && aActive);
    if (!aActive && swap) {
      ownerNewCode.setSelected(true);
    }
    ownerLine.setVisible(showOwner && !radios && newCode != null);
    ownerLine.setText(
        a == null ? "" : a.name() + " will get a new code, " + newCode + " (a preview).");

    // B's old code (3.4)
    Item b = p == null ? null : p.to();
    boolean showFate = details && b != null && !ownerSwap.isSelected();
    fateTitle.setVisible(showFate);
    fateTitle.setText(
        b == null ? "" : b.name() + "'s old code (" + nz(p.toOldCode(), b.assetTag()) + ")");
    fateRetire.setText("Retire it (peel that label off " + (b == null ? "it" : b.name()) + ")");
    fateRetire.setVisible(showFate);
    fatePool.setVisible(showFate);
    poolNote.setText(p == null || p.poolNote() == null ? "" : p.poolNote());
    poolNote.setVisible(showFate && p.poolNote() != null);

    // printing afterwards (4.2)
    List<ReassignPlan.Print> wanted = details && p != null ? p.prints() : List.of();
    Map<String, Boolean> was = new HashMap<>();
    printBoxes.forEach((k, v) -> was.put(k, v.isSelected()));
    printBoxes.clear();
    prints.removeAll();
    for (ReassignPlan.Print pr : wanted) {
      JCheckBox cb = new JCheckBox(pr.what(), was.getOrDefault(pr.what(), pr.defaultOn()));
      cb.setName("print." + printBoxes.size());
      printBoxes.put(pr.what(), cb);
      prints.add(cb);
    }
    prints.setVisible(!wanted.isEmpty() && ctx.can(Action.PRINT_LABELS));

    // refusals at this step, warnings (3.1–3.5)
    detailsRefusal.setMessage(
        on && p != null && p.refusal() != null && "details".equals(p.refusal().step())
            ? p.refusal().message()
            : null);
    List<String> w =
        details && p != null
            ? p.warnings().stream().map(ReassignPlan.Warning::text).toList()
            : List.of();
    warnings.setMessage(w.isEmpty() ? null : String.join("\n", w));
    boolean ack = details && p != null && p.needsAck();
    understand.setVisible(ack);
    if (!ack) {
      understand.setSelected(false);
    }
  }

  private boolean newItemBlank(boolean blank) {
    return newItem.isSelected() && blank;
  }

  /** Enables Reassign only when everything is valid; says why not otherwise. */
  private void updateButton() {
    ReassignPlan p = plan;
    String why = null;
    boolean blank = p != null && p.state() instanceof TagService.Unclaimed;
    if (p == null) {
      why = "Scan or type a label first.";
    } else if (newItem.isSelected() && blank) {
      why = null;
    } else if (p.refusal() != null && !(planFailed && newItem.isSelected())) {
      why =
          "target_required".equals(p.refusal().code())
              ? "Choose who gets this label."
              : p.refusal().message();
    } else if (p.needsAck() && !understand.isSelected()) {
      why = "Tick \"I understand\" first.";
    } else {
      for (Item i : new Item[] {p.from(), p.to()}) {
        if (i != null && ItemFormDialog.unsavedFor(i.id()) != null) {
          why = "Save or close the open edit window for " + i.name() + " first.";
          break;
        }
      }
    }
    reassign.setEnabled(why == null);
    blocked.setText(why == null ? " " : why);
  }

  // ==================================================================== confirming

  private void confirm() {
    if (!reassign.isEnabled() || plan == null) {
      return;
    }
    ReassignPlan p = plan;
    String c = p.code();
    failure.setMessage(null);
    if (newItem.isSelected()) {
      if (p.state() instanceof TagService.Unclaimed) {
        // 5.2: a blank tag for a new item is the existing Claim Tag flow
        ClaimDialog.open(this, ctx, c, null, made -> claimed(c, made));
        return;
      }
      ReassignRequest base = request(null);
      created = null;
      ItemFormDialog.openForLabel(
          this,
          ctx,
          c,
          null,
          (f, custom, list) -> {
            TagService.ReassignResult res =
                tags.reassign(
                    ctx.actor(),
                    new ReassignRequest(
                        c,
                        null,
                        new ReassignRequest.NewItem(f, custom, list),
                        ReassignRequest.OldOwner.NEW_CODE,
                        null,
                        base.reason(),
                        base.acceptWarnings(),
                        p.from() == null ? null : p.from().version(),
                        null,
                        base.override(),
                        true));
            created = res;
            return res.to();
          },
          made -> {
            if (created != null) {
              done(created);
            }
          });
      return;
    }
    ReassignRequest req =
        request(null)
            .withVersions(
                p.from() == null ? null : p.from().version(),
                p.to() == null ? null : p.to().version());
    reassign.setEnabled(false);
    Background.run(() -> tags.reassign(ctx.actor(), req), this::done, this::failed);
  }

  private void failed(Throwable e) {
    if (e instanceof ConflictException || e instanceof ValidationException) {
      failure.setMessage(e.getMessage());
      reload.setVisible(e instanceof ConflictException);
      replanNow();
      return;
    }
    updateButton();
    ErrorDialog.show(this, e);
  }

  private void claimed(String c, Item made) {
    dev.homelabinv.desktop.ui.Toast.show(
        toastOwner(), c + " now belongs to " + made.name() + " (new item)");
    onChanged.run();
    reset(null);
  }

  /** After a reassignment: toast with Undo, refresh, then the To do list (4.4). */
  private void done(TagService.ReassignResult res) {
    ReassignPlan p = res.plan();
    String c = p.code();
    String toName = res.to() == null ? "the new item" : res.to().name();
    UUID[] id = {res.reassignmentId()};
    dev.homelabinv.desktop.ui.Toast.show(
        toastOwner(),
        c + " now belongs to " + toName,
        "Undo",
        () -> undo(ctx, tags, id[0], toastOwner(), onChanged));
    pushUndo(ctx, tags, c, res, id, onChanged);
    onChanged.run();
    List<UUID> ids = new ArrayList<>();
    if (res.from() != null) {
      ids.add(res.from().id());
    }
    if (res.to() != null) {
      ids.add(res.to().id());
    }
    ItemFormDialog.reloadClean(ctx, ids);
    List<UUID> toPrint = new ArrayList<>();
    // matched by position: the dry run builds the same prints in the same order, but its texts
    // can name the placeholder "the new item"
    List<JCheckBox> boxes = new ArrayList<>(printBoxes.values());
    for (int k = 0; k < p.prints().size(); k++) {
      ReassignPlan.Print pr = p.prints().get(k);
      JCheckBox cb = k < boxes.size() ? boxes.get(k) : printBoxes.get(pr.what());
      boolean on = cb == null ? pr.defaultOn() : cb.isSelected();
      UUID i = pr.itemId() != null ? pr.itemId() : res.to() == null ? null : res.to().id();
      if (on && i != null && !toPrint.contains(i) && ctx.can(Action.PRINT_LABELS)) {
        toPrint.add(i);
      }
    }
    showTodo(p);
    printAfter(this, ctx, toPrint);
  }

  private Window toastOwner() {
    Window o = getOwner();
    return o != null && o.isShowing() ? o : this;
  }

  /** The print dialog (SPEC 6.7) with exactly those items (4.4 step 5). */
  static void printAfter(Window owner, AppContext ctx, List<UUID> ids) {
    if (ids.isEmpty()) {
      return;
    }
    Background.run(
        () -> {
          ItemService s = new ItemService(ctx.db());
          List<Item> out = new ArrayList<>();
          for (UUID i : ids) {
            out.add(s.get(i));
          }
          return out;
        },
        items ->
            SwingUtilities.invokeLater(
                () -> dev.homelabinv.desktop.dialogs.PrintDialog.forItems(owner, ctx, items)),
        e -> ErrorDialog.show(owner, e));
  }

  /** Edit → Undo Reassign Label (SPEC M6.4, LABEL-REASSIGN.md 9.1). */
  static void pushUndo(
      AppContext ctx,
      TagService tags,
      String c,
      TagService.ReassignResult res,
      UUID[] id,
      Runnable onChanged) {
    if (res.to() == null) {
      return;
    }
    ReassignRequest done =
        new ReassignRequest(
            c,
            res.to().id(),
            null,
            "swap".equals(res.plan().mode())
                ? ReassignRequest.OldOwner.SWAP
                : ReassignRequest.OldOwner.NEW_CODE,
            "pool".equals(res.plan().oldCodeFate())
                ? ReassignRequest.OldCodeFate.POOL
                : ReassignRequest.OldCodeFate.RETIRE,
            null,
            true,
            null,
            null,
            switch (res.plan().mode() == null ? "" : res.plan().mode()) {
              // admin overrides come back as they were (ignored for a plain blank tag)
              case "adopt" -> ReassignRequest.Override.ADOPT;
              case "reuse" -> ReassignRequest.Override.REUSE;
              case "claim_existing" -> ReassignRequest.Override.BRING_BACK;
              default -> ReassignRequest.Override.NONE;
            },
            true);
    dev.homelabinv.desktop.actions.AppUndoStack.SESSION.push(
        new dev.homelabinv.desktop.actions.AppUndoStack.Entry(
            "Reassign Label",
            true,
            () -> {
              tags.undo(ctx.actor(), id[0]);
              SwingUtilities.invokeLater(onChanged);
            },
            () -> {
              id[0] = tags.reassign(ctx.actor(), done).reassignmentId();
              SwingUtilities.invokeLater(onChanged);
            }));
  }

  /** The toast's Undo and the history's Undo: one undo, then a toast with what happened. */
  static void undo(AppContext ctx, TagService tags, UUID id, Window owner, Runnable onChanged) {
    Background.run(
        () -> tags.undo(ctx.actor(), id),
        r -> {
          onChanged.run();
          dev.homelabinv.desktop.ui.Toast.show(owner, "Reassignment undone");
          Item b = r.createdItem();
          if (b != null
              && ctx.can(Action.SOFT_DELETE)
              && javax.swing.JOptionPane.showConfirmDialog(
                      owner,
                      b.name()
                          + " was created by the reassignment and now has the code "
                          + b.assetTag()
                          + ". Delete "
                          + b.name()
                          + "?",
                      "Undo Reassign Label",
                      javax.swing.JOptionPane.YES_NO_OPTION)
                  == javax.swing.JOptionPane.YES_OPTION) {
            Background.run(
                () -> {
                  ItemService s = new ItemService(ctx.db());
                  s.delete(ctx.actor(), b.id(), s.get(b.id()).version());
                  return null;
                },
                x -> onChanged.run(),
                e -> ErrorDialog.show(owner, e));
          }
        },
        e -> ErrorDialog.show(owner, e));
  }

  /** The window becomes a To do list, saved-view offers, Reassign another / Close (4.4). */
  private void showTodo(ReassignPlan p) {
    JPanel d = new JPanel(new MigLayout("insets 12, wrap 1, gap 8", "[grow,fill,560]"));
    d.setName("todoPanel");
    JLabel ok = title(p.code() + " moved. To do:");
    ok.setName("doneTitle");
    d.add(ok);
    int n = 0;
    for (String t : p.todo()) {
      JCheckBox cb = new JCheckBox(t);
      cb.setName("todo." + n++);
      d.add(cb, "gapleft 12");
    }
    if (p.todo().isEmpty()) {
      d.add(new JLabel("Nothing to do on the devices."), "gapleft 12");
    }
    if (!p.savedViews().isEmpty()) {
      d.add(title("Saved views that mention a changed code"), "gaptop 8");
      for (ReassignPlan.SavedViewMention v : p.savedViews()) {
        JPanel row = new JPanel(new MigLayout("insets 0, gap 8", "[grow,fill][][]"));
        JLabel t =
            new JLabel(
                "\"" + v.name() + "\" uses " + v.oldCode() + ". Update it to " + v.newCode() + "?");
        JButton up = new JButton("Update");
        up.setName("viewUpdate");
        JButton leave = new JButton("Leave");
        leave.setName("viewLeave");
        up.addActionListener(
            e -> {
              up.setEnabled(false);
              leave.setEnabled(false);
              Background.run(
                  () -> {
                    tags.updateSavedView(ctx.actor(), v.viewId(), v.oldCode(), v.newCode());
                    return null;
                  },
                  x -> {
                    t.setText("\"" + v.name() + "\" now uses " + v.newCode() + ".");
                    dev.homelabinv.desktop.views.ViewsUi.changed(); // FILTERS.md 5.3 sidebar
                    onChanged.run();
                  },
                  err -> ErrorDialog.show(this, err));
            });
        leave.addActionListener(
            e -> {
              up.setEnabled(false);
              leave.setEnabled(false);
            });
        row.add(t);
        row.add(up);
        row.add(leave);
        d.add(row, "gapleft 12");
      }
    }
    JButton again = new JButton("Reassign another");
    again.setName("reassignAnother");
    again.addActionListener(e -> reset(null));
    JButton close = new JButton("Close");
    close.setName("closeButton");
    close.addActionListener(e -> dispose());
    d.add(again, "split 2, tag ok, gaptop 12, growx 0");
    d.add(close, "tag cancel, growx 0");
    setContentPane(d);
    getRootPane().setDefaultButton(close);
    revalidate();
    pack();
  }

  // ==================================================================== cards and text

  private String labelCardText(TagService.CodeState s, TagService.LabelInfo li, String where) {
    return switch (s) {
      case TagService.Owned o -> itemCard(o.item(), o.deleted(), li, where);
      case TagService.Unclaimed u ->
          html(
              "<b>Blank tag "
                  + esc(u.code())
                  + "</b> · unclaimed in the blank-tag pool"
                  + (u.returnedFrom() == null ? "" : "<br>Returned from " + esc(u.returnedFrom())));
      case TagService.Retired r -> html("<b>" + esc(r.code()) + "</b> · retired");
      case TagService.Voided v -> html("<b>" + esc(v.code()) + "</b> · thrown away (voided)");
      case TagService.NeverIssued n -> html("<b>" + esc(n.code()) + "</b> · never issued");
      case TagService.NotAnItemCode x -> html("<b>" + esc(x.code()) + "</b> · not an item label");
    };
  }

  private static String itemCard(Item i, boolean deleted, TagService.LabelInfo li, String where) {
    StringBuilder b = new StringBuilder();
    b.append("<b>")
        .append(esc(i.name()))
        .append("</b> · ")
        .append(esc(i.assetTag()))
        .append(" · ")
        .append(esc(deleted ? "Deleted" : Labels.of(i.status())));
    b.append("<br>");
    if (where != null) {
      b.append(esc(where)).append(" · ");
    }
    b.append(esc(labelLine(li)));
    return html(b.toString());
  }

  /** "Label printed 2026-10-14 with DYMO – item", or "Label print not recorded". */
  static String labelLine(TagService.LabelInfo li) {
    if (li == null) {
      return "";
    }
    String state =
        switch (li.state()) {
          case NONE -> "No label";
          case PRINTED -> "Label OK";
          case OUTDATED -> "Label out of date";
        };
    if (li.printedAt() == null) {
      return state + " · Label print not recorded";
    }
    return state
        + " · Label printed "
        + DAY.format(li.printedAt())
        + (li.templateName() == null ? "" : " with " + li.templateName());
  }

  private static String optionText(ReassignRequest.Override o) {
    return switch (o) {
      case BRING_BACK -> "Bring back and use";
      case REUSE -> "Reuse this code";
      case ADOPT -> "Adopt this code";
      case NONE -> "Continue";
    };
  }

  private static String nz(String a, String b) {
    return a != null ? a : b;
  }

  static String html(String s) {
    return "<html>" + s + "</html>";
  }

  static String esc(String s) {
    return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  private static JPanel step() {
    JPanel p = new JPanel(new MigLayout("insets 8, gap 6", "[grow,fill]"));
    p.setBorder(
        BorderFactory.createLineBorder(dev.homelabinv.desktop.ui.Tokens.BORDER.color(), 1, true));
    return p;
  }

  private static JLabel title(String text) {
    JLabel l = new JLabel(text);
    l.setFont(l.getFont().deriveFont(Font.BOLD));
    return l;
  }

  private static JLabel card(String name) {
    JLabel l = new JLabel();
    l.setName(name);
    l.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
    return l;
  }

  /** Enables or disables a step and everything in it. */
  private static void enable(Container c, boolean on) {
    c.setEnabled(on);
    for (Component k : c.getComponents()) {
      if (k instanceof Container cc) {
        enable(cc, on);
      } else {
        k.setEnabled(on);
      }
    }
  }

  // ---- for tests

  ReassignPlan plan() {
    return plan;
  }

  void setTarget(Item i) {
    target.setValue(i);
  }

  boolean stepEnabled(int n) {
    return Objects.requireNonNull(n == 1 ? step1 : n == 2 ? step2 : step3).isEnabled();
  }
}
