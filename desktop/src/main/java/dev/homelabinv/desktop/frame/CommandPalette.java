package dev.homelabinv.desktop.frame;

import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.desktop.actions.ActionRegistry;
import dev.homelabinv.desktop.actions.AppAction;
import dev.homelabinv.desktop.actions.Shortcuts;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.UiState;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.miginfocom.swing.MigLayout;

/**
 * FIXES F-11: Help → Search Commands… (⇧⌘O / Ctrl+Shift+O). A floating window with a search field
 * and a live list of every action, screen, saved view and Settings page, with where it lives and
 * its shortcut. Matching is forgiving (word starts, letters in order, synonyms). Actions that can't
 * run now are greyed out with the reason. Enter runs the highlighted entry; recent entries come
 * first.
 */
public final class CommandPalette {
  /** One entry of the list. {@code why} is null when it can run now. */
  public record Command(
      String key, String name, String where, String keys, String why, Runnable run) {}

  /** Extra sources (Settings pages, F-17), each a supplier of commands. */
  public static final List<Function<MainFrame, List<Command>>> SOURCES = new ArrayList<>();

  private static final String RECENT = "palette.recent";
  private static final List<List<String>> SYNONYMS =
      List.of(
          List.of("delete", "remove", "trash", "erase"),
          List.of("settings", "preferences", "options", "config"),
          List.of("print", "label", "labels", "printer"),
          List.of("lend", "loan", "borrow"),
          List.of("find", "search", "lookup", "open"),
          List.of("new", "add", "create"),
          List.of("edit", "change", "modify"),
          List.of("move", "relocate", "place"),
          List.of("quit", "exit", "close"));

  private CommandPalette() {}

  /** All entries for the frame's current context. */
  public static List<Command> commands(MainFrame f) {
    ActionRegistry r = f.actions();
    Map<String, String> where = menuPaths(f.getJMenuBar());
    List<Command> out = new ArrayList<>();
    for (AppAction a : r.all()) {
      javax.swing.Action s = r.get(a.id());
      String name = String.valueOf(s.getValue(javax.swing.Action.NAME));
      String path = where.getOrDefault(a.id(), group(a.id()));
      String keys = Shortcuts.entry(a.id()) == null ? "" : Shortcuts.text(Shortcuts.key(a.id()));
      String why = s.isEnabled() ? null : reason(f, a);
      out.add(new Command(a.id(), name, path, keys, why, () -> r.run(a.id())));
    }
    for (View v : f.views()) {
      // FILTERS.md 5: every view the user can open; pinned ones show their Alt+1–9 key
      String keys =
          v.shortcut() == null ? "" : Shortcuts.text(Shortcuts.key("view.view" + v.shortcut()));
      out.add(
          new Command(
              "view:" + v.id(),
              v.name(),
              "Views › " + (v.screen().equals("items") ? "Items" : v.screen()),
              keys,
              null,
              () -> f.openView(v)));
    }
    for (Function<MainFrame, List<Command>> src : SOURCES) {
      out.addAll(src.apply(f));
    }
    return out;
  }

  private static String reason(MainFrame f, AppAction a) {
    if (a.needs() != null && !f.ctx().can(a.needs())) {
      return "Needs the "
          + dev.homelabinv.core.i18n.Labels.of(a.needs().minimumRole()).toLowerCase(Locale.ROOT)
          + " role";
    }
    String id = a.id();
    if (id.startsWith("item.") || id.equals("edit.copyTag") || id.equals("edit.delete")) {
      return "Select an item first";
    }
    if (id.startsWith("rack.")) {
      return "Open a rack first";
    }
    if (id.equals("view.back") || id.equals("view.forward") || id.equals("view.up")) {
      return "Nowhere to go from here";
    }
    return "Not available here";
  }

  private static String group(String id) {
    int dot = id.indexOf('.');
    String g = dot < 0 ? id : id.substring(0, dot);
    return g.isEmpty() ? "" : Character.toUpperCase(g.charAt(0)) + g.substring(1);
  }

