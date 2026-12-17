package dev.homelabinv.desktop.labels;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.AttachmentService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.Label;
import dev.homelabinv.core.service.LabelPoolService.State;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.actions.AppUndoStack;
import dev.homelabinv.desktop.dialogs.ItemFormDialog;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.ui.Icons;
import dev.homelabinv.desktop.ui.Toast;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Font;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import net.miginfocom.swing.MigLayout;

/**
 * The Fill window (PENDING-LABELS.md 5.2): Add Item in fill mode, the code locked, the draft filled
 * in. Opened by scanning or typing a pending label anywhere (5.1), from the Pending Labels screen
 * and from File → Fill Label…. The same class is the Edit Draft form (5.4).
 */
public final class FillWindow implements ItemFormDialog.LabelHost {
  /** Open Fill and draft windows by code: a second one for the same code focuses the first. */
  static final Map<String, FillWindow> OPEN = new ConcurrentHashMap<>();

  /** Runs after any fill, undo or draft change (screens and badges refresh). */
  public static final List<Runnable> CHANGED = new CopyOnWriteArrayList<>();

  private final Window owner;
  private final AppContext ctx;
  private final MainFrame frame;
  private final LabelPoolService pool;
  private final boolean draftMode;
  private String code;
  private Label label;
  private boolean fillAnyway;
  private ItemFormDialog form;
  private int photos;

  private final JPanel top = new JPanel(new MigLayout("insets 12 12 4 12, wrap 1, hidemode 3"));
  private final JLabel codeLabel = new JLabel();
  private final JLabel origin = new JLabel();
  private final JLabel noteLine = new JLabel();
  private final JTextField note = new JTextField(30);
  private final JLabel photoLine = new JLabel();
  private final JLabel prefixNote = new JLabel();
  private final JPanel nextRow = new JPanel(new MigLayout("insets 0, gap 8", "[][grow,fill]"));
  private final JTextField nextCode = new JTextField(16);
  private final JLabel nextError = new JLabel();
  private final JRadioButton asNew = new JRadioButton("New item", true);
  private final JRadioButton asExisting = new JRadioButton("Existing item");
  private volatile String noteText;
  private LabelDraft typed;
  private final java.util.Deque<String> queue = new java.util.ArrayDeque<>();

  private FillWindow(Window owner, AppContext ctx, MainFrame frame, String code, boolean draft) {
    this.owner = owner;
    this.ctx = ctx;
    this.frame = frame;
    this.pool = new LabelPoolService(ctx.db());
    this.code = code;
    this.draftMode = draft;
  }

  // ---------------------------------------------------------------- opening

  /**
   * Opens (or focuses, 7.4) the Fill window for {@code code}. A not-printed label asks "Fill it
   * anyway?" first; a filled, voided or retired one explains instead of opening.
   */
  public static void open(MainFrame frame, String code) {
    open(frame, frame.ctx(), frame, code, false);
  }

  /** The same, over any window (tests, dialogs). */
  public static void open(Window owner, AppContext ctx, String code) {
    open(owner, ctx, owner instanceof MainFrame mf ? mf : null, code, false);
  }

  /** Add Item with a typed pending code (7.1): the Fill window, with what was typed laid over. */
  public static void openWithTyped(Window owner, AppContext ctx, String code, LabelDraft typed) {
    if (focus(code)) {
      return;
    }
    FillWindow w =
        new FillWindow(owner, ctx, owner instanceof MainFrame mf ? mf : null, code, false);
    w.typed = typed;
    OPEN.put(code, w);
    Background.run(
        () -> w.pool.find(code).orElseThrow(),
        l -> {
          OPEN.remove(code, w);
          w.route(l, null);
        },
        e -> {
          OPEN.remove(code, w);
          ErrorDialog.show(owner, e);
        });
  }

  /** Edit Draft… (5.4): the same form, titled "Draft for HL-… (not an item yet)". */
  public static void editDraft(Window owner, AppContext ctx, String code) {
    open(owner, ctx, owner instanceof MainFrame mf ? mf : null, code, true);
  }

