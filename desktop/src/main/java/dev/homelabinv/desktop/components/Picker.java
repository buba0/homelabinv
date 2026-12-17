package dev.homelabinv.desktop.components;

import dev.homelabinv.desktop.scan.ScanDispatcher;
import dev.homelabinv.desktop.ui.Icons;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import java.awt.Component;
import java.awt.Font;
import java.awt.Point;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.border.Border;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.miginfocom.swing.MigLayout;

/**
 * A field that picks one item, location or category (FIXES F-05) instead of a typed tag or code.
 * Typing shows up to 8 suggestions after 150 ms from a background query; ↑/↓ move, Enter picks, Esc
 * closes the list, Tab picks the highlighted (or first) suggestion and moves on. The picked value
 * shows as a token with ✕ to clear; the value is the object (its id), never the typed text. "…" or
 * F4 opens a browse window. A scanned code picks directly. Leaving the field with text that matches
 * nothing shows "No item HL-000999" and {@link #valid()} is false until it is fixed or cleared.
 *
 * <p>Configured by a {@link Spec}; {@link Pickers} builds the item, location and category ones.
 */
public final class Picker<T> extends JPanel {
  private static final long serialVersionUID = 1L;

  /** How a picker finds, shows and restricts its values. */
  public static final class Spec<T> {
    /** "item", "location", "category": used in messages. */
    String noun = "item";

    /** Suggestions for the typed text; runs on a background thread. */
    Function<String, List<T>> search = q -> List.of();

    /** The value whose tag / code / name is exactly the text, or null; may run on the EDT. */
    Function<String, T> exact = q -> null;

    Function<T, UUID> id = t -> null;
    Function<T, String> token = String::valueOf;
    Function<T, String> second = t -> "";
    Function<T, String> icon = t -> "item";

    /** What this use offers; runs on a background thread too. */
    Predicate<T> allow = t -> true;

    /** Why something is not offered, e.g. "not itself or its parts". */
    String whyNot;

    /** Opens the browse window; returns the picked value or null. */
    Function<Picker<T>, T> browse;

    /**
     * The code a scan of this value would give (tag, location code); lets Enter prefer the row
     * whose code is exactly the typed text without another query. Null: use {@link #exact}.
     */
    Function<T, String> code;

    /** Rows offered by ↓ in an empty field (recent codes, unracked items); background thread. */
    java.util.function.Supplier<List<T>> empty;

    /**
     * Free-text mode (the scan bar, the audit field): typed text that matches nothing is not an
     * error, and Enter with no suggestion chosen hands the raw text to this consumer (a scan of an
     * unknown tag can still be claimed). Picking a suggestion fires the change listeners as usual.
     */
    Consumer<String> freeText;

    /**
     * FIXES F-06: creates a value from the typed text (a dialog; null when cancelled). The list
     * then ends with "+ New location…" and, when the text matches nothing, "Create location "Shelf
     * 3"…".
     */
    Function<String, T> create;

    public Spec<T> noun(String n) {
      noun = n;
      return this;
    }

    public Spec<T> search(Function<String, List<T>> f) {
      search = f;
      return this;
    }

    public Spec<T> exact(Function<String, T> f) {
      exact = f;
      return this;
    }

    public Spec<T> id(Function<T, UUID> f) {
      id = f;
      return this;
    }

    public Spec<T> token(Function<T, String> f) {
      token = f;
      return this;
    }

    public Spec<T> second(Function<T, String> f) {
      second = f;
      return this;
    }

    public Spec<T> icon(Function<T, String> f) {
      icon = f;
      return this;
    }

    public Spec<T> allow(Predicate<T> p, String why) {
      allow = p;
      whyNot = why;
      return this;
    }

    public Spec<T> browse(Function<Picker<T>, T> f) {
      browse = f;
      return this;
    }

    public Spec<T> code(Function<T, String> f) {
      code = f;
      return this;
    }

    public Spec<T> empty(java.util.function.Supplier<List<T>> f) {
      empty = f;
      return this;
    }