  /** "Item › Move…" style paths from the real menu bar, by action id. */
  static Map<String, String> menuPaths(JMenuBar bar) {
    Map<String, String> out = new HashMap<>();
    if (bar != null) {
      for (int i = 0; i < bar.getMenuCount(); i++) {
        JMenu m = bar.getMenu(i);
        if (m != null) {
          walk(m, m.getText(), out);
        }
      }
    }
    return out;
  }

  private static void walk(JMenu menu, String path, Map<String, String> out) {
    for (Component c : menu.getMenuComponents()) {
      if (c instanceof JMenu sub) {
        walk(sub, path + " › " + sub.getText(), out);
      } else if (c instanceof JMenuItem mi && mi.getAction() != null) {
        Object id = mi.getAction().getValue("hlinv.id");
        if (id != null) {
          out.putIfAbsent(id.toString(), path);
        }
      }
    }
  }

  // ---- matching ----

  /** Score of {@code query} against a command; 0 = no match. */
  public static int score(String query, Command c) {
    String q = query.strip().toLowerCase(Locale.ROOT);
    if (q.isEmpty()) {
      return 1;
    }
    String name = c.name().toLowerCase(Locale.ROOT).replace("…", "");
    String all = name + " " + c.where().toLowerCase(Locale.ROOT);
    int total = 0;
    for (String word : q.split("\\s+")) {
      int best = 0;
      for (String w : alternatives(word)) {
        best = Math.max(best, Math.max(match(w, name) + 10, match(w, all)));
      }
      if (best <= 10) {
        return 0;
      }
      total += best;
    }
    return total;
  }

  private static List<String> alternatives(String word) {
    List<String> out = new ArrayList<>(List.of(word));
    for (List<String> g : SYNONYMS) {
      for (String s : g) {
        if (s.startsWith(word) && word.length() >= 3) {
          out.addAll(g);
          break;
        }
      }
    }
    return out;
  }

  private static int match(String q, String text) {
    if (text.startsWith(q)) {
      return 100;
    }
    if (text.contains(" " + q) || text.contains("›" + q) || text.contains("(" + q)) {
      return 90;
    }
    if (text.contains(q)) {
      return 60;
    }
    // letters in order, preferring word starts ("chst" → Change Status)
    int ti = 0;
    int starts = 0;
    for (char ch : q.toCharArray()) {
      int at = text.indexOf(ch, ti);
      if (at < 0) {
        return 0;
      }
      if (at == 0 || !Character.isLetterOrDigit(text.charAt(at - 1))) {
        starts++;
      }
      ti = at + 1;
    }
    return starts == 0 ? 0 : 20 + starts * 5;
  }

  /** Sorted, filtered entries: by score, runnable first; recent first when empty. */
  public static List<Command> filter(List<Command> all, String query) {
    List<String> recent = UiState.getList(RECENT);
    Map<Command, Integer> scores = new LinkedHashMap<>();
    for (Command c : all) {
      int s = score(query, c);
      if (s > 0) {
        if (query.isBlank()) {
          int r = recent.indexOf(c.key());
          s = r < 0 ? 1 : 1000 - r;
        }
        scores.put(c, s + (c.why() == null ? 5 : 0));
      }
    }
    return scores.entrySet().stream()
        .sorted(
            Comparator.<Map.Entry<Command, Integer>>comparingInt(Map.Entry::getValue)
                .reversed()
                .thenComparing(e -> e.getKey().name()))
        .map(Map.Entry::getKey)
        .toList();
  }

  // ---- window ----