  static void open(Window owner, AppContext ctx, MainFrame frame, String code, boolean draft) {
    open(owner, ctx, frame, code, draft, List.of());
  }

  /**
   * Fill These (4.2): the first label opens, the rest wait in code order. Fill opens the next one;
   * Fill &amp; Next takes it into the same window.
   */
  public static void openQueue(Window owner, AppContext ctx, MainFrame frame, List<String> codes) {
    if (!codes.isEmpty()) {
      open(owner, ctx, frame, codes.get(0), false, codes.subList(1, codes.size()));
    }
  }

  private static void open(
      Window owner,
      AppContext ctx,
      MainFrame frame,
      String code,
      boolean draft,
      List<String> queue) {
    if (focus(code)) {
      return;
    }
    FillWindow w = new FillWindow(owner, ctx, frame, code, draft);
    w.queue.addAll(queue);
    OPEN.put(code, w);
    Background.run(
        () -> {
          Optional<Label> l = w.pool.find(code);
          Item item = null;
          int n = 0;
          if (l.isEmpty()) {
            try {
              item = new ItemService(ctx.db()).resolve(code);
            } catch (NotFoundException e) {
              item = null;
            }
          } else {
            n =
                new AttachmentService(ctx.db())
                    .list("pending_label", LabelPoolService.labelOwnerId(code))
                    .size();
          }
          return new Object[] {l.orElse(null), item, n};
        },
        r -> {
          OPEN.remove(code, w);
          w.photos = (Integer) r[2];
          w.route((Label) r[0], (Item) r[1]);
        },
        e -> {
          OPEN.remove(code, w);
          ErrorDialog.show(owner, e);
        });
  }

  /** Brings the open window for {@code code} forward; false when there is none. */
  static boolean focus(String code) {
    FillWindow o = OPEN.get(code);
    if (o == null) {
      return false;
    }
    if (o.form != null && o.form.isDisplayable()) {
      o.form.toFront();
      o.form.requestFocus();
    }
    return true; // still loading counts as open
  }

  /** The open Fill / draft form for {@code code}, or null (tests). */
  public static ItemFormDialog formFor(String code) {
    FillWindow o = OPEN.get(code);
    return o == null ? null : o.form;
  }

  /** 5.1 "What happens, by the code's state". */
  private void route(Label l, Item item) {
    if (l == null) {
      if (item != null) {
        openItem(item, null);
      } else {
        info("No label " + code + " has been printed.");
      }
      return;
    }
    switch (l.state()) {
      case PENDING -> show(l, false);
      case RESERVED -> {
        if (draftMode) {
          show(l, false);
        } else if (ask(code + " isn't recorded as printed. Fill it anyway?", "Fill")) {
          show(l, true);
        }
      }
      case FILLED ->
          Background.run(
              () -> new ItemService(ctx.db()).get(l.filledItemId()),
              i -> openItem(i, "Filled from a pending label on " + LabelText.date(l.filledAt())),
              e -> info(code + " was filled, but its item is gone."));
      case VOIDED -> voided(l);
      case RETIRED -> {
        info(
            code
                + " was retired: its item gave it up in a reassignment. Code History shows where"
                + " it went.");
        if (frame != null) {
          dev.homelabinv.desktop.tags.CodeHistoryWindow.open(frame, code);
        }
      }
    }
  }

  private void voided(Label l) {
    String msg =
        "This label was thrown away on "
            + LabelText.date(l.voidedAt())
            + (l.voidedReason() == null ? "" : " (" + l.voidedReason() + ")")
            + ".";
    if (!ctx.can(Action.ADMIN_LABELS)) {
      info(msg);
      return;
    }
    Object[] opts = {"Bring Back", "Close"};
    int r =
        JOptionPane.showOptionDialog(
            owner,
            msg,
            code,
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.INFORMATION_MESSAGE,
            null,
            opts,
            opts[1]);
    if (r == 0) {
      Background.run(
          () -> pool.bringBack(ctx.actor(), List.of(code)),
          n -> {
            changed();
            open(owner, ctx, frame, code, draftMode);
          },
          e -> ErrorDialog.show(owner, e));
    }
  }

