package dev.homelabinv.desktop.filter;

import dev.homelabinv.core.filter.Field;
import dev.homelabinv.core.filter.Field.Type;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.FilterNode;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.Resolver;
import dev.homelabinv.core.filter.TextFilter;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.UiState;
import dev.homelabinv.desktop.views.ViewsUi;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.Highlighter;
import javax.swing.text.JTextComponent;
import net.miginfocom.swing.MigLayout;

/**
 * The filter bar above a list (FILTERS.md 2): row 1 the text filter, Views ▾, Save, Clear; row 2
 * the conditions as chips (or one "Custom filter" chip); row 3 quick chips; row 4 the count and the
 * sort. Reusable for any {@link FilterHost}.
 *
 * <p>The filter is the chips (a {@link FilterSpec}) AND the parsed typed text (9.1). Enter moves
 * finished conditions from the text into chips; plain words stay typed. Parsing and chip names need
 * the database, so they run off the EDT; the host loads the list itself (also off the EDT) when
 * {@code apply} is called.
 */
public final class FilterBar extends JPanel {
  private static final long serialVersionUID = 1L;
  private static final int RECENT = 10;
  private static final String HELP =
      "Words, or field:value (status:in-use, loc:\"Rack A\", warranty:next90d). ↓ suggests.";

  private final transient AppContext ctx;
  private final transient FilterHost host;
  private final String noun;
  private final transient Consumer<FilterSpec> apply;
  private final JTextField text = new JTextField();
  private final JButton views = new JButton("Views ▾");
  private final JButton save = new JButton("Save");
  private final JButton clear = new JButton("Clear");
  private final JLabel modified = new JLabel("● Modified");
  private final JButton revert = new JButton("Revert");
  private final JPanel chips = new JPanel(new MigLayout("insets 0, gap 4, hidemode 3", ""));
  private final JButton add = new JButton("+ Add filter");
  private final JPanel quick = new JPanel(new MigLayout("insets 0, gap 4", ""));
  private final JLabel count = new JLabel(" ");
  private final JLabel problem = new JLabel(" ");
  private final Timer debounce;
  private final transient Object squiggle;
  private transient FilterSpec base;
  private transient FilterSpec effective;
  private transient FilterSpec applied;
  private transient List<TextFilter.Problem> problems = List.of();
  private transient Map<Cond, String> labels = new HashMap<>();
  private transient List<String> quickKeys = List.of();
  private transient FilterBuilder builder;
  private final transient List<Consumer<String>> countListeners = new ArrayList<>();
  private final transient List<Runnable> changeListeners = new ArrayList<>();
  private final transient List<Consumer<FilterSpec>> baseListeners = new ArrayList<>();
  private transient FilterSuggest suggest;
  private boolean quiet;
  private int gen;
  private int describeGen;

