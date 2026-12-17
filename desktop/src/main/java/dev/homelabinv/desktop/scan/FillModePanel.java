package dev.homelabinv.desktop.scan;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CategoryType;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.scan.FillScan;
import dev.homelabinv.core.scan.ScanResult;
import dev.homelabinv.core.scan.ScanService;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.util.Background;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.text.JTextComponent;
import net.miginfocom.swing.MigLayout;

/**
 * Fill mode (PENDING-LABELS.md 6.1): sticky fields with pins at the top, the scan log on the left,
 * a docked quick form on the right (code locked, draft and sticky fields filled in). Scans arrive
 * through {@link #handle}; Fill is Mod+S or Mod+Enter. Scanning with unsaved input asks "Save HL-…
 * first?"; a scan that isn't a code goes into the focused text field (quick serial).
 */
public final class FillModePanel extends JPanel {
  private static final long serialVersionUID = 1L;

  /** What the panel asks of its window. */
  public interface Hooks {
    /** An item's code was scanned: show it read-only. */
    void openItem(Item item);

    /** Stop: show the summary ("8 filled, 2 saved as drafts, 1 skipped"). */
    void stopped(String summary);
  }

  private final transient AppContext ctx;
  private final transient FillScan session;
  private final transient Hooks hooks;
  private final JComboBox<Object> category = new JComboBox<>();
  private final JComboBox<Object> type = new JComboBox<>();
  private final JTextField location = new JTextField(14);
  private final JTextField rackU = new JTextField(3);
  private final JComboBox<String> face = new JComboBox<>(new String[] {"front", "rear", "both"});
  private final JComboBox<Object> status = new JComboBox<>();
  private final Map<String, JCheckBox> pins = new LinkedHashMap<>();
  private final JLabel next = new JLabel(" ");
  private final JButton skip = new JButton("Skip");
  private final JLabel message = new JLabel(" ");
  private final JPanel saveFirst =
      new JPanel(new MigLayout("insets 4 8 4 8, gap 6", "[]push[][][]"));
  private final JLabel saveFirstText = new JLabel();
  private final JPanel log = new JPanel(new MigLayout("insets 0, gap 2, wrap 1", "[grow,fill]"));
  private final JPanel form = new JPanel(new MigLayout("insets 6, wrap 2", "[right][grow,fill]"));
  private final JLabel code = new JLabel(" ");
  private final JLabel where = new JLabel(" ");
  private final JTextField name = field("fillName");
  private final JTextField manufacturer = field("fillManufacturer");
  private final JTextField model = field("fillModel");
  private final JTextField serial = field("fillSerial");
  private final JTextField note = field("fillNote");
  private final JPanel customPanel =
      new JPanel(new MigLayout("insets 0, wrap 2", "[right][grow,fill]"));
  private final Map<String, JTextField> custom = new LinkedHashMap<>();
  private final JButton fillButton = new JButton("Fill");
  private final JButton draftButton = new JButton("Save as Draft");
  private final JButton discardButton = new JButton("Discard");
  private transient FillScan.Prefill open;
  private final Map<JTextField, String> initial = new LinkedHashMap<>();
  private transient String waitingScan;
  private boolean updating;
  private boolean stopped;

  /** Where the keyboard is (tests stand in for a window manager that won't give focus). */
  transient java.util.function.Supplier<Component> focusOwner =
      () -> KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();