  private void openItem(Item i, String note) {
    if (frame != null) {
      frame.openItem(i);
      if (note != null) {
        Toast.show(frame, note);
      }
    } else {
      info(i.assetTag() + " is " + i.name() + (note == null ? "" : ". " + note) + ".");
    }
  }

  private void info(String msg) {
    JOptionPane.showMessageDialog(owner, msg, code, JOptionPane.INFORMATION_MESSAGE);
  }

  private boolean ask(String msg, String yes) {
    Object[] opts = {yes, "Cancel"};
    return JOptionPane.showOptionDialog(
            owner,
            msg,
            code,
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            opts,
            opts[0])
        == 0;
  }

  // ---------------------------------------------------------------- the form

  private void show(Label l, boolean anyway) {
    if (!ctx.can(Action.EDIT_ITEMS)) {
      info(code + ": " + l.state().label() + ". Ask an editor to fill it."); // 9.3
      return;
    }
    if (focus(code)) {
      return;
    }
    this.label = l;
    this.fillAnyway = anyway;
    OPEN.put(code, this);
    buildTop();
    ItemFormDialog.openForPendingLabel(
        owner,
        ctx,
        draftMode ? ItemFormDialog.Purpose.DRAFT : ItemFormDialog.Purpose.FILL,
        title(),
        top,
        this,
        f -> {
          form = f;
          f.applyDraft(l.draft());
          f.markClean();
          if (typed != null) {
            f.applyDraft(typed); // 7.1: what was typed in Add Item wins
          }
          f.onCategory(c -> updatePrefixNote());
          updatePrefixNote();
        });
  }

  private String title() {
    return draftMode ? "Draft for " + code + " (not an item yet)" : "Fill " + code;
  }

  private void buildTop() {
    top.setName("fillTop");
    codeLabel.setName("fillCode");
    codeLabel.setIcon(Icons.get("tag", 20));
    codeLabel.setFont(codeLabel.getFont().deriveFont(Font.BOLD, (float) Ui.px(20)));
    codeLabel.setToolTipText("The code is printed on the label, so it can't be changed here.");
    origin.setName("fillOrigin");
    origin.setForeground(Tokens.MUTED_TEXT.color());
    prefixNote.setName("fillPrefixNote");
    prefixNote.setForeground(Tokens.MUTED_TEXT.color());
    prefixNote.setVisible(false);
    noteLine.setName("fillNote");
    photoLine.setName("fillPhotos");
    photoLine.setForeground(Tokens.MUTED_TEXT.color());
    if (!draftMode) {
      // 5.6: a choice at the top of the Fill window
      asNew.setName("fillAsNew");
      asExisting.setName("fillAsExisting");
      ButtonGroup g = new ButtonGroup();
      g.add(asNew);
      g.add(asExisting);
      asExisting.addActionListener(e -> intoExisting());
      JPanel choice = new JPanel(new MigLayout("insets 0, gap 12"));
      choice.add(new JLabel("Fill into"));
      choice.add(asNew);
      choice.add(asExisting);
      top.add(choice);
    }
    top.add(codeLabel);
    top.add(origin);
    top.add(prefixNote);
    if (draftMode) {
      note.setName("draftNote");
      note.setToolTipText("A note for whoever fills this label; it becomes the item's first note.");
      note.getDocument()
          .addDocumentListener(
              new javax.swing.event.DocumentListener() {
                @Override
                public void insertUpdate(javax.swing.event.DocumentEvent e) {
                  noteText = note.getText();
                }

                @Override
                public void removeUpdate(javax.swing.event.DocumentEvent e) {
                  noteText = note.getText();
                }

                @Override
                public void changedUpdate(javax.swing.event.DocumentEvent e) {}
              });
      JPanel nr = new JPanel(new MigLayout("insets 0, gap 8", "[][grow,fill]"));
      nr.add(new JLabel("Note"));
      nr.add(note);
      top.add(nr, "growx");
      JButton addPhoto = new JButton("Add Photo…");
      addPhoto.setName("draftAddPhoto");
      addPhoto.addActionListener(e -> addPhoto());
      JPanel pr = new JPanel(new MigLayout("insets 0, gap 8"));
      pr.add(photoLine);
      pr.add(addPhoto);
      top.add(pr);
    } else {
      top.add(noteLine);
      top.add(photoLine);
    }
    nextRow.setName("fillNextRow");
    nextCode.setName("fillNextCode");
    nextCode.putClientProperty("JTextField.placeholderText", "Scan or type the next label");
    nextCode.addActionListener(e -> nextTyped());
    nextError.setName("fillNextError");
    nextError.setForeground(Tokens.DANGER.color());
    nextRow.add(new JLabel("Next label"));
    nextRow.add(nextCode);
    nextRow.add(nextError, "span 2, hidemode 3");
    nextRow.setVisible(false);
    top.add(nextRow, "growx");
    refreshTop();
  }