    public Spec<T> create(Function<String, T> f) {
      create = f;
      return this;
    }

    public Spec<T> freeText(Consumer<String> f) {
      freeText = f;
      return this;
    }
  }

  /** Most suggestions shown. */
  public static final int MAX = 8;

  /** Delay after the last key before searching. */
  public static final int DELAY_MS = 150;

  private final Spec<T> spec;
  private final JTextField field = new JTextField(18);
  private final JButton clear = new JButton(Icons.get("close", 12));
  private final JButton browse = new JButton("…");
  private final JLabel error = new JLabel();
  private final DefaultListModel<Object> model = new DefaultListModel<>();
  private final JList<Object> list = new HList<>(model);
  private final Timer timer;
  private final List<Consumer<T>> listeners = new ArrayList<>();
  private final Border normalBorder;
  private JWindow popup;
  private SwingWorker<List<Object>, Void> running;
  private T value;
  private boolean setting;
  private boolean enterSubmits;

  /** Free-text mode: whether ↑/↓ chose a row since the list opened (Enter then takes it). */
  private boolean navigated;

  /** A line in the list saying how many matches this use leaves out, and why. */
  record Hidden(String text) {}

  /** FIXES F-06: a list row that creates a value; {@code typed} prefills the dialog. */
  record Create(String text, String typed) {}