  /** Opens the palette with {@code text} typed in. */
  public static JDialog open(MainFrame f, String text) {
    List<Command> all = commands(f);
    JDialog d = new JDialog(f, "Search Commands", false);
    d.setName("commandPalette");
    d.setUndecorated(true);
    JTextField field = named(new JTextField(text == null ? "" : text, 30), "paletteField");
    field.setFont(Ui.body().deriveFont(Ui.bodySize() + 3f));
    DefaultListModel<Command> model = new DefaultListModel<>();
    JList<Command> list = named(new JList<>(model), "paletteList");
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setCellRenderer(new Renderer());
    list.setFocusable(false);
    Supplier<Void> update =
        () -> {
          model.clear();
          for (Command c : filter(all, field.getText()).stream().limit(200).toList()) {
            model.addElement(c);
          }
          if (!model.isEmpty()) {
            list.setSelectedIndex(0);
          }
          return null;
        };
    update.get();
    field
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                update.get();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                update.get();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                update.get();
              }
            });
    Runnable runSelected =
        () -> {
          Command c = list.getSelectedValue();
          if (c == null || c.why() != null) {
            java.awt.Toolkit.getDefaultToolkit().beep();
            return;
          }
          d.dispose();
          remember(c.key());
          javax.swing.SwingUtilities.invokeLater(c.run());
        };
    field.addKeyListener(
        new KeyAdapter() {
          @Override
          public void keyPressed(KeyEvent e) {
            int n = model.size();
            int i = list.getSelectedIndex();
            switch (e.getKeyCode()) {
              case KeyEvent.VK_DOWN -> select(list, n == 0 ? -1 : Math.min(n - 1, i + 1));
              case KeyEvent.VK_UP -> select(list, Math.max(0, i - 1));
              case KeyEvent.VK_PAGE_DOWN -> select(list, Math.min(n - 1, i + 10));
              case KeyEvent.VK_PAGE_UP -> select(list, Math.max(0, i - 10));
              case KeyEvent.VK_ENTER -> runSelected.run();
              case KeyEvent.VK_ESCAPE -> d.dispose();
              default -> {
                return;
              }
            }
            e.consume();
          }
        });
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() >= 1) {
              runSelected.run();
            }
          }
        });
    JPanel p = new JPanel(new BorderLayout(0, 6));
    p.setBorder(
        BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Tokens.BORDER.color()),
            BorderFactory.createEmptyBorder(10, 10, 10, 10)));
    p.add(field, BorderLayout.NORTH);
    JScrollPane sp = new JScrollPane(list);
    sp.setPreferredSize(Ui.size(560, 360));
    p.add(sp, BorderLayout.CENTER);
    JLabel hint = Ui.secondaryLabel("↑↓ to choose · Enter to run · Esc to close");
    p.add(hint, BorderLayout.SOUTH);
    d.setContentPane(p);
    d.pack();
    java.awt.Rectangle b = f.getBounds();
    d.setLocation(b.x + (b.width - d.getWidth()) / 2, b.y + Math.min(120, b.height / 6));
    d.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowDeactivated(WindowEvent e) {
            d.dispose();
          }
        });
    d.setVisible(true);
    field.requestFocusInWindow();
    field.setCaretPosition(field.getText().length());
    return d;
  }

  private static void select(JList<Command> list, int i) {
    if (i >= 0) {
      list.setSelectedIndex(i);
      list.ensureIndexIsVisible(i);
    }
  }

  private static void remember(String key) {
    List<String> r = new ArrayList<>(UiState.getList(RECENT));
    r.remove(key);
    r.add(0, key);
    UiState.putList(RECENT, r.subList(0, Math.min(10, r.size())));
  }

  private static final class Renderer extends JPanel implements ListCellRenderer<Command> {
    private static final long serialVersionUID = 1L;
    private final JLabel name = new JLabel();
    private final JLabel where = new JLabel();
    private final JLabel keys = new JLabel();

    Renderer() {
      super(new MigLayout("insets 4 8 4 8, fillx", "[grow][]", "[]0[]"));
      add(name, "growx");
      add(keys, "wrap");
      add(where, "span");
      where.setFont(Ui.secondary());
      keys.setFont(Ui.secondary());
    }

    @Override
    public Component getListCellRendererComponent(
        JList<? extends Command> list, Command c, int index, boolean sel, boolean focus) {
      name.setText(c.name());
      where.setText(c.why() == null ? c.where() : c.where() + " — " + c.why());
      keys.setText(c.keys());
      setOpaque(true);
      setBackground(sel ? list.getSelectionBackground() : list.getBackground());
      java.awt.Color fg = sel ? list.getSelectionForeground() : list.getForeground();
      java.awt.Color muted = sel ? fg : Tokens.MUTED_TEXT.color();
      name.setForeground(c.why() == null ? fg : muted);
      where.setForeground(muted);
      keys.setForeground(muted);
      return this;
    }
  }

  private static <T extends javax.swing.JComponent> T named(T c, String name) {
    c.setName(name);
    return c;
  }
}