  private void refreshTop() {
    codeLabel.setText(code == null ? "Waiting for the next label" : code);
    origin.setText(label == null ? " " : LabelText.origin(label));
    String n = label == null || label.draft() == null ? null : label.draft().text(LabelDraft.NOTE);
    if (draftMode) {
      note.setText(n == null ? "" : n);
      noteText = note.getText();
    } else {
      noteLine.setText(n == null ? "" : "Note: " + n + " (becomes the item's first note)");
      noteLine.setVisible(n != null);
    }
    photoLine.setText(
        photos == 0
            ? (draftMode ? "No photos" : "")
            : photos
                + (photos == 1 ? " photo" : " photos")
                + (draftMode ? "" : " from the draft (they move to the item)"));
    photoLine.setVisible(draftMode || photos > 0);
  }

  /** 5.2: a grey note when the category usually gets another prefix; never blocks. */
  private void updatePrefixNote() {
    Category c = form == null ? null : form.category();
    String usual = c == null ? null : c.tagPrefix();
    if (code == null || usual == null || usual.isBlank()) {
      prefixNote.setVisible(false);
      return;
    }
    String has = LabelText.prefix(code);
    boolean differs = !usual.equalsIgnoreCase(has);
    prefixNote.setText(
        "This label says "
            + has
            + ", "
            + c.name()
            + " usually get "
            + usual
            + ". The label keeps "
            + has
            + ".");
    prefixNote.setVisible(differs);
  }

  private void addPhoto() {
    javax.swing.JFileChooser fc = new javax.swing.JFileChooser();
    fc.setDialogTitle("Add a photo to the draft of " + code);
    if (fc.showOpenDialog(form) != javax.swing.JFileChooser.APPROVE_OPTION) {
      return;
    }
    java.nio.file.Path p = fc.getSelectedFile().toPath();
    Background.run(
        () ->
            new AttachmentService(ctx.db())
                .add(
                    ctx.actor(),
                    "pending_label",
                    LabelPoolService.labelOwnerId(code),
                    p.getFileName().toString(),
                    java.nio.file.Files.readAllBytes(p),
                    "photo",
                    null),
        a -> {
          photos++;
          refreshTop();
        },
        e -> ErrorDialog.show(form, e));
  }

  // ---------------------------------------------------------------- the host

  @Override
  public Item fill(Map<String, Object> fields, Map<String, Object> custom, List<String> tags) {
    String c = code;
    if (draftMode) {
      String stored = label.draft() == null ? null : label.draft().text(LabelDraft.NOTE);
      String typed = noteText == null || noteText.isBlank() ? null : noteText.trim();
      if (!java.util.Objects.equals(stored, typed)) {
        LabelDraft d = (label.draft() == null ? LabelDraft.empty() : label.draft());
        pool.saveDraft(ctx.actor(), c, d.with(LabelDraft.NOTE, typed), null);
      }
    }
    return pool.fill(ctx.actor(), c, fields, custom, tags, fillAnyway).item();
  }