  public FilterBar(AppContext ctx, FilterHost host, String noun, Consumer<FilterSpec> apply) {
    super(new MigLayout("insets 0, gap 4, wrap 1, hidemode 3", "[grow,fill]", "[][][][]"));
    this.ctx = ctx;
    this.host = host;
    this.noun = noun;
    this.apply = apply;
    this.base = FilterSpec.empty(host.screen());
    this.effective = base;
    setOpaque(false);
    setName(host.screen() + "FilterBar");
    text.setName(host.screen() + "Query");
    text.putClientProperty(
        "JTextField.placeholderText", "Filter " + noun + "…  status:in-use warranty:next90d");
    text.setToolTipText(HELP);
    views.setName("viewsButton");
    save.setName("saveViewButton");
    clear.setName("clearFilters");
    modified.setName("viewModified");
    modified.setForeground(Tokens.WARNING.color());
    revert.setName("revertView");
    add.setName("addFilter");
    count.setName("filterCount");
    problem.setName(host.screen() + "QueryError");
    problem.setForeground(Tokens.DANGER.color());
    count.setForeground(Tokens.MUTED_TEXT.color());
    fix.setName("fixFilter");
    fix.setForeground(Tokens.DANGER.color());
    fix.setVisible(false);
    chips.setOpaque(false);
    quick.setOpaque(false);
    chips.setName("filterChips");
    quick.setName("quickChips");
    views.addActionListener(e -> ViewsUi.showMenu(ctx, host, views));
    save.addActionListener(e -> ViewsUi.save(ctx, host, save, false));
    clear.addActionListener(e -> clearAll());
    revert.addActionListener(e -> ViewsUi.revert(host));
    add.addActionListener(e -> addFilter(null));
    modified.setVisible(false);
    revert.setVisible(false);
    add(text, "split 6, growx");
    // hidemode 2: hidden, they keep their place in the split (hidemode 3 let the split swallow
    // the chip rows and squeezed the text field)
    add(modified, "growx 0, hidemode 2");
    add(revert, "growx 0, hidemode 2");
    add(views, "growx 0");
    add(save, "growx 0");
    add(clear, "growx 0");
    add(chips, "growx");
    add(quick, "growx");
    add(count, "split 3, growx 0");
    add(problem, "growx");
    add(fix, "growx 0, hidemode 2");

    debounce = new Timer(250, e -> recompute());
    debounce.setRepeats(false);
    text.getDocument()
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
    Object tag = null;
    try {
      tag = text.getHighlighter().addHighlight(0, 0, new Squiggle());
    } catch (BadLocationException e) {
      tag = null;
    }
    squiggle = tag;
    bind(text, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "hlinv.filterApply", this::commit);
    bind(
        text,
        KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
        "hlinv.filterEsc",
        () -> {
          if (suggest != null && suggest.visible()) {
            suggest.hide();
          } else {
            text.setText(""); // Esc clears the typed text, not the chips (2.5)
          }
        });
    suggest = new FilterSuggest(ctx, this);
    rebuildChips();
    rebuildQuick();
  }