  public FillModePanel(AppContext ctx, FillScan session, Hooks hooks) {
    super(new MigLayout("insets 6 8 6 8, gap 6, wrap 1, hidemode 3", "[grow,fill]"));
    this.ctx = ctx;
    this.session = session;
    this.hooks = hooks;
    setName("fillModePanel");
    setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Color.GRAY));
    add(stickyBar());
    JPanel queueRow = new JPanel(new MigLayout("insets 0, gap 6", "[][]push[]"));
    queueRow.setOpaque(false);
    next.setName("fillNext");
    next.setFont(next.getFont().deriveFont(Font.BOLD));
    skip.setName("fillSkip");
    skip.addActionListener(e -> skip());
    queueRow.add(next);
    queueRow.add(skip);
    message.setName("fillMessage");
    queueRow.add(message);
    add(queueRow);
    saveFirst.setName("fillSaveFirst");
    saveFirst.setBackground(new Color(0xfef3c7));
    saveFirstText.setName("fillSaveFirstText");
    saveFirstText.setForeground(new Color(0x111827));
    JButton fillContinue = new JButton("Fill and continue");
    fillContinue.setName("fillSaveFirstFill");
    fillContinue.addActionListener(e -> fill(true));
    JButton draftContinue = new JButton("Save as draft and continue");
    draftContinue.setName("fillSaveFirstDraft");
    draftContinue.addActionListener(e -> saveDraft(true));
    JButton discard = new JButton("Discard");
    discard.setName("fillSaveFirstDiscard");
    discard.addActionListener(e -> discard(true));
    saveFirst.add(saveFirstText);
    saveFirst.add(fillContinue);
    saveFirst.add(draftContinue);
    saveFirst.add(discard);
    saveFirst.setVisible(false);
    add(saveFirst);
    JPanel body =
        new JPanel(new MigLayout("insets 0, gap 8", "[grow 40,fill][grow 60,fill]", "[top]"));
    body.setOpaque(false);
    log.setName("fillLog");
    JScrollPane logScroll = new JScrollPane(log);
    logScroll.setPreferredSize(new java.awt.Dimension(320, 200));
    body.add(logScroll, "growy");
    buildForm();
    body.add(form, "growy");
    add(body, "growy");
    showForm(null);
    refreshQueue();
    loadCategories();
  }

  private static JTextField field(String n) {
    JTextField f = new JTextField(18);
    f.setName(n);
    return f;
  }

  private JPanel stickyBar() {
    JPanel p = new JPanel(new MigLayout("insets 0, gap 4", ""));
    p.setOpaque(false);
    JLabel title = new JLabel("Fill mode");
    title.setFont(title.getFont().deriveFont(Font.BOLD));
    p.add(title, "gapright 8");
    category.setName("fillCategory");
    type.setName("fillType");
    location.setName("fillLocation");
    rackU.setName("fillRackU");
    face.setName("fillFace");
    status.setName("fillStatus");
    javax.swing.DefaultListCellRenderer r =
        new javax.swing.DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public Component getListCellRendererComponent(
              javax.swing.JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            setText(
                switch (v) {
                  case Category c -> c.name();
                  case CategoryType t -> t.name();
                  case Status st -> dev.homelabinv.core.i18n.Labels.of("status", st.db());
                  case null -> " ";
                  default -> v.toString();
                });
            return this;
          }
        };
    category.setRenderer(r);
    type.setRenderer(r);
    status.setRenderer(r);
    status.addItem("(default)");
    for (Status s : Status.values()) {
      status.addItem(s);
    }
    location.putClientProperty("JTextField.placeholderText", "Scan or type a location");
    location.putClientProperty(ScanDispatcher.SCAN_TARGET, true);
    rackU.putClientProperty("JTextField.placeholderText", "U");
    p.add(new JLabel("Category"));
    p.add(category, "wmin 120");
    p.add(type, "wmin 90");
    p.add(pin(FillScan.CATEGORY, "fillPinCategory"));
    p.add(new JLabel("Location"), "gapleft 8");
    p.add(location);
    p.add(rackU);
    p.add(face);
    p.add(pin(FillScan.LOCATION, "fillPinLocation"));
    p.add(new JLabel("Status"), "gapleft 8");
    p.add(status);
    p.add(pin(FillScan.STATUS, "fillPinStatus"));
    JButton stop = new JButton("Stop");
    stop.setName("fillStop");
    stop.setToolTipText("Stop Fill mode (Esc)");
    stop.addActionListener(e -> stop());
    p.add(stop, "gapleft push");
    category.addActionListener(
        e -> {
          if (!updating) {
            Object c = category.getSelectedItem();
            session.sticky(FillScan.CATEGORY, c instanceof Category cat ? cat.id() : null);
            session.sticky(FillScan.TYPE, null);
            loadTypes(c instanceof Category cat ? cat : null);
          }
        });
    type.addActionListener(
        e -> {
          if (!updating) {
            session.sticky(
                FillScan.TYPE, type.getSelectedItem() instanceof CategoryType t ? t.id() : null);
          }
        });
    status.addActionListener(
        e -> {
          if (!updating) {
            session.sticky(
                FillScan.STATUS, status.getSelectedItem() instanceof Status s ? s.db() : null);
          }
        });
    location.addActionListener(e -> typedLocation());
    rackU
        .getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              @Override
              public void insertUpdate(javax.swing.event.DocumentEvent e) {
                stickyU();
              }

              @Override
              public void removeUpdate(javax.swing.event.DocumentEvent e) {
                stickyU();
              }

              @Override
              public void changedUpdate(javax.swing.event.DocumentEvent e) {
                stickyU();
              }
            });
    face.addActionListener(e -> stickyU());
    return p;
  }

  private JCheckBox pin(String key, String n) {
    JCheckBox b = new JCheckBox("Pin", session.pinned(key));
    b.setName(n);
    b.setToolTipText("Keep for every label (unpinned fields clear after each item)");
    b.addActionListener(
        e -> {
          session.pin(key, b.isSelected());
          if (key.equals(FillScan.CATEGORY)) {
            session.pin(FillScan.TYPE, b.isSelected());
          }
        });
    pins.put(key, b);
    return b;
  }

  private void stickyU() {
    if (updating) {
      return;
    }
    String t = rackU.getText().trim();
    Integer u = null;
    try {
      u = t.isEmpty() ? null : Integer.valueOf(t);
    } catch (NumberFormatException e) {
      // not a number yet
    }
    session.sticky(FillScan.RACK_U, u);
    session.sticky(FillScan.RACK_FACE, u == null ? null : face.getSelectedItem());
  }

  private void typedLocation() {
    String t = location.getText().trim();
    if (t.isEmpty()) {
      session.sticky(FillScan.LOCATION, null);
      return;
    }
    Background.run(
        () -> new LocationService(ctx.db()).byCode(t),
        this::setLocation,
        e -> say(false, e.getMessage()));
  }

  private void setLocation(Location l) {
    session.sticky(FillScan.LOCATION, l.id());
    updating = true;
    try {
      location.setText(l.code());
    } finally {
      updating = false;
    }
    say(true, "Location: " + l.code() + " " + l.name());
  }

  private void loadCategories() {
    Background.run(
        () -> new CategoryService(ctx.db()).list(),
        list -> {
          updating = true;
          try {
            category.removeAllItems();
            category.addItem("(none)");
            list.forEach(category::addItem);
            category.setSelectedIndex(0);
          } finally {
            updating = false;
          }
        },
        e -> {});
  }

  private void loadTypes(Category c) {
    updating = true;
    try {
      type.removeAllItems();
      type.addItem("(no type)");
    } finally {
      updating = false;
    }
    if (c == null) {
      return;
    }
    Background.run(
        () ->
            ctx.db()
                .jdbi()
                .withExtension(
                    dev.homelabinv.core.repo.CategoryTypeDao.class, d -> d.forCategory(c.id())),
        list -> {
          updating = true;
          try {
            list.forEach(type::addItem);
          } finally {
            updating = false;
          }
        },
        e -> {});
  }

  private void buildForm() {
    form.setName("fillForm");
    form.setBorder(BorderFactory.createTitledBorder("Fill"));
    code.setName("fillCode");
    code.setFont(code.getFont().deriveFont(Font.BOLD, code.getFont().getSize2D() * 1.4f));
    where.setName("fillWhere");
    form.add(code, "span 2");
    form.add(where, "span 2");
    form.add(new JLabel("Name"));
    form.add(name);
    form.add(new JLabel("Manufacturer"));
    form.add(manufacturer);
    form.add(new JLabel("Model"));
    form.add(model);
    form.add(new JLabel("Serial"));
    form.add(serial);
    form.add(new JLabel("Note"));
    form.add(note);
    customPanel.setOpaque(false);
    form.add(customPanel, "span 2, growx");
    fillButton.setName("fillFill");
    fillButton.setToolTipText("Create the item (Mod+S or Mod+Enter)");
    fillButton.addActionListener(e -> fill(false));
    draftButton.setName("fillDraft");
    draftButton.addActionListener(e -> saveDraft(false));
    discardButton.setName("fillDiscard");
    discardButton.addActionListener(e -> discard(false));
    form.add(fillButton, "span 2, split 3, growx 0");
    form.add(draftButton, "growx 0");
    form.add(discardButton, "growx 0");
    int mod = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
    AbstractAction doFill =
        new AbstractAction() {
          private static final long serialVersionUID = 1L;

          @Override
          public void actionPerformed(java.awt.event.ActionEvent e) {
            if (open != null) {
              fill(false);
            }
          }
        };
    form.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_S, mod), "fillModeFill");
    form.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, mod), "fillModeFill");
    form.getActionMap().put("fillModeFill", doFill);
  }

  // ------------------------------------------------------------------ scans

  /** One scan from the scanner or the scan field. */
  public void handle(String raw) {
    if (stopped) {
      return;
    }
    Background.run(
        () -> new ScanService(ctx.db()).resolve(raw),
        r -> afterResolve(raw, r),
        e -> say(false, e.getMessage()));
  }

  private void afterResolve(String raw, ScanResult r) {
    // quick serial (6.1): a scan that isn't a code goes into the focused text field
    Component focus = focusOwner.get();
    if (open != null
        && (r instanceof ScanResult.Unknown || r instanceof ScanResult.NeverIssued)
        && focus instanceof JTextComponent tc
        && tc.isEditable()
        && javax.swing.SwingUtilities.isDescendingFrom(tc, form)) {
      if (tc.getText().isEmpty()) {
        tc.setText(raw.strip());
      } else {
        tc.replaceSelection(raw.strip());
      }
      Beeper.ok();
      say(true, "Typed into the field: " + raw.strip());
      return;
    }
    if (open != null
        && dirty()
        && r instanceof ScanResult.PendingLabel p
        && !p.code().equals(open.code())) {
      waitingScan = raw;
      saveFirstText.setText("Save " + open.code() + " first?");
      saveFirst.setVisible(true);
      Beeper.error();
      revalidate();
      return;
    }
    scan(raw);
  }

  private void scan(String raw) {
    Background.run(
        () -> session.scan(raw),
        o -> {
          switch (o.kind()) {
            case FORM -> {
              Beeper.ok();
              showForm(o.prefill());
              say(true, o.message());
            }
            case ITEM -> {
              Beeper.ok();
              say(true, o.message());
              addLog(o.message(), null, true);
              hooks.openItem(o.item());
            }
            case LOCATION -> {
              Beeper.ok();
              updating = true;
              try {
                location.setText(o.code());
                rackU.setText("");
              } finally {
                updating = false;
              }
              say(true, o.message());
            }
            default -> {
              Beeper.error();
              say(false, o.message());
              addLog(o.message(), null, false);
            }
          }
          refreshQueue();
        },
        e -> {
          Beeper.error();
          say(false, e.getMessage());
        });
  }

  /** The scan that waited behind "Save … first?", after the choice. */
  private void continueWaiting() {
    saveFirst.setVisible(false);
    String w = waitingScan;
    waitingScan = null;
    if (w != null) {
      scan(w);
    }
    revalidate();
  }

  // ------------------------------------------------------------------ form

  private void showForm(FillScan.Prefill p) {
    open = p;
    initial.clear();
    boolean on = p != null;
    for (JComponent c : List.of(name, manufacturer, model, serial, note)) {
      c.setEnabled(on);
    }
    fillButton.setEnabled(on);
    draftButton.setEnabled(on);
    discardButton.setEnabled(on);
    customPanel.removeAll();
    custom.clear();
    if (!on) {
      code.setText("Scan a pending label");
      where.setText(" ");
      for (JTextField f : List.of(name, manufacturer, model, serial, note)) {
        f.setText("");
      }
      form.revalidate();
      form.repaint();
      return;
    }
    Map<String, Object> f = p.fields();
    code.setText(p.code());
    set(name, f.get("name"));
    set(manufacturer, f.get("manufacturer"));
    set(model, f.get("model"));
    set(serial, f.get("serial_number"));
    set(note, p.note());
    where.setText(whereText(p));
    loadCustom(p);
    form.revalidate();
    form.repaint();
    firstEmpty().requestFocusInWindow();
  }

  private String whereText(FillScan.Prefill p) {
    LabelPoolService.Label l = p.label();
    StringBuilder b = new StringBuilder("From a pending label");
    if (l.printedAt() != null) {
      b.append(" · printed ")
          .append(java.time.LocalDate.ofInstant(l.printedAt(), java.time.ZoneOffset.UTC));
    } else {
      b.append(" · not recorded as printed (Fill marks it printed)");
    }
    if (l.batchNote() != null) {
      b.append(" · batch ").append(l.batchNote());
    }
    return b.toString();
  }

  private void loadCustom(FillScan.Prefill p) {
    Object cat = p.fields().get(FillScan.CATEGORY);
    if (cat == null) {
      return;
    }
    Background.run(
        () -> {
          CategoryService cs = new CategoryService(ctx.db());
          UUID id;
          try {
            id = UUID.fromString(cat.toString());
          } catch (IllegalArgumentException e) {
            id = cs.byName(cat.toString()).id();
          }
          return cs.fields(id);
        },
        defs -> {
          if (open != p) {
            return;
          }
          for (CustomFieldDef d : defs) {
            if (!d.required()) {
              continue;
            }
            JTextField t = field("fillCustom_" + d.key());
            Object v = p.custom().get(d.key());
            set(t, v);
            custom.put(d.key(), t);
            customPanel.add(new JLabel(d.label()));
            customPanel.add(t);
          }
          customPanel.revalidate();
        },
        e -> {});
  }

  private void set(JTextField f, Object v) {
    f.setText(v == null ? "" : v.toString());
    initial.put(f, f.getText());
  }

  private JTextField firstEmpty() {
    for (JTextField f : List.of(name, manufacturer, model, serial)) {
      if (f.getText().isBlank()) {
        return f;
      }
    }
    return name;
  }

  /** True when something was typed since the form opened. */
  boolean dirty() {
    if (open == null) {
      return false;
    }
    for (JTextField f : List.of(name, manufacturer, model, serial, note)) {
      if (!f.getText().equals(initial.getOrDefault(f, ""))) {
        return true;
      }
    }
    for (JTextField f : custom.values()) {
      if (!f.getText().isBlank()) {
        return true;
      }
    }
    return false;
  }

  private Map<String, Object> formFields() {
    Map<String, Object> f = new LinkedHashMap<>(open.fields());
    f.put("name", blank(name.getText()));
    f.put("manufacturer", blank(manufacturer.getText()));
    f.put("model", blank(model.getText()));
    f.put("serial_number", blank(serial.getText()));
    return f;
  }

  private Map<String, Object> formCustom() {
    Map<String, Object> c = new LinkedHashMap<>(open.custom());
    custom.forEach(
        (k, t) -> {
          if (!t.getText().isBlank()) {
            c.put(k, t.getText().strip());
          }
        });
    return c;
  }

  private static String blank(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }

  /** Fill (Mod+S / Mod+Enter): create the item; {@code thenScan}: the waiting scan follows. */
  void fill(boolean thenScan) {
    if (open == null) {
      return;
    }
    String c = open.code();
    Map<String, Object> f = formFields();
    Map<String, Object> cu = formCustom();
    String n = blank(note.getText());
    Background.run(
        () -> session.fill(c, f, cu, List.of(), n),
        r -> {
          Beeper.ok();
          String text = c + " → " + r.item().name() + " ✔";
          say(true, text);
          addLog(text, c, true);
          showForm(null);
          refreshSticky();
          refreshQueue();
          if (thenScan) {
            continueWaiting();
          } else {
            openNextQueued();
          }
        },
        e -> {
          Beeper.error();
          saveFirst.setVisible(false);
          waitingScan = null;
          say(false, e.getMessage());
        });
  }

  /** Save as draft: what was typed stays on the label. */
  void saveDraft(boolean thenScan) {
    if (open == null) {
      return;
    }
    String c = open.code();
    Map<String, Object> f = formFields();
    Map<String, Object> cu = formCustom();
    String n = blank(note.getText());
    Background.run(
        () -> session.saveDraft(c, f, cu, n),
        l -> {
          say(true, c + " saved as draft");
          addLog(c + " saved as draft", null, true);
          showForm(null);
          refreshSticky();
          refreshQueue();
          if (thenScan) {
            continueWaiting();
          } else {
            openNextQueued();
          }
        },
        e -> say(false, e.getMessage()));
  }

  void discard(boolean thenScan) {
    session.discard();
    showForm(null);
    if (thenScan) {
      continueWaiting();
    }
  }

  /** Skip: the next queued label stays pending. */
  void skip() {
    String was = session.next();
    if (was == null) {
      return;
    }
    if (open != null && open.code().equals(was)) {
      showForm(null);
    }
    session.skip();
    addLog(was + " skipped", null, true);
    refreshQueue();
    openNextQueued();
  }

  /** With a queue, the next label opens by itself ("Scan or type the next label" otherwise). */
  private void openNextQueued() {
    String n = session.next();
    if (n == null || open != null) {
      return;
    }
    Background.run(
        () -> session.open(n),
        o -> {
          if (o.kind() == FillScan.Kind.FORM) {
            showForm(o.prefill());
          } else {
            say(false, o.message());
          }
        },
        e -> say(false, e.getMessage()));
  }

  /** Queues labels ("Fill These", "Fill Them Now") and opens the first. */
  public void queue(List<String> codes) {
    session.queue(codes);
    refreshQueue();
    openNextQueued();
  }

  private void refreshQueue() {
    String n = session.next();
    next.setText(n == null ? "Scan or type the next label" : "Next: " + n);
    skip.setVisible(n != null);
  }

  /** Unpinned sticky fields cleared after a label: show that. */
  private void refreshSticky() {
    updating = true;
    try {
      if (session.sticky(FillScan.CATEGORY) == null && category.getItemCount() > 0) {
        category.setSelectedIndex(0);
        type.removeAllItems();
      }
      if (session.sticky(FillScan.LOCATION) == null) {
        location.setText("");
      }
      rackU.setText("");
      if (session.sticky(FillScan.STATUS) == null) {
        status.setSelectedIndex(0);
      }
    } finally {
      updating = false;
    }
  }

  private void addLog(String text, String undoCode, boolean ok) {
    JPanel row = new JPanel(new MigLayout("insets 2 4 2 4, gap 6", "[grow,fill][]"));
    row.setOpaque(false);
    JLabel l = new JLabel(text);
    l.setName("fillLogRow");
    if (!ok) {
      l.setForeground(new Color(0xb91c1c));
    }
    row.add(l);
    if (undoCode != null) {
      JButton undo = new JButton("Undo");
      undo.setName("fillUndo_" + undoCode);
      undo.addActionListener(
          e -> {
            undo.setEnabled(false);
            Background.run(
                () -> session.undo(undoCode),
                x -> {
                  l.setText(undoCode + " undone: waiting to be filled again");
                  row.remove(undo);
                  row.revalidate();
                  say(true, "Fill of " + undoCode + " undone");
                },
                err -> {
                  undo.setEnabled(true);
                  say(false, err.getMessage());
                });
          });
      row.add(undo);
    }
    log.add(row, 0);
    log.revalidate();
    log.repaint();
  }

  private void say(boolean ok, String text) {
    message.setText(text);
    message.setForeground(
        ok ? javax.swing.UIManager.getColor("Label.foreground") : new Color(0xb91c1c));
  }

  /** Stop (Esc): the summary. Called once. */
  public void stop() {
    if (stopped) {
      return;
    }
    stopped = true;
    hooks.stopped(session.summary());
  }

  /** The session (tests). */
  public FillScan session() {
    return session;
  }

  /** The message line (tests). */
  String messageText() {
    return message.getText();
  }

  /** The code the form is open for, or null. */
  String openCode() {
    return open == null ? null : open.code();
  }

  /** Sets the sticky location from a scan elsewhere (the location picker). */
  void location(Location l) {
    setLocation(l);
  }

  /** The texts of the log rows, newest first (tests). */
  List<String> logRows() {
    List<String> out = new ArrayList<>();
    for (Component row : log.getComponents()) {
      if (row instanceof JPanel p
          && p.getComponentCount() > 0
          && p.getComponent(0) instanceof JLabel l) {
        out.add(l.getText());
      }
    }
    return out;
  }
}