  @Override
  public void filled(ItemFormDialog f, Item item, boolean next) {
    String c = code;
    AppUndoStack.Entry entry =
        new AppUndoStack.Entry(
            "Fill " + c,
            true,
            () -> {
              pool.undoFill(ctx.actor(), c);
              // Edit → Undo runs this off the EDT: the screens and the sidebar badge follow at
              // once, not on the 60 s badge timer
              SwingUtilities.invokeLater(FillWindow::changed);
            },
            () -> {
              refill(ctx, c); // redo fills again from the draft the undo restored
              SwingUtilities.invokeLater(FillWindow::changed);
            });
    AppUndoStack.SESSION.push(entry);
    Window on = frame != null ? frame : owner;
    Map<String, Runnable> actions = new LinkedHashMap<>();
    if (frame != null) {
      actions.put("Open", () -> frame.openItem(item));
    }
    actions.put("Undo", () -> undo(on, ctx, c, entry));
    Toast.show(on, c + " is now " + item.name(), actions, 10_000);
    changed();
    OPEN.remove(c, this);
    if (!queue.isEmpty() && !next) { // Fill These: the next queued label opens
      List<String> rest = new ArrayList<>(queue);
      queue.clear();
      SwingUtilities.invokeLater(
          () -> open(owner, ctx, frame, rest.get(0), false, rest.subList(1, rest.size())));
      return;
    }
    if (next) { // 5.2 Fill & Next: category, type and location stay; wait for the next label
      code = null;
      label = null;
      photos = 0;
      fillAnyway = false;
      f.setFillEnabled(false);
      f.setTitle("Fill · scan or type the next label");
      refreshTop();
      prefixNote.setVisible(false);
      nextError.setVisible(false);
      nextRow.setVisible(true);
      nextCode.setText("");
      f.pack();
      if (!queue.isEmpty()) {
        take(queue.poll()); // Fill These + Fill & Next: the queued one, no typing
        return;
      }
      SwingUtilities.invokeLater(nextCode::requestFocusInWindow);
    }
  }

  /** Redo of a fill: fills again from the label's draft (Undo put everything typed there). */
  static void refill(AppContext ctx, String code) {
    LabelPoolService p = new LabelPoolService(ctx.db());
    Label l = p.find(code).orElseThrow();
    LabelDraft d = l.draft() == null ? LabelDraft.empty() : l.draft();
    p.fill(ctx.actor(), code, createFields(ctx, d), d.custom(), List.of(), false);
  }

  /** A draft as Add Item fields ({@code types} by name, the manufacturer by name). */
  static Map<String, Object> createFields(AppContext ctx, LabelDraft d) {
    Map<String, Object> f = new LinkedHashMap<>(d.itemFields());
    Object mfr = f.remove("manufacturer");
    if (mfr != null) {
      f.put("manufacturer_id", mfr);
    }
    java.util.UUID type = d.id(LabelDraft.TYPE);
    java.util.UUID cat = d.id(LabelDraft.CATEGORY);
    if (type != null && cat != null) {
      var types = new dev.homelabinv.core.service.CategoryService(ctx.db()).allTypes();
      for (var t : types.getOrDefault(cat, List.of())) {
        if (t.id().equals(type)) {
          f.put("types", List.of(t.name()));
        }
      }
    }
    for (String k :
        List.of(
            "part_number",
            "hostname",
            "primary_ip",
            "os",
            "firmware",
            "power_draw_w",
            "external_url",
            "description")) {
      if (d.text(k) != null) {
        f.put(k, d.text(k));
      }
    }
    if (f.get("rack_face") instanceof String s) {
      f.put("rack_face", dev.homelabinv.core.domain.RackFace.valueOf(s.toUpperCase()));
    }
    return f;
  }

