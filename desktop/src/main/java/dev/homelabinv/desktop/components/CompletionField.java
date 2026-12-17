package dev.homelabinv.desktop.components;

import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;

/**
 * A text field that suggests values typed before (FIXES F-07). After the first character and a 150
 * ms pause a list shows up to 8 matches (values starting with the text first, then values
 * containing it, most used first, the matching part bold). The rest of the best match appears after
 * the caret, selected; typing on replaces it. Tab accepts and moves on, → at the end accepts and
 * stays, Enter accepts the highlighted entry, Esc closes the list and keeps only what was typed.
 * Accepting uses the stored spelling ("dell" → "Dell"). A value not seen before shows a small "new"
 * marker. Lists come from a background query, cached for the session per source key.
 *
 * <p>In token mode (tags) only the text after the last comma is completed.
 */
public final class CompletionField extends JTextField {
  private static final long serialVersionUID = 1L;

  /** Most entries in the list. */
  public static final int MAX = 8;

  private static final Map<String, List<String>> CACHE = new ConcurrentHashMap<>();

  private transient Supplier<List<String>> source;
  private String cacheKey;
  private final boolean tokens;
  private volatile List<String> values;
  private final DefaultListModel<String> model = new DefaultListModel<>();
  private final JList<String> list = new HList<>(model);
  private final Timer timer;
  private JWindow popup;
  private boolean completing;
  private boolean showNew = true;
  private boolean userTyped;

  /**
   * @param cacheKey session cache key ("mfr", "model:Dell", "custom:<cat>:<key>"); null: no cache
   * @param source the values, most used first; runs on a background thread
   */
  public CompletionField(String cacheKey, Supplier<List<String>> source) {
    this(cacheKey, source, false);
  }