  private static void bind(JComponent c, KeyStroke ks, String name, Runnable r) {
    c.getInputMap(JComponent.WHEN_FOCUSED).put(ks, name);
    c.getActionMap()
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

  /**
   * The example in the empty filter field and its tooltip, for lists other than Items ("type:rack
   * free>=4").
   */
  public void setExample(String example) {
    text.putClientProperty("JTextField.placeholderText", "Filter " + noun + "…  " + example);
    text.setToolTipText("Words, or field:value (" + example + "). ↓ suggests.");
  }

  /**
   * Simple lists (Categories, Users, FILTERS 7.1): the text field, chips and quick chips, without
   * saved views.
   */
  public void quickOnly() {
    views.setVisible(false);
    save.setVisible(false);
    quickOnly = true;
    refreshModified();
  }

  private boolean quickOnly;

  /** Whether the bar offers saved views (not on quick-only lists). */
  public boolean viewsShown() {
    return !quickOnly;
  }

  // ------------------------------------------------------------------ state

  public FilterHost host() {
    return host;
  }

  public AppContext ctx() {
    return ctx;
  }

  public FieldRegistry registry() {
    return host.registry();
  }

  /** The filter in use: chips AND typed text. */
  public FilterSpec spec() {
    return effective;
  }

  /** The chips' part (without the typed text). */
  public FilterSpec base() {
    return base;
  }

  public JTextField textField() {
    return text;
  }

  /** Called when the filter in use changes (after the host was told). */
  public void onChange(Runnable r) {
    changeListeners.add(r);
  }

  /**
   * Called on the EDT when the chips' part changes (a chip added, edited or removed, Enter moving
   * typed conditions into chips, a view, Clear): the committed filter, for Back / Forward (7.3).
   * Typing alone doesn't call it.
   */
  public void onBaseChange(Consumer<FilterSpec> c) {
    baseListeners.add(c);
  }

  private void baseChanged(FilterSpec before) {
    if (!base.equals(before)) {
      FilterSpec now = base;
      baseListeners.forEach(c -> c.accept(now));
    }
  }

  /** Called with the count line each time the host reports a count (the builder shows it). */
  public void onCount(Consumer<String> c) {
    countListeners.add(c);
  }

  public void removeCountListener(Consumer<String> c) {
    countListeners.remove(c);
  }

  /** Replaces the whole filter (a view, a dashboard link, the builder): chips = spec, no text. */
  public void setSpec(FilterSpec spec) {
    debounce.stop();
    quiet = true;
    try {
      text.setText("");
    } finally {
      quiet = false;
    }
    FilterSpec before = base;
    base = spec == null ? FilterSpec.empty(host.screen()) : spec;
    problems = List.of();
    showProblems();
    effective = base;
    applied = effective;
    apply.accept(effective);
    changed();
    describe();
    baseChanged(before);
  }

  /** Replaces the chips, keeping the typed text. */
  public void setBase(FilterSpec spec) {
    FilterSpec before = base;
    base = spec;
    recompute();
    describe();
    baseChanged(before);
  }

  /** Puts {@code s} in the text field and applies it as if Enter was pressed. */
  public void typeAndCommit(String s) {
    quiet = true;
    try {
      text.setText(s == null ? "" : s);
    } finally {
      quiet = false;
    }
    commit();
  }

  /** Clear: removes all conditions and the typed text (2.1). */
  public void clearAll() {
    setSpec(FilterSpec.empty(host.screen()));
  }

  public void focusText() {
    text.requestFocusInWindow();
    text.selectAll();
  }

  private void typed() {
    if (!quiet) {
      debounce.restart();
      suggest.typed();
    }
  }

  private void changed() {
    refreshModified();
    changeListeners.forEach(Runnable::run);
  }

  /** Recomputes the filter from chips + text; parsing runs off the EDT (6.1). */
  public void recompute() {
    String t = text.getText();
    FilterSpec b = base;
    int g = ++gen;
    if (t.isBlank()) {
      problems = List.of();
      showProblems();
      use(b);
      return;
    }
    FieldRegistry reg = registry();
    Background.run(
        () -> FilterWork.with(ctx.db(), reg, tools -> tools.text().parse(t)),
        parsed -> {
          if (g != gen) {
            return;
          }
          problems = parsed.problems();
          showProblems();
          use(FilterTrees.combine(b, parsed.spec()));
        },
        e -> {
          if (g == gen) {
            problems = List.of(new TextFilter.Problem(e.getMessage(), 0, t.length()));
            showProblems();
          }
        });
  }

  private void use(FilterSpec eff) {
    effective = eff;
    if (!eff.equals(applied)) {
      applied = eff;
      apply.accept(eff);
    }
    changed();
  }

  /**
   * Enter (2.5): applies now; finished conditions move into chips, plain words stay as text. With a
   * problem, nothing moves (the rest still filters).
   */
  public void commit() {
    debounce.stop();
    if (suggest.visible() && suggest.acceptSelected()) {
      return;
    }
    String t = text.getText();
    if (t.isBlank()) {
      recompute();
      return;
    }
    remember(t);
    FilterSpec b = base;
    FieldRegistry reg = registry();
    int g = ++gen;
    Background.run(
        () ->
            FilterWork.with(
                ctx.db(),
                reg,
                tools -> {
                  TextFilter.Parsed p = tools.text().parse(t);
                  if (!p.ok()) {
                    return new Object[] {p, null};
                  }
                  List<FilterNode> words = new ArrayList<>();
                  FilterSpec moved = b;
                  for (FilterNode n : p.spec().root().items()) {
                    if (n instanceof Cond c && c.field().equals("words") && !c.not()) {
                      words.add(n);
                    } else {
                      moved = moved.and(n);
                    }
                  }
                  String rest =
                      words.isEmpty()
                          ? ""
                          : tools
                              .text()
                              .print(
                                  new FilterSpec(
                                      FilterSpec.VERSION,
                                      reg.screen(),
                                      FilterNode.Group.and(words)));
                  return new Object[] {p, moved, rest};
                }),
        r -> {
          if (g != gen) {
            return;
          }
          TextFilter.Parsed p = (TextFilter.Parsed) r[0];
          if (r[1] == null) {
            problems = p.problems();
            showProblems();
            use(FilterTrees.combine(b, p.spec()));
            return;
          }
          FilterSpec before = base;
          base = (FilterSpec) r[1];
          quiet = true;
          try {
            text.setText((String) r[2]);
          } finally {
            quiet = false;
          }
          problems = List.of();
          showProblems();
          recompute();
          describe();
          baseChanged(before);
        },
        e -> {
          problems = List.of(new TextFilter.Problem(e.getMessage(), 0, t.length()));
          showProblems();
        });
  }

  /** Recent filters (6.4), newest first. */
  public List<String> recent() {
    return UiState.getList("filter.recent." + host.screen());
  }

  private void remember(String t) {
    List<String> r = new ArrayList<>(recent());
    r.remove(t);
    r.add(0, t);
    while (r.size() > RECENT) {
      r.remove(r.size() - 1);
    }
    UiState.putList("filter.recent." + host.screen(), r);
  }

  // ------------------------------------------------------------------ problems (6.1)

  private void showProblems() {
    try {
      if (problems.isEmpty() || squiggle == null) {
        if (squiggle != null) {
          text.getHighlighter().changeHighlight(squiggle, 0, 0);
        }
        problem.setText(" ");
        problem.setToolTipText(null);
        text.setToolTipText(HELP);
        return;
      }
      TextFilter.Problem p = problems.get(0);
      int len = text.getDocument().getLength();
      int from = Math.max(0, Math.min(len, p.position()));
      int to = Math.max(from, Math.min(len, p.position() + Math.max(1, p.length())));
      text.getHighlighter().changeHighlight(squiggle, from, to);
      String msg = String.join(" ", problems.stream().map(TextFilter.Problem::message).toList());
      problem.setText("⚠ " + msg + " (left out)");
      problem.setToolTipText(msg);
      text.setToolTipText(msg); // the tooltip over the underlined part (6.1)
    } catch (BadLocationException e) {
      problem.setText(" ");
    }
    text.repaint();
  }

  /** The suggestion rows shown now (tests). */
  public List<String> suggestions() {
    return suggest.shown();
  }

  /** The problems of the typed text now (tests). */
  public List<TextFilter.Problem> problems() {
    return problems;
  }

  /** A red zigzag under the bad part (6.1). */
  private static final class Squiggle implements Highlighter.HighlightPainter {
    @Override
    public void paint(Graphics g, int p0, int p1, Shape bounds, JTextComponent c) {
      if (p0 >= p1) {
        return;
      }
      try {
        Rectangle2D a = c.modelToView2D(p0);
        Rectangle2D b = c.modelToView2D(p1);
        if (a == null || b == null) {
          return;
        }
        Color old = g.getColor();
        g.setColor(Tokens.DANGER.color());
        int y = (int) (a.getY() + a.getHeight()) - 2;
        int x0 = (int) a.getX();
        int x1 = (int) b.getX();
        for (int x = x0; x < x1; x += 4) {
          g.drawLine(x, y, x + 2, y + 2);
          g.drawLine(x + 2, y + 2, x + 4, y);
        }
        g.setColor(old);
      } catch (BadLocationException e) {
        // nothing to draw
      }
    }
  }

  // ------------------------------------------------------------------ chips (2.1)

  /**
   * Loads chip names for the chips' ids off the EDT, then redraws the chips. Conditions that point
   * at deleted locations, categories, items or users are ignored by the query; their chips turn red
   * and the bar says "Fix filter" (FILTERS 8.5).
   */
  void describe() {
    FilterSpec b = base;
    FieldRegistry reg = registry();
    int g = ++describeGen;
    rebuildChips();
    if (b.isEmpty()) {
      broken = List.of();
      showBroken();
      return;
    }
    String screen = host.screen();
    Background.run(
        () -> {
          Map<Cond, String> out = new HashMap<>();
          if (FilterTrees.isChips(b)) {
            FilterWork.with(
                ctx.db(),
                reg,
                tools -> {
                  for (FilterNode n : b.root().items()) {
                    out.put((Cond) n, ChipText.of(reg, (Cond) n, tools.resolver()));
                  }
                  return null;
                });
          }
          List<String> bad = List.of();
          try {
            bad = new dev.homelabinv.core.filter.ListFilterService(ctx.db()).broken(screen, b);
          } catch (RuntimeException e) {
            bad = List.of();
          }
          return Map.entry(out, bad);
        },
        r -> {
          if (g == describeGen && b == base) {
            labels = r.getKey();
            broken = r.getValue();
            rebuildChips();
            showBroken();
          }
        },
        e -> {});
  }

  private transient List<String> broken = List.of();
  private final JLabel fix = new JLabel(" ");

  private void showBroken() {
    if (broken.isEmpty()) {
      fix.setText(" ");
      fix.setVisible(false);
      return;
    }
    fix.setText(
        "⚠ Fix filter: "
            + String.join(", ", broken)
            + (broken.size() == 1 ? " points" : " point")
            + " at something deleted and is ignored.");
    fix.setVisible(true);
  }

  /** The "Fix filter" warning (empty when none). */
  public String fixText() {
    return fix.isVisible() ? fix.getText() : "";
  }

  private void rebuildChips() {
    // keep the keyboard on the same chip when the chips are redrawn (names loaded, 2.5)
    java.awt.Component owner =
        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    String focused =
        owner != null && SwingUtilities.isDescendingFrom(owner, chips) ? owner.getName() : null;
    chips.removeAll();
    FilterSpec b = base;
    FieldRegistry reg = registry();
    if (FilterTrees.isChips(b)) {
      Map<String, Integer> seen = new HashMap<>();
      List<FilterNode> items = b.root().items();
      for (int i = 0; i < items.size(); i++) {
        Cond c = (Cond) items.get(i);
        String label = labels.get(c);
        if (label == null) {
          label = ChipText.of(reg, c, Resolver.NONE);
        }
        int n = seen.merge(c.field(), 1, Integer::sum);
        String id = c.field() + (n > 1 ? "#" + n : "");
        int index = i;
        JComponent ch = chip(id, label, () -> editChip(index), () -> removeChip(index));
        if (label.contains("(deleted ")) {
          ch.getComponent(0).setForeground(Tokens.DANGER.color());
          ((JComponent) ch.getComponent(0))
              .setToolTipText("Points at something deleted: ignored until you fix it");
        }
        chips.add(ch);
      }
    } else {
      int n = FilterTrees.conditions(b);
      chips.add(
          chip(
              "custom",
              "Custom filter (" + n + (n == 1 ? " condition" : " conditions") + ") · Edit…",
              this::openBuilder,
              this::clearChips));
    }
    chips.add(add);
    chips.revalidate();
    chips.repaint();
    if (focused != null) {
      for (java.awt.Component c : chips.getComponents()) {
        java.awt.Component k =
            c instanceof JPanel p && p.getComponentCount() > 0 ? p.getComponent(0) : c;
        if (focused.equals(k.getName())) {
          k.requestFocusInWindow();
        }
      }
    }
  }

  /** One chip: the main button edits (Enter / click), ✕ or Backspace / Delete removes (2.5). */
  private JComponent chip(String id, String label, Runnable edit, Runnable remove) {
    JPanel p = new JPanel(new MigLayout("insets 0, gap 0", "[][]"));
    p.setOpaque(false);
    JButton main = new JButton(label);
    main.setName("chip:" + id);
    main.setToolTipText("Edit this filter (Enter) · remove it (Delete)");
    main.putClientProperty("JButton.buttonType", "roundRect");
    main.setMargin(new java.awt.Insets(1, 6, 1, 4));
    main.addActionListener(e -> edit.run());
    JButton x = new JButton("✕");
    x.setName("chipRemove:" + id);
    x.setToolTipText("Remove this filter");
    x.setFocusable(false);
    x.setMargin(new java.awt.Insets(1, 3, 1, 3));
    x.addActionListener(e -> remove.run());
    bind(main, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "hlinv.chipEdit", edit);
    Runnable removeByKey =
        () -> {
          remove.run();
          SwingUtilities.invokeLater(this::focusAfterRemove);
        };
    bind(main, KeyStroke.getKeyStroke(KeyEvent.VK_BACK_SPACE, 0), "hlinv.chipRemove", removeByKey);
    bind(main, KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "hlinv.chipRemove", removeByKey);
    p.add(main);
    p.add(x);
    return p;
  }

  private void focusAfterRemove() {
    for (java.awt.Component c : chips.getComponents()) {
      if (c instanceof JPanel p && p.getComponentCount() > 0) {
        p.getComponent(0).requestFocusInWindow();
        return;
      }
    }
    text.requestFocusInWindow();
  }

  /** Chip texts shown now (tests). */
  public List<String> chipLabels() {
    List<String> out = new ArrayList<>();
    for (java.awt.Component c : chips.getComponents()) {
      if (c instanceof JPanel p && p.getComponent(0) instanceof JButton b) {
        out.add(b.getText());
      }
    }
    return out;
  }

  private void removeChip(int i) {
    setBase(FilterTrees.remove(base, i));
  }

  private void clearChips() {
    setBase(FilterSpec.empty(host.screen()));
  }

  private void editChip(int i) {
    Cond c = (Cond) base.root().items().get(i);
    ConditionDialog.open(
        chips,
        ctx,
        registry(),
        null,
        c,
        quickKeys::contains,
        this::togglePin,
        nc -> {
          if (i < base.root().items().size()) {
            setBase(FilterTrees.replace(base, i, nc));
          }
        },
        this::spec);
  }

  /** + Add filter / Mod+Shift+… (2.2): field list, then operator and value. */
  public void addFilter(Field field) {
    ConditionDialog.open(
        field == null ? add : quick,
        ctx,
        registry(),
        field,
        null,
        quickKeys::contains,
        this::togglePin,
        this::addCondition,
        this::spec);
  }

  /** Adds a condition at the top level (4.3: to a custom filter as an AND condition). */
  public void addCondition(FilterNode n) {
    setBase(base.and(n));
  }

  /** Edit Custom Filter… (4.1): the builder for this list. */
  public FilterBuilder openBuilder() {
    if (builder != null && builder.isDisplayable()) {
      builder.toFront();
      return builder;
    }
    builder = FilterBuilder.open(this);
    return builder;
  }

  /** The builder window if open. */
  public FilterBuilder builder() {
    return builder != null && builder.isDisplayable() ? builder : null;
  }

  // ------------------------------------------------------------------ quick chips (2.4)

  /** Loads the user's quick chips off the EDT. */
  public void loadQuick() {
    Background.run(
        () -> new ViewService(ctx.db()).quickChips(ctx.actor(), host.screen()),
        keys -> {
          quickKeys = new ArrayList<>(keys);
          rebuildQuick();
        },
        e -> {});
  }

  public List<String> quickKeys() {
    return quickKeys;
  }

  private void rebuildQuick() {
    quick.removeAll();
    FieldRegistry reg = registry();
    for (String k : quickKeys) {
      Field f = reg.byKey(k).orElse(null);
      if (f == null) {
        continue;
      }
      JButton b = new JButton(f.label());
      b.setName("quick:" + k);
      b.setToolTipText("Filter by " + f.label().toLowerCase(java.util.Locale.ROOT));
      b.putClientProperty("JComponent.sizeVariant", "small");
      b.addActionListener(e -> quickChip(f));
      b.addMouseListener(
          new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
              menu(e);
            }

            @Override
            public void mouseReleased(MouseEvent e) {
              menu(e);
            }

            private void menu(MouseEvent e) {
              if (e.isPopupTrigger()) {
                JPopupMenu m = new JPopupMenu();
                JMenuItem rm = new JMenuItem("Remove from Quick Chips");
                rm.setName("removeQuickChip");
                rm.addActionListener(a -> togglePin(f));
                m.add(rm);
                m.show(b, e.getX(), e.getY());
              }
            }
          });
      quick.add(b);
    }
    JButton more = new JButton("… More");
    more.setName("quickMore");
    more.setToolTipText("All fields");
    more.addActionListener(e -> addFilter(null));
    quick.add(more);
    quick.revalidate();
    quick.repaint();
  }

  /** A quick chip: yes/no and "has" fields apply at once, the others open their editor. */
  private void quickChip(Field f) {
    if (f.type() == Type.YESNO) {
      addCondition(Cond.of(f.key(), dev.homelabinv.core.filter.Cmp.YES, null));
    } else if (f.type() == Type.EXISTS) {
      addCondition(Cond.of(f.key(), dev.homelabinv.core.filter.Cmp.HAS, null));
    } else {
      addFilter(f);
    }
  }

  /** ★ in the field list / Remove from Quick Chips: saved per user per screen (2.4). */
  public void togglePin(Field f) {
    List<String> keys = new ArrayList<>(quickKeys);
    if (!keys.remove(f.key())) {
      keys.add(f.key());
    }
    quickKeys = keys;
    rebuildQuick();
    List<String> save = List.copyOf(keys);
    Background.run(
        () -> {
          new ViewService(ctx.db()).saveQuickChips(ctx.actor(), host.screen(), save);
          return null;
        },
        x -> {},
        e -> {});
  }

  // ------------------------------------------------------------------ count (row 4)

  /** "128 of 1 204 items · sorted by Name ↑" (2.1). {@code all} &lt; 0: unknown. */
  public void showCount(int shown, int all, String sortText) {
    String s;
    if (shown < 0) {
      s = "Searching…";
    } else if (effective.isEmpty() || all < 0 || all == shown) {
      s = ChipText.number(shown) + " " + (shown == 1 ? singular() : noun);
    } else {
      s = ChipText.number(shown) + " of " + ChipText.number(all) + " " + noun;
    }
    if (sortText != null && !sortText.isEmpty() && shown >= 0) {
      s += " · sorted by " + sortText;
    }
    count.setText(s);
    String line = s;
    countListeners.forEach(c -> c.accept(line));
  }

  public String countText() {
    return count.getText();
  }

  private String singular() {
    return noun.endsWith("s") ? noun.substring(0, noun.length() - 1) : noun;
  }

  private transient FilterSpec openSpec;

  /** The filter of the view the list was opened with (null: none), for "● Modified". */
  public void setOpenSpec(FilterSpec spec) {
    openSpec = spec;
    refreshModified();
  }

  /** "● Modified" when the list moved away from its open view (5.1). */
  public void refreshModified() {
    boolean mod;
    try {
      mod = ViewsUi.modified(host, openSpec);
    } catch (RuntimeException e) {
      mod = false;
    }
    modified.setVisible(mod && !quickOnly);
    revert.setVisible(mod && !quickOnly);
  }

  /** For the builder and tests: the visible bounds of the text field. */
  Rectangle textBounds() {
    return text.getBounds();
  }
}