  /**
   * Undo fill (7.5) from the toast, the Item menu or the Pending Labels screen. Explains a refusal
   * ("has been used since it was filled …").
   */
  public static void undo(Window on, AppContext ctx, String code, AppUndoStack.Entry entry) {
    Background.run(
        () -> new LabelPoolService(ctx.db()).undoFill(ctx.actor(), code),
        l -> {
          if (entry != null && AppUndoStack.SESSION.peekUndo() == entry) {
            AppUndoStack.SESSION.undone(AppUndoStack.SESSION.popUndo());
          }
          Toast.show(on, "Fill of " + code + " undone. It's waiting to be filled again.");
          changed();
          MainFrame mf = MainFrame.instance();
          if (mf != null && mf.isShowing() && on == mf) {
            mf.nav().refresh();
          }
        },
        e -> ErrorDialog.show(on, e));
  }

  @Override
  public void saveDraft(ItemFormDialog f, LabelDraft typedOnly, Runnable then) {
    saveDraft(f, then, label == null ? null : label.draftUpdatedAt());
  }

  private void saveDraft(ItemFormDialog f, Runnable then, java.time.Instant expected) {
    if (code == null) {
      then.run(); // waiting for the next label: nothing to keep
      return;
    }
    LabelDraft d = f.draftFromForm(label.draft());
    if (draftMode) {
      String n = note.getText().isBlank() ? null : note.getText().trim();
      d = d.with(LabelDraft.NOTE, n);
    }
    LabelDraft out = d;
    String c = code;
    Background.run(
        () -> pool.saveDraft(ctx.actor(), c, out, expected),
        saved -> {
          label = saved;
          changed();
          Toast.show(frame != null ? frame : owner, "Draft of " + c + " saved");
          then.run();
        },
        e -> {
          if (e instanceof ConflictException ce) { // 7.4: optimistic lock on the draft
            Object[] opts = {"Reload", "Overwrite", "Cancel"};
            int r =
                JOptionPane.showOptionDialog(
                    f,
                    ce.getMessage(),
                    "Draft of " + c,
                    JOptionPane.YES_NO_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                    null,
                    opts,
                    opts[0]);
            if (r == 0) {
              reload(f);
            } else if (r == 1) {
              saveDraft(f, then, null);
            }
          } else {
            ErrorDialog.show(f, e);
          }
        });
  }

  private void reload(ItemFormDialog f) {
    String c = code;
    Background.run(
        () -> pool.find(c).orElseThrow(),
        l -> {
          label = l;
          f.applyDraft(l.draft());
          refreshTop();
          f.markClean();
        },
        e -> ErrorDialog.show(f, e));
  }

  @Override
  public boolean failed(ItemFormDialog f, Throwable e) {
    if (e instanceof ValidationException v && "label_not_printed".equals(v.code())) {
      if (ask(v.getMessage(), "Fill")) {
        fillAnyway = true;
        f.submit();
      }
      return true;
    }
    if (e instanceof ConflictException ce && !draftConflict(ce)) {
      conflict(f, ce);
      return true;
    }
    return false;
  }

  private static boolean draftConflict(ConflictException e) {
    return e.getMessage() != null && e.getMessage().endsWith("changed this draft.");
  }

