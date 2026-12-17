package dev.homelabinv.desktop.filter;

import dev.homelabinv.core.filter.Field;
import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.util.Background;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.AbstractAction;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JWindow;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;

/**
 * Suggestions under the filter field (FILTERS.md 6.4): field names (`sta` → `status:`), values
 * after a colon (statuses, locations and categories by name, yes/no, relative dates) and recent
 * filters. Values appear by themselves after a colon; ↓ opens the list anywhere. Tab or Enter
 * accepts the selected row; with nothing selected Enter applies the filter.
 */
final class FilterSuggest {
  private static final int MAX = 15;

  private final AppContext ctx;
  private final FilterBar bar;
  private final JTextField text;
  private JWindow popup;
  private final JScrollPane scroll;
  private final DefaultListModel<Item> model = new DefaultListModel<>();
  private final JList<Item> list = new JList<>(model);
  private int gen;

  /** One suggestion: what it shows, what replaces [from, to) of the text. */
  record Item(String show, String insert, int from, int to, boolean field) {
    @Override
    public String toString() {
      return show;
    }
  }

  FilterSuggest(AppContext ctx, FilterBar bar) {
    this.ctx = ctx;
    this.bar = bar;
    this.text = bar.textField();
    list.setName("filterSuggestList");
    list.setFocusable(false);
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setVisibleRowCount(10);
    scroll = new JScrollPane(list);
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            int i = list.locationToIndex(e.getPoint());
            if (i >= 0) {
              accept(model.get(i));
            }
          }
        });
    key(KeyEvent.VK_DOWN, "hlinv.suggestDown", () -> move(1, true));
    key(KeyEvent.VK_UP, "hlinv.suggestUp", () -> move(-1, false));
    text.setFocusTraversalKeysEnabled(false);
    key(
        KeyEvent.VK_TAB,
        "hlinv.suggestTab",
        () -> {
          if (visible()) {
            if (list.getSelectedIndex() < 0 && !model.isEmpty()) {
              list.setSelectedIndex(0);
            }
            acceptSelected();
          } else {
            text.transferFocus();
          }
        });
    text.getInputMap(JComponent.WHEN_FOCUSED)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_TAB, KeyEvent.SHIFT_DOWN_MASK), "hlinv.back");
    text.getActionMap()
        .put(
            "hlinv.back",
            new AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(ActionEvent e) {
                text.transferFocusBackward();
              }
            });
    text.addFocusListener(
        new java.awt.event.FocusAdapter() {
          @Override
          public void focusLost(java.awt.event.FocusEvent e) {
            hide();
          }
        });
  }

  private void key(int code, String name, Runnable r) {
    text.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(code, 0), name);
    text.getActionMap()
        .put(
            name,
            new AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(ActionEvent e) {
                r.run();
              }
            });
  }

  boolean visible() {
    return popup != null && popup.isVisible();
  }

  void hide() {
    if (popup != null) {
      popup.setVisible(false);
    }
  }

  /** The rows shown now (tests). */
  List<String> shown() {
    List<String> out = new ArrayList<>();
    for (int i = 0; i < model.size(); i++) {
      out.add(model.get(i).show());
    }
    return out;
  }

  /** After typing: values pop up by themselves after a colon; otherwise the list follows. */
  void typed() {
    javax.swing.SwingUtilities.invokeLater(
        () -> {
          Token t = token();
          if (t.colon() >= 0) {
            compute(false);
          } else if (visible()) {
            compute(true);
          }
        });
  }

  private void move(int d, boolean open) {
    if (!visible()) {
      if (open) {
        compute(true);
      }
      return;
    }
    int i = list.getSelectedIndex() + d;
    if (i >= 0 && i < model.size()) {
      list.setSelectedIndex(i);
      list.ensureIndexIsVisible(i);
    } else if (i < 0) {
      list.clearSelection();
    }
  }

  /** Accepts the selected row; false when none is selected. */
  boolean acceptSelected() {
    Item it = list.getSelectedValue();
    if (!visible() || it == null) {
      return false;
    }
    accept(it);
    return true;
  }

  private void accept(Item it) {
    String s = text.getText();
    int from = Math.max(0, Math.min(it.from(), s.length()));
    int to = Math.max(from, Math.min(it.to(), s.length()));
    String n = s.substring(0, from) + it.insert() + s.substring(to);
    hide();
    text.setText(n);
    text.setCaretPosition(Math.min(n.length(), from + it.insert().length()));
    if (it.field()) {
      compute(false); // straight on to the values
    }
  }

  /** The word under the caret. */
  record Token(int start, int end, String text, int colon) {}

  Token token() {
    String s = text.getText();
    int caret = Math.min(text.getCaretPosition(), s.length());
    int start = caret;
    boolean quoted = false;
    for (int i = 0; i < caret; i++) {
      if (s.charAt(i) == '"') {
        quoted = !quoted;
      }
    }
    while (start > 0) {
      char c = s.charAt(start - 1);
      if (!quoted && (Character.isWhitespace(c) || c == '(')) {
        break;
      }
      if (c == '"') {
        quoted = !quoted;
      }
      start--;
    }
    String t = s.substring(start, caret);
    int colon = -1;
    for (int i = 0; i < t.length(); i++) {
      char c = t.charAt(i);
      if (c == ':' || c == '=' || c == '<' || c == '>') {
        colon = i;
        break;
      }
    }
    return new Token(start, caret, t, colon);
  }

  private void compute(boolean explicit) {
    Token t = token();
    FieldRegistry reg = bar.registry();
    int g = ++gen;
    if (t.colon() < 0) {
      List<Item> items = new ArrayList<>();
      String w = t.text().toLowerCase(Locale.ROOT);
      boolean neg = w.startsWith("-");
      String q = neg ? w.substring(1) : w;
      if (!q.isEmpty()) {
        for (Field f : reg.fields()) {
          if (f.type() == Type.WORDS) {
            continue;
          }
          for (String n : f.names()) {
            if (n.toLowerCase(Locale.ROOT).startsWith(q) && items.size() < MAX) {
              items.add(
                  new Item(
                      n + ":   " + f.label(),
                      (neg ? "-" : "") + n + ":",
                      t.start(),
                      t.end(),
                      true));
              break;
            }
          }
        }
      } else if (explicit) {
        for (String r : bar.recent()) {
          items.add(new Item("Recent: " + r, r, 0, text.getText().length(), false));
        }
        for (Field f : reg.fields()) {
          if (f.type() != Type.WORDS && items.size() < MAX) {
            items.add(
                new Item(
                    f.shortName() + ":   " + f.label(),
                    f.shortName() + ":",
                    t.start(),
                    t.end(),
                    true));
          }
        }
      }
      show(items);
      return;
    }
    String name = t.text().substring(0, t.colon());
    if (name.startsWith("-")) {
      name = name.substring(1);
    }
    String after = t.text().substring(t.colon() + 1);
    while (!after.isEmpty() && "=<>".indexOf(after.charAt(0)) >= 0) {
      after = after.substring(1);
    }
    int comma = after.lastIndexOf(',');
    String partial = comma < 0 ? after : after.substring(comma + 1);
    int from = t.end() - partial.length();
    String p = partial.replace("\"", "").toLowerCase(Locale.ROOT);
    String nm = name.toLowerCase(Locale.ROOT);
    if (nm.equals("has") || nm.equals("no")) {
      List<Item> items = new ArrayList<>();
      for (Field f : reg.fields()) {
        if (f.type() == Type.EXISTS && f.key().startsWith("has_")) {
          String k = f.key().substring(4);
          if (k.startsWith(p)) {
            items.add(new Item(k + "   " + f.label(), k, from, t.end(), false));
          }
        }
      }
      show(items);
      return;
    }
    Field f = reg.byName(name).orElse(null);
    if (f == null) {
      hide();
      return;
    }
    if (f.type() == Type.YESNO) {
      show(fixed(List.of("yes", "no"), p, from, t.end()));
      return;
    }
    if (f.type() == Type.DATE) {
      show(
          fixed(
              List.of("today", "last7d", "last30d", "next30d", "next90d", ">180d", "none", "any"),
              p,
              from,
              t.end()));
      return;
    }
    boolean choices = (f.type() == Type.CHOICE || f.type() == Type.TAGS) && f.choices() != null;
    boolean ref =
        f.type() == Type.REF
            && (f.ref() == Ref.LOCATION || f.ref() == Ref.CATEGORY || f.ref() == Ref.USER);
    if (!choices && !ref) {
      hide();
      return;
    }
    int end = t.end();
    dev.homelabinv.core.filter.FilterSpec chips = bar.base(); // value counts are for the chips
    Background.run(
        () -> FilterWork.with(ctx.db(), reg, tools -> values(tools, f, p, from, end, chips)),
        items -> {
          if (g == gen && text.isShowing()) {
            show(items);
          }
        },
        e -> {});
  }

  private static List<Item> fixed(List<String> vs, String p, int from, int to) {
    List<Item> out = new ArrayList<>();
    for (String v : vs) {
      if (v.startsWith(p)) {
        out.add(new Item(v, v, from, to, false));
      }
    }
    return out;
  }

  private static String q(String v) {
    return v.matches(".*[\\s,\"()].*") ? "\"" + v.replace("\"", "\\\"") + "\"" : v;
  }

  private static List<Item> values(
      FilterWork.Tools tools,
      Field f,
      String p,
      int from,
      int to,
      dev.homelabinv.core.filter.FilterSpec chips) {
    List<Item> out = new ArrayList<>();
    if (f.type() == Type.CHOICE || f.type() == Type.TAGS) {
      List<Choice> all = tools.resolver().choices(f);
      // the same facet counts as the checklist (8.6), when there are few values
      java.util.Map<String, Integer> n = java.util.Map.of();
      try {
        n =
            dev.homelabinv.core.filter.ListFilterService.facets(
                tools.h(),
                tools.registry().screen(),
                chips,
                f.key(),
                all.stream().map(Choice::key).toList());
      } catch (RuntimeException e) {
        n = java.util.Map.of(); // counts are a hint
      }
      for (Choice c : all) {
        String key = c.key().replace('_', '-');
        if (out.size() < MAX
            && (key.toLowerCase(Locale.ROOT).startsWith(p)
                || c.label().toLowerCase(Locale.ROOT).contains(p))) {
          Integer k = n.get(c.key());
          String count = k == null ? "" : " (" + ChipText.number(k) + ")";
          out.add(new Item(c.label() + count + "   " + key, q(key), from, to, false));
        }
      }
      return out;
    }
    String like = "%" + p.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    String sql =
        switch (f.ref()) {
          case LOCATION ->
              "SELECT code AS v, name AS n FROM locations WHERE deleted_at IS NULL"
                  + " AND (code LIKE :q OR name LIKE :q) ORDER BY depth, code LIMIT "
                  + MAX;
          case CATEGORY ->
              "SELECT name AS v, '' AS n FROM categories WHERE deleted_at IS NULL"
                  + " AND name LIKE :q ORDER BY name LIMIT "
                  + MAX;
          default ->
              "SELECT username AS v, display_name AS n FROM app_users WHERE username LIKE :q"
                  + " ORDER BY username LIMIT "
                  + MAX;
        };
    tools
        .h()
        .createQuery(sql)
        .bind("q", like)
        .map(
            (rs, x) -> {
              String v = rs.getString("v");
              String n = rs.getString("n");
              return new Item(
                  n == null || n.isEmpty() || n.equals(v) ? v : v + " — " + n,
                  q(v),
                  from,
                  to,
                  false);
            })
        .forEach(out::add);
    return out;
  }

  private void show(List<Item> items) {
    model.clear();
    items.forEach(model::addElement);
    if (items.isEmpty() || !text.isShowing()) {
      hide();
      return;
    }
    list.clearSelection();
    if (popup == null || popup.getOwner() != SwingUtilities.getWindowAncestor(text)) {
      popup = new JWindow(SwingUtilities.getWindowAncestor(text));
      popup.setName("filterSuggestions");
      popup.setFocusableWindowState(false);
      popup.add(scroll);
    }
    java.awt.Point at = text.getLocationOnScreen();
    int row = Math.max(16, list.getFontMetrics(list.getFont()).getHeight() + 2);
    popup.setSize(Math.max(text.getWidth() / 2, 320), Math.min(10, model.size()) * row + 8);
    popup.setLocation(at.x, at.y + text.getHeight());
    popup.setVisible(true);
  }
}