  public CompletionField(String cacheKey, Supplier<List<String>> source, boolean tokens) {
    this.source = source;
    this.cacheKey = cacheKey;
    this.tokens = tokens;
    // Swing's focus manager takes Tab first; this field handles Tab itself (FIXES F-07 note)
    setFocusTraversalKeysEnabled(false);
    list.setFocusable(false);
    list.setCellRenderer(new Renderer());
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            acceptSelected();
          }
        });
    timer = new Timer(Picker.DELAY_MS, e -> refresh());
    timer.setRepeats(false);
    getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                if (!completing) {
                  timer.restart();
                  boolean typed = userTyped;
                  userTyped = false;
                  SwingUtilities.invokeLater(() -> inline(typed));
                }
                repaint();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                if (!completing) {
                  timer.restart();
                }
                repaint();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {}
            });
    addKeyListener(
        new KeyAdapter() {
          @Override
          public void keyPressed(KeyEvent e) {
            key(e);
          }

          @Override
          public void keyTyped(KeyEvent e) {
            // only real typing completes inline, never a value filled in by code
            userTyped = e.getKeyChar() >= 0x20 && e.getKeyChar() != KeyEvent.VK_DELETE;
          }
        });
    addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent e) {
            hidePopup();
          }
        });
  }

  /** Switches to another list (model narrowed to the manufacturer just typed). */
  public void retarget(String key, Supplier<List<String>> src) {
    if (java.util.Objects.equals(key, cacheKey)) {
      return;
    }
    cacheKey = key;
    source = src;
    values = null;
    repaint();
  }

  /** Forgets every cached list (after a save adds new values). */
  public static void clearCache() {
    CACHE.clear();
  }

  /** Values for the "new" marker and matching; loads once in the background. */
  List<String> values() {
    List<String> v = values;
    if (v != null) {
      return v;
    }
    if (cacheKey != null && CACHE.containsKey(cacheKey)) {
      values = CACHE.get(cacheKey);
      return values;
    }
    return List.of();
  }

  /** Loads the values now (tests, or before the field is shown). */
  public void load() {
    List<String> v = source.get();
    values = v == null ? List.of() : List.copyOf(v);
    if (cacheKey != null) {
      CACHE.put(cacheKey, values);
    }
  }

  private void ensureLoaded(Runnable then) {
    if (values != null || (cacheKey != null && CACHE.containsKey(cacheKey))) {
      values();
      then.run();
      return;
    }
    Background.run(
        () -> {
          load();
          return values;
        },
        v -> then.run(),
        e -> {});
  }

  /** Hides the "new" marker (fields where new values mean nothing special). */
  public void setShowNew(boolean on) {
    showNew = on;
    repaint();
  }

  /** The part being completed: all the text, or the last token in token mode. */
  String current() {
    String t = getText();
    if (!tokens) {
      return t;
    }
    int i = t.lastIndexOf(',');
    return t.substring(i + 1).stripLeading();
  }

  /** Matches for {@code typed}: starts-with first, then contains; source order (most used). */
  public static List<String> matches(List<String> all, String typed, int max) {
    String q = typed.trim().toLowerCase(Locale.ROOT);
    List<String> starts = new ArrayList<>();
    List<String> contains = new ArrayList<>();
    if (q.isEmpty()) {
      return starts;
    }
    for (String v : all) {
      String l = v.toLowerCase(Locale.ROOT);
      if (l.equals(q) && v.length() == typed.trim().length() && starts.isEmpty()) {
        starts.add(v);
      } else if (l.startsWith(q)) {
        starts.add(v);
      } else if (l.contains(q)) {
        contains.add(v);
      }
    }
    starts.addAll(contains);
    return starts.size() > max ? new ArrayList<>(starts.subList(0, max)) : starts;
  }

  /** The stored spelling of {@code typed}, or null when it's new. */
  public String known(String typed) {
    for (String v : values()) {
      if (v.equalsIgnoreCase(typed.trim())) {
        return v;
      }
    }
    return null;
  }

  private void refresh() {
    ensureLoaded(
        () -> {
          String q = current();
          if (q.isBlank() || !isFocusOwner()) {
            hidePopup();
            return;
          }
          List<String> m = matches(values(), q, MAX);
          if (m.isEmpty() || (m.size() == 1 && m.get(0).equalsIgnoreCase(q.trim()))) {
            hidePopup();
          } else {
            show(m);
          }
        });
  }

  /** Typing a character, as a test would (inline completion follows). */
  void typeForTest(String s) {
    for (char c : s.toCharArray()) {
      userTyped = true;
      replaceSelection(String.valueOf(c));
    }
  }

  /** Inline completion: the rest of the best starts-with match after the caret, selected. */
  void inline(boolean typing) {
    if (!typing || getSelectionEnd() != getText().length()) {
      return;
    }
    String q = current();
    if (q.isEmpty()) {
      return;
    }
    for (String v : values()) {
      if (v.length() > q.length()
          && v.toLowerCase(Locale.ROOT).startsWith(q.toLowerCase(Locale.ROOT))) {
        int end = getText().length();
        completing = true;
        try {
          getDocument().insertString(end, v.substring(q.length()), null);
        } catch (BadLocationException e) {
          return;
        } finally {
          completing = false;
        }
        select(end, getText().length());
        return;
      }
    }
  }

  private void show(List<String> m) {
    model.clear();
    m.forEach(model::addElement);
    if (popup == null) {
      popup = new JWindow(SwingUtilities.getWindowAncestor(this));
      popup.setFocusableWindowState(false);
      JScrollPane sp = new JScrollPane(list);
      sp.setBorder(BorderFactory.createLineBorder(Tokens.BORDER.color()));
      popup.add(sp);
    }
    Point p = getLocationOnScreen();
    int row = list.getFontMetrics(list.getFont()).getHeight() + 6;
    popup.setSize(Math.max(getWidth(), 220), Math.min(MAX, model.size()) * row + 6);
    popup.setLocation(p.x, p.y + getHeight());
    list.setSelectedIndex(0);
    popup.setVisible(true);
  }

  private void hidePopup() {
    if (popup != null) {
      popup.setVisible(false);
    }
  }

  public boolean popupShowing() {
    return popup != null && popup.isVisible();
  }

  /** The list rows as shown (tests). */
  public List<String> shown() {
    List<String> out = new ArrayList<>();
    for (int i = 0; i < model.size(); i++) {
      out.add(model.get(i));
    }
    return out;
  }

  /** Replaces the completed part with {@code v} (the stored spelling). */
  void accept(String v) {
    completing = true;
    try {
      if (tokens) {
        String t = getText();
        int i = t.lastIndexOf(',');
        setText((i < 0 ? "" : t.substring(0, i + 1) + " ") + v);
      } else {
        setText(v);
      }
    } finally {
      completing = false;
    }
    setCaretPosition(getText().length());
    hidePopup();
  }

  private void acceptSelected() {
    String v = list.getSelectedValue();
    if (v != null) {
      accept(v);
    }
  }

  /** Accepts the inline part (and fixes the spelling of an exact match). */
  private void acceptInline() {
    if (getSelectionStart() != getSelectionEnd() && getSelectionEnd() == getText().length()) {
      setCaretPosition(getText().length());
    }
    String k = known(current());
    if (k != null && !k.equals(current())) {
      accept(k);
    }
    hidePopup();
  }

  void key(KeyEvent e) {
    boolean open = popupShowing();
    switch (e.getKeyCode()) {
      case KeyEvent.VK_TAB -> {
        if (open && list.getSelectedIndex() >= 0 && getSelectionStart() == getSelectionEnd()) {
          acceptSelected();
        } else {
          acceptInline();
        }
        if (e.isShiftDown()) {
          transferFocusBackward();
        } else {
          transferFocus();
        }
        e.consume();
      }
      case KeyEvent.VK_RIGHT -> {
        if (getSelectionStart() != getSelectionEnd() && getSelectionEnd() == getText().length()) {
          acceptInline();
          e.consume();
        }
      }
      case KeyEvent.VK_DOWN -> {
        if (open) {
          list.setSelectedIndex(Math.min(model.size() - 1, list.getSelectedIndex() + 1));
          e.consume();
        }
      }
      case KeyEvent.VK_UP -> {
        if (open) {
          list.setSelectedIndex(Math.max(0, list.getSelectedIndex() - 1));
          e.consume();
        }
      }
      case KeyEvent.VK_ENTER -> {
        if (open && list.getSelectedIndex() >= 0) {
          acceptSelected();
          e.consume();
        }
      }
      case KeyEvent.VK_ESCAPE -> {
        timer.stop();
        if (getSelectionStart() != getSelectionEnd() && getSelectionEnd() == getText().length()) {
          completing = true;
          try {
            replaceSelection("");
          } finally {
            completing = false;
          }
        }
        if (open) {
          hidePopup();
          e.consume();
        }
      }
      default -> {}
    }
  }

  @Override
  protected void paintComponent(Graphics g) {
    super.paintComponent(g);
    String q = current().trim();
    if (!showNew
        || q.isEmpty()
        || values == null && (cacheKey == null || !CACHE.containsKey(cacheKey))) {
      return;
    }
    if (known(q) == null && getSelectionStart() == getSelectionEnd()) {
      Graphics2D g2 = (Graphics2D) g.create();
      g2.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g2.setFont(Ui.secondary());
      g2.setColor(Tokens.ACCENT.color());
      String s = "new";
      int w = g2.getFontMetrics().stringWidth(s);
      g2.drawString(
          s,
          getWidth() - getInsets().right - w - 2,
          (getHeight() + g2.getFontMetrics().getAscent()) / 2 - 2);
      g2.dispose();
    }
  }

  /** Whether the current value would be new (tests). */
  public boolean isNewValue() {
    String q = current().trim();
    return !q.isEmpty() && known(q) == null;
  }

  /** Bold for the matched part. */
  final class Renderer extends DefaultListCellRenderer {
    private static final long serialVersionUID = 1L;

    @Override
    public Component getListCellRendererComponent(
        JList<?> l, Object v, int index, boolean selected, boolean focus) {
      super.getListCellRendererComponent(l, v, index, selected, focus);
      String s = String.valueOf(v);
      String q = current().trim();
      int i = s.toLowerCase(Locale.ROOT).indexOf(q.toLowerCase(Locale.ROOT));
      if (i >= 0 && !q.isEmpty()) {
        setText(
            "<html>"
                + Picker.esc(s.substring(0, i))
                + "<b>"
                + Picker.esc(s.substring(i, i + q.length()))
                + "</b>"
                + Picker.esc(s.substring(i + q.length()))
                + "</html>");
      }
      setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
      return this;
    }
  }
}