  /** 7.4: someone else filled this label; what was typed is kept. */
  private void conflict(ItemFormDialog f, ConflictException e) {
    String msg = e.getMessage();
    if (msg.endsWith(".")) {
      msg = msg.substring(0, msg.length() - 1);
    }
    Object[] opts = {"Save as Draft of Another Label…", "Copy to New Item", "Discard"};
    int r =
        JOptionPane.showOptionDialog(
            f,
            msg + " a moment ago. Your input is kept.",
            "Fill " + code,
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null,
            opts,
            opts[0]);
    LabelDraft typed = f.draftFromForm(label == null ? null : label.draft());
    if (r == 0) {
      String other = FillLabelBox.ask(f, ctx, "Save as draft of which label?");
      if (other == null) {
        return;
      }
      Background.run(
          () -> {
            Label o = pool.find(other).orElseThrow();
            LabelDraft base = o.draft() == null ? LabelDraft.empty() : o.draft();
            return pool.saveDraft(ctx.actor(), other, base.merge(typed), o.draftUpdatedAt());
          },
          saved -> {
            changed();
            Toast.show(frame != null ? frame : owner, "Draft of " + other + " saved");
            f.markClean();
            f.dispose();
          },
          ex -> ErrorDialog.show(f, ex));
    } else if (r == 1) {
      f.markClean();
      f.dispose();
      ItemFormDialog.openNew(
          owner,
          ctx,
          n -> {
            n.applyDraft(typed);
          },
          i -> changed());
    } else if (r == 2) {
      f.markClean();
      f.dispose();
    }
  }

  @Override
  public void closed(ItemFormDialog f) {
    if (code != null) {
      OPEN.remove(code, this);
    }
  }

  // ---------------------------------------------------------------- Fill & Next

  private void nextTyped() {
    String typed = nextCode.getText().trim();
    if (typed.isEmpty()) {
      return;
    }
    nextError.setVisible(false);
    Background.run(
        () -> FillLabelBox.candidates(pool, typed),
        list -> {
          if (list.isEmpty()) {
            nextProblem("No label " + typed + " is waiting to be filled.");
            return;
          }
          String picked =
              list.size() == 1 ? list.get(0).code() : NumberPicker.pick(form, typed, list, null);
          if (picked != null) {
            take(picked);
          }
        },
        e -> nextProblem(e.getMessage()));
  }

  private void nextProblem(String msg) {
    nextError.setText(msg);
    nextError.setVisible(true);
    nextCode.selectAll();
    nextCode.requestFocusInWindow();
  }

  /** Fill &amp; Next: the next label's draft goes over what stayed (category, type, location). */
  private void take(String c) {
    if (OPEN.containsKey(c)) {
      nextProblem(c + " is open in another window.");
      return;
    }
    Background.run(
        () -> {
          Label l = pool.find(c).orElseThrow();
          int n =
              new AttachmentService(ctx.db())
                  .list("pending_label", LabelPoolService.labelOwnerId(c))
                  .size();
          return new Object[] {l, n};
        },
        r -> {
          Label l = (Label) r[0];
          if (l.state() != State.PENDING && l.state() != State.RESERVED) {
            nextProblem(c + ": " + l.state().label() + ".");
            return;
          }
          boolean anyway = false;
          if (l.state() == State.RESERVED) {
            if (!ask(c + " isn't recorded as printed. Fill it anyway?", "Fill")) {
              return;
            }
            anyway = true;
          }
          code = c;
          label = l;
          photos = (Integer) r[1];
          fillAnyway = anyway;
          OPEN.put(c, this);
          nextRow.setVisible(false);
          refreshTop();
          form.applyDraft(l.draft());
          updatePrefixNote();
          form.setTitle(title());
          form.markClean();
          form.setFillEnabled(true);
          form.pack();
          form.focusFirstEmpty();
        },
        e -> nextProblem(e.getMessage()));
  }

  // ---------------------------------------------------------------- 5.6

  private void intoExisting() {
    asNew.setSelected(true);
    FillIntoExisting.open(
        form,
        ctx,
        label,
        () -> {
          changed();
          form.markClean();
          form.dispose();
        });
  }

  /** Something about pending labels changed: refresh screens and badges. */
  static void changed() {
    for (Runnable r : CHANGED) {
      r.run();
    }
    MainFrame mf = MainFrame.instance();
    if (mf != null && mf.isShowing()) {
      mf.refreshBadges();
    }
  }

  /** For the tests: whether a window for this code is open or loading. */
  static List<String> openCodes() {
    return new ArrayList<>(OPEN.keySet());
  }
}