  /**
   * {@code name} names the parts for tests: the field is {@code <name>Pick}, the list {@code
   * <name>Suggestions}, the buttons {@code <name>Clear} and {@code <name>Browse}.
   */
  public Picker(String name, Spec<T> spec) {
    super(new MigLayout("insets 0, gap 2, hidemode 3", "[grow,fill][][]", "[]0[]"));
    this.spec = spec;
    setOpaque(false);
    setName(name + "Picker");
    field.setName(name + "Pick");
    field.putClientProperty(ScanDispatcher.SCAN_TARGET, true);
    field.putClientProperty(
        "JTextField.placeholderText",
        switch (spec.noun) {
          case "location" -> "Type a code or name, or scan";
          case "category" -> "Type a category name";
          case "item or location" -> "Type or scan a tag, location code, serial or MAC";
          default -> "Type a tag, name or serial, or scan";
        });
    field.getAccessibleContext().setAccessibleName("Pick " + spec.noun);
    normalBorder = field.getBorder();
    Ui.named(clear, "Clear");
    clear.setName(name + "Clear");
    clear.setFocusable(false);
    clear.setVisible(false);
    clear.addActionListener(e -> clearValue());
    Ui.named(browse, "Browse " + spec.noun + "s (F4)");
    browse.setName(name + "Browse");
    browse.setFocusable(false);
    browse.setVisible(spec.browse != null);
    browse.addActionListener(e -> openBrowse());
    error.setForeground(Tokens.DANGER.color());
    error.setFont(Ui.secondary());
    error.setName(name + "Error");
    error.setVisible(false);
    add(field);
    add(clear);
    add(browse, "wrap");
    add(error, "span 3");
    list.setName(name + "Suggestions");
    list.setFocusable(false);
    list.setCellRenderer(new Renderer());
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            pickSelected();
          }
        });
    timer = new Timer(DELAY_MS, e -> search());
    timer.setRepeats(false);
    field.setFocusTraversalKeysEnabled(false); // Tab is handled in key(): pick, then move on
    field
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                typed();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                typed();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {}
            });
    field.addKeyListener(
        new KeyAdapter() {
          @Override
          public void keyPressed(KeyEvent e) {
            key(e);
          }
        });
    field.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent e) {
            if (e.isTemporary()) {
              return;
            }
            Timer t = new Timer(200, x -> hidePopup());
            t.setRepeats(false);
            t.start();
            resolveTyped();
          }
        });
  }

  // ------------------------------------------------------------------ value

  public T value() {
    return value;
  }

  public UUID valueId() {
    return value == null ? null : spec.id.apply(value);
  }

  /** Sets the value (null clears it) without firing a search. */
  public void setValue(T v) {
    value = v;
    setting = true;
    try {
      field.setText(v == null ? "" : spec.token.apply(v));
      field.setCaretPosition(0);
    } finally {
      setting = false;
    }
    field.setFont(field.getFont().deriveFont(v == null ? Font.PLAIN : Font.BOLD));
    field.setToolTipText(v == null ? null : spec.second.apply(v));
    clear.setVisible(v != null && field.isEnabled());
    showError(null);
    hidePopup();
    listeners.forEach(l -> l.accept(v));
  }

  public void clearValue() {
    setValue(null);
    field.requestFocusInWindow();
  }

  /** Rows that ↓ offers in an empty field (filtered by this use's restriction). */
  public void offerWhenEmpty(java.util.function.Supplier<List<T>> rows) {
    spec.empty = rows;
  }

  /** Called with the new value (or null) whenever it changes. */
  public void onChange(Consumer<T> l) {
    listeners.add(l);
  }

  /** The text typed, when nothing is picked. */
  public String typedText() {
    return value == null ? field.getText().trim() : "";
  }

  /** Empty, or a value picked. False while unmatched text is in the field. */
  public boolean valid() {
    return value != null || field.getText().isBlank();
  }

  /**
   * For Save buttons: picks the value whose tag / code is exactly the typed text, if nothing is
   * picked yet. Shows "No item …" when nothing matches. Returns {@link #valid()}.
   */
  public boolean resolveTyped() {
    String t = field.getText().trim();
    if (value != null || t.isEmpty() || spec.freeText != null) {
      return true;
    }
    T hit = spec.exact.apply(t);
    if (hit != null && spec.allow.test(hit)) {
      setValue(hit);
      return true;
    }
    showError(
        hit == null
            ? "No " + spec.noun + " " + t
            : spec.token.apply(hit)
                + " can't be picked here"
                + (spec.whyNot == null ? "" : " (" + spec.whyNot + ")"));
    return false;
  }

  /**
   * When true, Enter on typed text picks it and then lets the dialog's default button run (the Move
   * dialog: scan, Enter, done). By default Enter only picks.
   */
  public void setEnterSubmits(boolean on) {
    enterSubmits = on;
  }

  public JTextField field() {
    return field;
  }

  public JList<Object> suggestions() {
    return list;
  }

  /** The suggestion rows as shown: "token | second line", or the "not shown" note (tests). */
  @SuppressWarnings("unchecked")
  public List<String> shownLines() {
    List<String> out = new ArrayList<>();
    for (int i = 0; i < model.size(); i++) {
      Object o = model.get(i);
      out.add(
          o instanceof Hidden h
              ? h.text()
              : o instanceof Create c
                  ? c.text()
                  : spec.token.apply((T) o) + " | " + spec.second.apply((T) o));
    }
    return out;
  }

  public boolean popupShowing() {
    return popup != null && popup.isVisible();
  }

  public String errorText() {
    return error.isVisible() ? error.getText() : null;
  }

  @Override
  public void setEnabled(boolean on) {
    super.setEnabled(on);
    field.setEnabled(on);
    browse.setEnabled(on);
    clear.setVisible(on && value != null);
  }

  @Override
  public boolean requestFocusInWindow() {
    return field.requestFocusInWindow();
  }

  private void showError(String text) {
    boolean on = text != null;
    error.setText(on ? text : "");
    error.setVisible(on);
    field.setBorder(
        on
            ? BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Tokens.DANGER.color(), 1),
                BorderFactory.createEmptyBorder(2, 4, 2, 4))
            : normalBorder);
    revalidate();
  }

  // ------------------------------------------------------------------ typing and suggestions

  private void typed() {
    if (setting) {
      return;
    }
    if (value != null) {
      // typing over a token starts a new search
      value = null;
      field.setFont(field.getFont().deriveFont(Font.PLAIN));
      clear.setVisible(false);
      listeners.forEach(l -> l.accept(null));
    }
    showError(null);
    timer.restart();
  }

  private void search() {
    String q = field.getText().trim();
    if (running != null) {
      running.cancel(true);
    }
    if (q.isEmpty() || value != null) {
      hidePopup();
      return;
    }
    running =
        Background.run(
            () -> suggestionsFor(q),
            rows -> {
              if (q.equals(field.getText().trim()) && value == null && field.isShowing()) {
                showPopup(rows);
              }
            },
            e -> {});
  }

  /** The list rows for {@code q}: up to {@link #MAX} allowed values, then a "hidden" line. */
  List<Object> suggestionsFor(String q) {
    List<Object> out = new ArrayList<>();
    int hidden = 0;
    for (T t : spec.search.apply(q)) {
      if (!spec.allow.test(t)) {
        hidden++;
      } else if (out.size() < MAX) {
        out.add(t);
      }
    }
    if (hidden > 0 && spec.whyNot != null) {
      out.add(new Hidden(hidden + " not shown: " + spec.whyNot));
    }
    if (spec.create != null) {
      String t = q.trim();
      boolean exact = !t.isEmpty() && spec.exact.apply(t) != null;
      if (!t.isEmpty() && !exact) {
        out.add(new Create("Create " + spec.noun + " \"" + t + "\"…", t));
      }
      out.add(new Create("+ New " + spec.noun + "…", ""));
    }
    return out;
  }

  private void showPopup(List<Object> rows) {
    model.clear();
    if (rows.isEmpty() || rows.stream().allMatch(r -> r instanceof Create)) {
      model.addElement(new Hidden("No " + spec.noun + " matches"));
    }
    rows.forEach(model::addElement);
    if (popup == null) {
      popup = new JWindow(SwingUtilities.getWindowAncestor(this));
      popup.setFocusableWindowState(false);
      popup.setName(getName() + "Popup");
      JScrollPane sp = new JScrollPane(list);
      sp.setBorder(BorderFactory.createLineBorder(Tokens.BORDER.color()));
      popup.add(sp);
    }
    Point p = field.getLocationOnScreen();
    int row = Math.max(36, list.getFontMetrics(list.getFont()).getHeight() * 2 + 10);
    popup.setSize(Math.max(field.getWidth(), 380), Math.min(9, model.size()) * row + 6);
    popup.setLocation(p.x, p.y + field.getHeight());
    // free-text mode preselects nothing: Enter sends what was typed unless ↑/↓ chose a row
    navigated = false;
    list.setSelectedIndex(
        spec.freeText != null || model.get(0) instanceof Hidden || model.get(0) instanceof Create
            ? -1
            : 0);
    popup.setVisible(true);
  }

  private void hidePopup() {
    if (popup != null) {
      popup.setVisible(false);
    }
  }

  private void step(int d) {
    int n = model.size();
    if (n == 0) {
      return;
    }
    int i = list.getSelectedIndex();
    for (int k = 0; k < n; k++) {
      i = Math.floorMod(i + d, n);
      if (!(model.get(i) instanceof Hidden)) {
        navigated = true;
        list.setSelectedIndex(i);
        list.ensureIndexIsVisible(i);
        return;
      }
    }
  }

  @SuppressWarnings("unchecked")
  private void pickSelected() {
    Object o = list.getSelectedValue();
    if (o instanceof Create c) {
      runCreate(c.typed());
    } else if (o != null && !(o instanceof Hidden)) {
      setValue((T) o);
    }
  }

  /** Opens the create dialog; the new value goes straight into the field (FIXES F-06). */
  public void runCreate(String typed) {
    if (spec.create == null) {
      return;
    }
    hidePopup();
    T made = spec.create.apply(typed);
    if (made != null) {
      setValue(made);
    }
    field.requestFocusInWindow();
  }

  Spec<T> spec() {
    return spec;
  }

  /** Turns creating off for this use. */
  public void noCreate() {
    spec.create = null;
  }

  /** Whether this picker can create values (tests). */
  public boolean canCreate() {
    return spec.create != null;
  }

  void key(KeyEvent e) {
    boolean open = popupShowing();
    switch (e.getKeyCode()) {
      case KeyEvent.VK_TAB -> {
        tabPick(open);
        if (e.isShiftDown()) {
          field.transferFocusBackward();
        } else {
          field.transferFocus();
        }
        e.consume();
      }
      case KeyEvent.VK_DOWN -> {
        if (open) {
          step(1);
        } else if (field.getText().isBlank() && spec.empty != null) {
          showEmpty();
        } else {
          timer.stop();
          search();
        }
        e.consume();
      }
      case KeyEvent.VK_UP -> {
        if (open) {
          step(-1);
          e.consume();
        }
      }
      case KeyEvent.VK_ESCAPE -> {
        // a search still running must not reopen the list after Esc
        timer.stop();
        if (running != null) {
          running.cancel(true);
        }
        if (open) {
          hidePopup();
          e.consume();
        }
      }
      case KeyEvent.VK_F4 -> {
        openBrowse();
        e.consume();
      }
      case KeyEvent.VK_ENTER -> {
        if (spec.freeText != null) {
          freeEnter(open);
          e.consume();
        } else if (open && list.getSelectedIndex() >= 0 && pickCodeMatch()) {
          e.consume();
        } else if (open && list.getSelectedIndex() >= 0 && !exactTyped()) {
          pickSelected();
          e.consume();
        } else if (value == null && !field.getText().isBlank()) {
          // a scan or a typed exact code: pick it; Enter goes on to Save only when asked to
          timer.stop();
          boolean ok = resolveTyped();
          if (!ok || !enterSubmits) {
            e.consume();
          }
        }
      }
      default -> {}
    }
  }

  /**
   * Free-text Enter: the row chosen in the list (or the row whose code is exactly the text), else
   * the raw text for the consumer. A fast scan never opens the list, so it always goes raw.
   */
  private void freeEnter(boolean open) {
    timer.stop();
    if (running != null) {
      running.cancel(true);
    }
    if (open && (pickCodeMatch() || (navigated && pickChosen()))) {
      return;
    }
    String t = field.getText().trim();
    hidePopup();
    if (value == null && !t.isEmpty()) {
      spec.freeText.accept(t);
    }
  }

  @SuppressWarnings("unchecked")
  private boolean pickChosen() {
    Object o = list.getSelectedValue();
    if (o == null || o instanceof Hidden) {
      return false;
    }
    if (o instanceof Create c) {
      runCreate(c.typed());
      return true;
    }
    setValue((T) o);
    return true;
  }

  /** Picks the shown row whose code is exactly the typed text (no query); false if none. */
  @SuppressWarnings("unchecked")
  private boolean pickCodeMatch() {
    if (spec.code == null) {
      return false;
    }
    String t = field.getText().trim();
    for (int i = 0; i < model.size(); i++) {
      Object o = model.get(i);
      if (!(o instanceof Hidden)
          && !(o instanceof Create)
          && t.equalsIgnoreCase(spec.code.apply((T) o))) {
        setValue((T) o);
        return true;
      }
    }
    return false;
  }

  /**
   * Tab with text typed and nothing picked: the exact code if it is one, else the highlighted
   * suggestion, else the first one. When the list hasn't appeared yet (typed fast), the search runs
   * now and its first row is picked if the text is still the same.
   */
  @SuppressWarnings("unchecked")
  void tabPick(boolean open) {
    String t = field.getText().trim();
    if (value != null || t.isEmpty() || spec.freeText != null) {
      return;
    }
    T exact = spec.exact.apply(t);
    if (exact != null && spec.allow.test(exact)) {
      setValue(exact);
      return;
    }
    if (open) {
      if (pickCodeMatch()) {
        return;
      }
      Object sel = list.getSelectedValue();
      if (sel != null && !(sel instanceof Hidden) && !(sel instanceof Create)) {
        setValue((T) sel);
        return;
      }
      T first = firstPickable(model);
      if (first != null) {
        setValue(first);
        return;
      }
    }
    timer.stop();
    if (running != null) {
      running.cancel(true);
    }
    hidePopup();
    running =
        Background.run(
            () -> suggestionsFor(t),
            rows -> {
              T first = firstPickable(rows);
              if (first != null && value == null && t.equals(field.getText().trim())) {
                setValue(first);
              }
            },
            e -> {});
  }

  @SuppressWarnings("unchecked")
  private T firstPickable(Iterable<?> rows) {
    for (Object o : rows) {
      if (!(o instanceof Hidden) && !(o instanceof Create)) {
        return (T) o;
      }
    }
    return null;
  }

  @SuppressWarnings("unchecked")
  private T firstPickable(DefaultListModel<Object> m) {
    return firstPickable(java.util.Collections.list(m.elements()));
  }

  /** ↓ in an empty field: the use's own starting rows (recent codes, unracked items). */
  private void showEmpty() {
    if (running != null) {
      running.cancel(true);
    }
    running =
        Background.run(
            this::emptyRows,
            rows -> {
              if (field.getText().isBlank() && value == null && field.isShowing()) {
                if (rows.isEmpty()) {
                  hidePopup();
                } else {
                  showPopup(rows);
                }
              }
            },
            e -> {});
  }

  /** Rows for ↓ in an empty field (tests). */
  List<Object> emptyRows() {
    List<Object> out = new ArrayList<>();
    if (spec.empty != null) {
      for (T t : spec.empty.get()) {
        if (spec.allow.test(t) && out.size() < MAX) {
          out.add(t);
        }
      }
    }
    return out;
  }

  /** Shows {@code rows} as if typed (tests; the picker must be showing). */
  void showRowsForTest(List<Object> rows) {
    showPopup(rows);
  }

  /** ↓ while the list is open (tests). */
  void stepForTest() {
    step(1);
  }

  /** True when the typed text is exactly a value's tag / code (a scan beats the list). */
  private boolean exactTyped() {
    String t = field.getText().trim();
    return !t.isEmpty() && spec.exact.apply(t) != null;
  }

  private void openBrowse() {
    if (spec.browse == null || !field.isEnabled()) {
      return;
    }
    hidePopup();
    T picked = spec.browse.apply(this);
    if (picked != null) {
      setValue(picked);
    }
    field.requestFocusInWindow();
  }

  /** Two lines: icon, bold token, then the second line in grey. */
  final class Renderer extends DefaultListCellRenderer {
    private static final long serialVersionUID = 1L;

    @Override
    @SuppressWarnings("unchecked")
    public Component getListCellRendererComponent(
        JList<?> l, Object v, int index, boolean selected, boolean focus) {
      super.getListCellRendererComponent(l, "", index, selected, focus);
      setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
      if (v instanceof Create c) {
        setIcon(Icons.get("plus", 20));
        setText("<html><b>" + esc(c.text()) + "</b></html>");
        if (!selected) {
          setForeground(Tokens.ACCENT.color());
        }
        return this;
      }
      if (v instanceof Hidden h) {
        setIcon(null);
        setText("<html><i>" + esc(h.text()) + "</i></html>");
        setForeground(Tokens.MUTED_TEXT.color());
        return this;
      }
      T t = (T) v;
      setIcon(Icons.get(spec.icon.apply(t), 20));
      String grey = selected ? "" : " color='#" + hex(Tokens.MUTED_TEXT.color()) + "'";
      setText(
          "<html><b>"
              + esc(spec.token.apply(t))
              + "</b><br><span"
              + grey
              + ">"
              + esc(spec.second.apply(t))
              + "</span></html>");
      return this;
    }
  }

  static String hex(java.awt.Color c) {
    return String.format("%06x", c.getRGB() & 0xffffff);
  }

  static String esc(String s) {
    return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }
}
