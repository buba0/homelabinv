package dev.homelabinv.desktop.filter;

import dev.homelabinv.core.filter.FilterCompiler;
import dev.homelabinv.core.filter.FilterNode;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterNode.Group;
import dev.homelabinv.core.filter.FilterNode.Op;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.TextFilter;
import dev.homelabinv.desktop.actions.Shortcuts;
import dev.homelabinv.desktop.ui.Buttons;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.views.ViewsUi;
import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.miginfocom.swing.MigLayout;

/**
 * The custom filter builder (FILTERS.md 4): ALL / ANY / NONE groups up to 4 levels, NOT per
 * condition, at most 50 conditions, unfinished conditions red and ignored, Duplicate, undo/redo,
 * the "Reads:" sentence and the Text: line kept in sync both ways. Not modal: the list behind it
 * updates live (debounced) and the count shows at the bottom.
 */
public final class FilterBuilder extends JDialog {
  private static final long serialVersionUID = 1L;

  private final transient FilterBar bar;
  private final transient FilterSpec original;
  private final transient FilterSpec originalBase;
  private final String originalText;
  private final JPanel holder = new JPanel(new MigLayout("insets 0, wrap 1", "[grow,fill]"));
  private final JTextArea reads = new JTextArea(2, 50);
  private final JTextField text = new JTextField();
  private final JLabel count = new JLabel(" ");
  private final JLabel unfinished = new JLabel(" ");
  private final JLabel limit = new JLabel(" ");
  private final JLabel textProblem = new JLabel(" ");
  private final Timer debounce;
  private final Timer textDebounce;
  private final transient Deque<FilterSpec> undo = new ArrayDeque<>();
  private final transient Deque<FilterSpec> redo = new ArrayDeque<>();
  private final transient Consumer<String> countListener;
  private transient GroupPanel root;
  private transient FilterSpec applied;
  private boolean quiet;
  private int gen;

  private FilterBuilder(Window owner, FilterBar bar) {
    super(owner, "Custom filter — " + bar.host().screen(), ModalityType.MODELESS);
    this.bar = bar;
    setName("filterBuilder");
    setTitle("Custom filter — " + cap(bar.host().screen()));
    setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
    // typed text in the bar joins the tree (it becomes conditions here)
    this.original = bar.spec();
    this.originalBase = bar.base();
    this.originalText = bar.textField().getText();
    this.applied = original;
    debounce = new Timer(250, e -> applyNow());
    debounce.setRepeats(false);
    textDebounce = new Timer(500, e -> fromText());
    textDebounce.setRepeats(false);

    holder.setOpaque(false);
    reads.setName("builderReads");
    reads.setEditable(false);
    reads.setLineWrap(true);
    reads.setWrapStyleWord(true);
    reads.setOpaque(false);
    reads.setBorder(BorderFactory.createEmptyBorder());
    text.setName("builderText");
    count.setName("builderCount");
    unfinished.setName("builderUnfinished");
    unfinished.setForeground(Tokens.DANGER.color());
    limit.setName("builderLimit");
    limit.setForeground(Tokens.WARNING.color());
    textProblem.setName("builderTextProblem");
    textProblem.setForeground(Tokens.DANGER.color());

    JButton copy = new JButton("Copy");
    copy.setName("builderCopy");
    copy.addActionListener(
        e ->
            java.awt.Toolkit.getDefaultToolkit()
                .getSystemClipboard()
                .setContents(new StringSelection(text.getText()), null));
    JButton simplify = new JButton("Simplify");
    simplify.setName("builderSimplify");
    simplify.setToolTipText(
        "Remove empty and single groups and double NOTs (back to chips if possible)");
    simplify.addActionListener(e -> simplify());
    JButton clear = new JButton("Clear");
    clear.setName("builderClear");
    clear.addActionListener(e -> load(FilterSpec.empty(bar.host().screen()), true));
    JButton saveView = new JButton("Save as View…");
    saveView.setName("builderSaveView");
    saveView.addActionListener(
        e -> {
          applyNow();
          ViewsUi.save(bar.ctx(), bar.host(), this, true);
        });
    JButton close = Buttons.primary("Close");
    close.setName("builderClose");
    close.setToolTipText(Shortcuts.tip("Keep this filter", "form.submit"));
    close.addActionListener(e -> keep());

    JPanel c =
        new JPanel(
            new MigLayout(Ui.dialogInsets() + ", wrap 1", "[grow,fill]", "[grow,fill][][][][][]"));
    JScrollPane sp = new JScrollPane(holder);
    sp.setBorder(BorderFactory.createEmptyBorder());
    sp.getVerticalScrollBar().setUnitIncrement(16);
    c.add(sp, "grow, " + Ui.minH(220));
    c.add(unfinished, "split 2");
    c.add(limit, "gapbefore push");
    c.add(new JLabel("Reads:"), "split 2, top, growx 0");
    c.add(reads, "growx");
    c.add(new JLabel("Text:"), "split 3, growx 0");
    c.add(text, "growx");
    c.add(copy, "growx 0");
    c.add(textProblem);
    c.add(count, "split 5, growx");
    c.add(clear, "growx 0");
    c.add(simplify, "growx 0");
    c.add(saveView, "growx 0");
    c.add(close, "growx 0");
    setContentPane(c);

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
    text.addActionListener(e -> fromText());

    keys();
    countListener = s -> count.setText(s.replace(" · sorted by", " match · sorted by"));
    bar.onCount(countListener);
    count.setText(bar.countText());
    addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosing(WindowEvent e) {
            cancel();
          }

          @Override
          public void windowClosed(WindowEvent e) {
            bar.removeCountListener(countListener);
          }
        });
    load(original, false);
    describe(original);
  }

  /** Opens the builder for {@code bar}'s list. */
  static FilterBuilder open(FilterBar bar) {
    Window owner = SwingUtilities.getWindowAncestor(bar);
    FilterBuilder b = new FilterBuilder(owner, bar);
    b.pack();
    b.setSize(Math.max(b.getWidth(), Ui.px(760)), Math.max(b.getHeight(), Ui.px(480)));
    Ui.centre(b, owner);
    b.setVisible(true);
    return b;
  }

  private static String cap(String s) {
    return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  private void keys() {
    JComponent rp = getRootPane();
    for (KeyStroke ks : Shortcuts.all("edit.undo")) {
      key(rp, ks, "hlinv.bUndo", this::undo);
    }
    for (KeyStroke ks : Shortcuts.all("edit.redo")) {
      key(rp, ks, "hlinv.bRedo", this::redo);
    }
    for (KeyStroke ks : Shortcuts.all("form.builderDuplicate")) {
      key(rp, ks, "hlinv.bDup", this::duplicateFocused);
    }
    for (KeyStroke ks : Shortcuts.all("form.builderMoveUp")) {
      key(rp, ks, "hlinv.bUp", () -> moveFocused(-1));
    }
    for (KeyStroke ks : Shortcuts.all("form.builderMoveDown")) {
      key(rp, ks, "hlinv.bDown", () -> moveFocused(1));
    }
    for (KeyStroke ks : Shortcuts.all("form.submit")) {
      key(rp, ks, "hlinv.bKeep", this::keep);
    }
    key(rp, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "hlinv.bEsc", this::cancel);
  }

  private static void key(JComponent c, KeyStroke ks, String name, Runnable r) {
    c.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(ks, name);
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

  // ------------------------------------------------------------------ tree ↔ spec

  /** Rebuilds the rows from {@code spec}; {@code apply}: the list follows at once. */
  public void load(FilterSpec spec, boolean apply) {
    quiet = true;
    try {
      holder.removeAll();
      root = new GroupPanel(null, spec.root(), 1);
      holder.add(root, "growx");
    } finally {
      quiet = false;
    }
    holder.revalidate();
    holder.repaint();
    status();
    if (apply) {
      applyNow();
    }
  }

  /** The filter as it is now; unfinished conditions are left out (4.2). */
  public FilterSpec spec() {
    FilterNode n = root.node();
    Group g = n instanceof Group gr ? gr : Group.and(List.of(n));
    return new FilterSpec(FilterSpec.VERSION, bar.host().screen(), g);
  }

  public GroupPanel root() {
    return root;
  }

  private int unfinishedCount() {
    return root.unfinished();
  }

  private void status() {
    int u = unfinishedCount();
    unfinished.setText(
        u == 0 ? " " : u == 1 ? "1 condition not finished" : u + " conditions not finished");
    int n = root.conditionCount();
    boolean full = n >= FilterCompiler.MAX_CONDITIONS;
    limit.setText(
        full ? "A filter can have at most " + FilterCompiler.MAX_CONDITIONS + " conditions." : " ");
    root.enableAdds(!full);
  }

  void changed() {
    if (quiet) {
      return;
    }
    status();
    debounce.restart();
  }

  /** Applies the tree to the list now (live update) and refreshes the Reads: and Text: lines. */
  public void applyNow() {
    debounce.stop();
    FilterSpec s = spec();
    if (!s.equals(applied)) {
      undo.push(applied);
      redo.clear();
      push(s);
    }
  }

  private void push(FilterSpec s) {
    applied = s;
    bar.setSpec(s);
    describe(s);
  }

  private void describe(FilterSpec s) {
    int g = ++gen;
    Background.run(
        () ->
            FilterWork.with(
                bar.ctx().db(),
                bar.registry(),
                t -> new String[] {t.text().reads(s), t.text().print(s)}),
        r -> {
          if (g != gen) {
            return;
          }
          reads.setText(r[0]);
          if (!text.isFocusOwner()) {
            quiet = true;
            try {
              text.setText(r[1]);
            } finally {
              quiet = false;
            }
            textProblem.setText(" ");
          }
        },
        e -> reads.setText(e.getMessage()));
  }

  private void typed() {
    if (!quiet) {
      textDebounce.restart();
    }
  }

  /** Text: line edited → the tree is rebuilt from it (4.2). */
  private void fromText() {
    textDebounce.stop();
    String t = text.getText();
    int g = ++gen;
    Background.run(
        () -> FilterWork.with(bar.ctx().db(), bar.registry(), tools -> tools.text().parse(t)),
        (TextFilter.Parsed p) -> {
          if (g != gen) {
            return;
          }
          if (!p.ok()) {
            textProblem.setText("⚠ " + p.problems().get(0).message());
            return;
          }
          textProblem.setText(" ");
          load(p.spec(), true);
        },
        e -> textProblem.setText("⚠ " + e.getMessage()));
  }

  public JTextField textField() {
    return text;
  }

  public String readsText() {
    return reads.getText();
  }

  public String unfinishedText() {
    return unfinished.getText();
  }

  public String limitText() {
    return limit.getText();
  }

  public String countText() {
    return count.getText();
  }

  // ------------------------------------------------------------------ commands

  public void undo() {
    if (undo.isEmpty()) {
      return;
    }
    redo.push(applied);
    FilterSpec s = undo.pop();
    load(s, false);
    push(s);
  }

  public void redo() {
    if (redo.isEmpty()) {
      return;
    }
    undo.push(applied);
    FilterSpec s = redo.pop();
    load(s, false);
    push(s);
  }

  public void simplify() {
    load(FilterTrees.simplify(spec()), true);
  }

  /** Mod+D: duplicates the condition or group that has the focus. */
  public void duplicateFocused() {
    Component f = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    for (Component c = f; c != null; c = c.getParent()) {
      if (c instanceof CondRow r) {
        r.parentGroup().duplicate(r);
        return;
      }
      if (c instanceof GroupPanel g && g.parentGroup() != null) {
        g.parentGroup().duplicate(g);
        return;
      }
    }
  }

  /**
   * Moves a condition row or a group to {@code index} (counted before it is taken out) in {@code
   * target} (FILTERS 4.2 drag and drop, Mod+↑ / Mod+↓). Refused (false) for the top group, a group
   * dropped into itself or its own groups, and when nesting would go past {@link
   * FilterCompiler#MAX_DEPTH}. Unfinished rows move as they are. Undo covers it.
   */
  public boolean move(Component part, GroupPanel target, int index) {
    if (!canMove(part, target)) {
      return false;
    }
    GroupPanel from = part instanceof CondRow r ? r.parent : ((GroupPanel) part).parent;
    int at = Math.max(0, Math.min(index, target.rows.getComponentCount()));
    int was = from.indexOf(part);
    if (from == target) {
      if (at == was || at == was + 1) {
        return true; // already there
      }
      if (was < at) {
        at--;
      }
    }
    from.rows.remove(part);
    target.rows.add(part, "growx", at);
    if (part instanceof CondRow r) {
      r.parent = target;
    } else {
      GroupPanel g = (GroupPanel) part;
      g.parent = target;
      g.setDepth(target.depth + 1);
    }
    from.relayout();
    target.relayout();
    changed();
    return true;
  }

  /** Whether {@code part} may go into {@code target} (see {@link #move}). */
  public boolean canMove(Component part, GroupPanel target) {
    if (target == null) {
      return false;
    }
    if (part instanceof CondRow r) {
      return r.parent != null;
    }
    if (!(part instanceof GroupPanel g) || g.parent == null) {
      return false;
    }
    for (GroupPanel p = target; p != null; p = p.parent) {
      if (p == g) {
        return false;
      }
    }
    return target.depth + g.height() <= FilterCompiler.MAX_DEPTH;
  }

  /** Mod+↑ / Mod+↓: moves the focused condition or group one place up or down in its group. */
  public void moveFocused(int delta) {
    Component f = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    for (Component c = f; c != null; c = c.getParent()) {
      GroupPanel parent =
          c instanceof CondRow r ? r.parent : c instanceof GroupPanel g ? g.parent : null;
      if (parent != null) {
        int i = parent.indexOf(c);
        int to = delta < 0 ? i - 1 : i + 2;
        if (to >= 0 && to <= parent.rows.getComponentCount() && move(c, parent, to)) {
          Component keep = f;
          SwingUtilities.invokeLater(keep::requestFocusInWindow);
        }
        return;
      }
    }
  }

  // ------------------------------------------------------------------ drag and drop (4.2)

  private static final java.awt.datatransfer.DataFlavor PART =
      new java.awt.datatransfer.DataFlavor(
          java.awt.datatransfer.DataFlavor.javaJVMLocalObjectMimeType + ";class=java.awt.Component",
          "Filter builder row");

  /** What is dragged: the row or group component itself (local to this window). */
  public static java.awt.datatransfer.Transferable transferable(Component part) {
    return new java.awt.datatransfer.Transferable() {
      @Override
      public java.awt.datatransfer.DataFlavor[] getTransferDataFlavors() {
        return new java.awt.datatransfer.DataFlavor[] {PART};
      }

      @Override
      public boolean isDataFlavorSupported(java.awt.datatransfer.DataFlavor f) {
        return PART.equals(f);
      }

      @Override
      public Object getTransferData(java.awt.datatransfer.DataFlavor f)
          throws java.awt.datatransfer.UnsupportedFlavorException {
        if (!PART.equals(f)) {
          throw new java.awt.datatransfer.UnsupportedFlavorException(f);
        }
        return part;
      }
    };
  }

  /** Drags a row or group by its handle and drops it into a group's rows. */
  private final transient javax.swing.TransferHandler dnd =
      new javax.swing.TransferHandler() {
        private static final long serialVersionUID = 1L;

        @Override
        public int getSourceActions(JComponent c) {
          return MOVE;
        }

        @Override
        protected java.awt.datatransfer.Transferable createTransferable(JComponent c) {
          return transferable(c.getParent());
        }

        @Override
        public boolean canImport(TransferSupport s) {
          if (!s.isDataFlavorSupported(PART)) {
            return false;
          }
          Component part = part(s);
          return part != null && canMove(part, group(s));
        }

        @Override
        public boolean importData(TransferSupport s) {
          if (!canImport(s)) {
            return false;
          }
          GroupPanel g = group(s);
          int at = g.rows.getComponentCount();
          if (s.isDrop()) {
            java.awt.Point p = s.getDropLocation().getDropPoint();
            at = 0;
            for (Component c : g.rows.getComponents()) {
              if (p.y > c.getY() + c.getHeight() / 2) {
                at++;
              }
            }
          }
          return move(part(s), g, at);
        }

        private Component part(TransferSupport s) {
          try {
            return (Component) s.getTransferable().getTransferData(PART);
          } catch (java.awt.datatransfer.UnsupportedFlavorException | java.io.IOException e) {
            return null;
          }
        }

        private GroupPanel group(TransferSupport s) {
          return s.getComponent().getParent() instanceof GroupPanel g ? g : null;
        }
      };

  /** The drop handler of the groups (tests: importData without a real drag). */
  public javax.swing.TransferHandler dropHandler() {
    return dnd;
  }

  /** A "⠿" grip: drag it to move its row or group to another place or group. */
  private JLabel dragHandle(JComponent part) {
    JLabel h = new JLabel("⠿");
    h.setName("dragHandle");
    h.setToolTipText("Drag to move (or Mod+↑ / Mod+↓)");
    h.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.MOVE_CURSOR));
    h.setTransferHandler(dnd);
    h.addMouseMotionListener(
        new java.awt.event.MouseMotionAdapter() {
          @Override
          public void mouseDragged(java.awt.event.MouseEvent e) {
            dnd.exportAsDrag(h, e, javax.swing.TransferHandler.MOVE);
          }
        });
    return h;
  }

  /** Close / Mod+Enter: keeps the filter. */
  public void keep() {
    applyNow();
    dispose();
  }

  /** Esc / the close box: closes without changes, asking first when something changed. */
  public void cancel() {
    debounce.stop();
    FilterSpec now = spec();
    if (!now.equals(original) || !applied.equals(original)) {
      int r =
          JOptionPane.showConfirmDialog(
              this,
              "Discard the changes to this filter?",
              "Custom filter",
              JOptionPane.YES_NO_OPTION);
      if (r != JOptionPane.YES_OPTION) {
        return;
      }
      // back to exactly what the bar had: its chips and its typed text
      bar.setSpec(originalBase);
      if (!originalText.isBlank()) {
        bar.textField().setText(originalText);
        bar.recompute();
      }
    }
    dispose();
  }

  // ------------------------------------------------------------------ rows

  /** A part of the tree: a condition row or a group. */
  interface Part {
    FilterNode node();

    int unfinished();

    int conditionCount();
  }

  /** A group: Match ALL / ANY / NONE of these, its rows, + Condition and + Group (4.1). */
  public final class GroupPanel extends JPanel implements Part {
    private static final long serialVersionUID = 1L;
    private transient GroupPanel parent;
    private int depth;
    private final JButton remove = new JButton("−");
    private final JComboBox<String> op = new JComboBox<>(new String[] {"ALL", "ANY", "NONE"});
    private final JToggleButton not = new JToggleButton("not");
    private final JPanel rows = new JPanel(new MigLayout("insets 0, wrap 1, gap 2", "[grow,fill]"));
    private final JButton addCond = new JButton("+ Condition");
    private final JButton addGroup = new JButton("+ Group");

    GroupPanel(GroupPanel parent, Group g, int depth) {
      super(new MigLayout("insets 4 8 4 4, wrap 1, gap 2", "[grow,fill]"));
      this.parent = parent;
      setOpaque(false);
      rows.setOpaque(false);
      if (parent != null) {
        setBorder(BorderFactory.createMatteBorder(0, 2, 0, 0, Tokens.ACCENT.color()));
      }
      op.setSelectedIndex(g.op().ordinal());
      op.addActionListener(e -> changed());
      not.setSelected(g.not());
      not.setToolTipText("NOT: negate the whole group (it matches when the group doesn't)");
      not.addActionListener(e -> changed());
      remove.setToolTipText("Remove this group");
      remove.addActionListener(e -> this.parent.removePart(this));
      if (parent != null) {
        add(dragHandle(this), "split 6, growx 0");
        add(new JLabel("Match"), "growx 0");
      } else {
        add(new JLabel("Match"), "split 5, growx 0");
      }
      add(op, "growx 0");
      add(new JLabel("of these:"), "growx 0");
      add(not, "growx 0, gapbefore push");
      if (parent != null) {
        add(remove, "growx 0");
      } else {
        add(new JLabel(""), "growx 0");
      }
      add(rows, "growx");
      addCond.addActionListener(
          e -> {
            CondRow r = addCondition(null);
            SwingUtilities.invokeLater(() -> r.editor.focusTarget().requestFocusInWindow());
          });
      addGroup.addActionListener(e -> addGroup(Op.OR));
      setDepth(depth);
      rows.setTransferHandler(dnd);
      add(addCond, "split 2, growx 0");
      add(addGroup, "growx 0, hidemode 3");
      for (FilterNode n : g.items()) {
        switch (n) {
          case Cond c -> addCondition(c);
          case Group sub -> addGroupFrom(sub);
        }
      }
    }

    GroupPanel parentGroup() {
      return parent;
    }

    /** Nesting level: the top group is 1 (names and "+ Group" follow it when a group moves). */
    private void setDepth(int d) {
      depth = d;
      setName("group" + d);
      op.setName("groupOp" + d);
      not.setName("groupNot" + d);
      remove.setName("removeGroup" + d);
      addCond.setName("addCondition" + d);
      addGroup.setName("addGroup" + d);
      addGroup.setVisible(d < FilterCompiler.MAX_DEPTH);
      for (Component c : rows.getComponents()) {
        if (c instanceof GroupPanel g) {
          g.setDepth(d + 1);
        }
      }
    }

    /** Levels of groups from this one down (a group of conditions only: 1). */
    int height() {
      int h = 0;
      for (Component c : rows.getComponents()) {
        if (c instanceof GroupPanel g) {
          h = Math.max(h, g.height());
        }
      }
      return 1 + h;
    }

    public int depth() {
      return depth;
    }

    /** The panel holding the rows (drop target, tests). */
    public JPanel rowsPanel() {
      return rows;
    }

    int indexOf(Component part) {
      Component[] cs = rows.getComponents();
      for (int i = 0; i < cs.length; i++) {
        if (cs[i] == part) {
          return i;
        }
      }
      return -1;
    }

    /** Adds a condition row ({@code c} null: an empty one). */
    public CondRow addCondition(Cond c) {
      CondRow r = new CondRow(this, c);
      rows.add(r, "growx");
      relayout();
      changed();
      return r;
    }

    /** Adds an empty group with one empty condition. */
    public GroupPanel addGroup(Op o) {
      GroupPanel g = addGroupFrom(new Group(o, List.of(), false));
      g.addCondition(null);
      return g;
    }

    private GroupPanel addGroupFrom(Group sub) {
      GroupPanel g = new GroupPanel(this, sub, depth + 1);
      rows.add(g, "growx");
      relayout();
      changed();
      return g;
    }

    public void setOp(Op o) {
      op.setSelectedIndex(o.ordinal());
    }

    /** The group's NOT toggle (FILTERS 4.2). */
    public javax.swing.AbstractButton notToggle() {
      return not;
    }

    void removePart(Component p) {
      rows.remove(p);
      relayout();
      changed();
    }

    void duplicate(Component p) {
      if (root.conditionCount() >= FilterCompiler.MAX_CONDITIONS) {
        return;
      }
      int at = -1;
      Component[] cs = rows.getComponents();
      for (int i = 0; i < cs.length; i++) {
        if (cs[i] == p) {
          at = i;
        }
      }
      if (at < 0) {
        return;
      }
      FilterNode n = ((Part) p).node();
      Component copy;
      if (n instanceof Cond c) {
        copy = new CondRow(this, c);
      } else if (n instanceof Group g) {
        copy = new GroupPanel(this, g, depth + 1);
      } else {
        // an unfinished row: a fresh empty one
        copy = new CondRow(this, null);
      }
      rows.add(copy, "growx", at + 1);
      relayout();
      changed();
    }

    private void relayout() {
      rows.revalidate();
      rows.repaint();
      revalidate();
    }

    void enableAdds(boolean on) {
      addCond.setEnabled(on);
      addGroup.setEnabled(on);
      for (Component c : rows.getComponents()) {
        if (c instanceof GroupPanel g) {
          g.enableAdds(on);
        }
      }
    }

    @Override
    public FilterNode node() {
      List<FilterNode> items = new ArrayList<>();
      for (Component c : rows.getComponents()) {
        FilterNode n = ((Part) c).node();
        if (n != null) {
          items.add(n);
        }
      }
      if (items.isEmpty() && parent != null) {
        return null; // an empty group means nothing yet
      }
      return new Group(Op.values()[op.getSelectedIndex()], items, not.isSelected());
    }

    @Override
    public int unfinished() {
      int n = 0;
      for (Component c : rows.getComponents()) {
        n += ((Part) c).unfinished();
      }
      return n;
    }

    @Override
    public int conditionCount() {
      int n = 0;
      for (Component c : rows.getComponents()) {
        n += ((Part) c).conditionCount();
      }
      return n;
    }

    /** Rows and groups directly in this group (tests). */
    public List<Component> parts() {
      return List.of(rows.getComponents());
    }
  }

  /** One condition: NOT toggle, field, operator, value, remove (4.1). */
  public final class CondRow extends JPanel implements Part {
    private static final long serialVersionUID = 1L;
    private transient GroupPanel parent;
    private final JToggleButton not = new JToggleButton("not");
    final ConditionEditor editor;

    CondRow(GroupPanel parent, Cond c) {
      super(new MigLayout("insets 2, gap 4", "[][][grow,fill][]"));
      this.parent = parent;
      setName("condRow");
      setOpaque(false);
      not.setName("condNot");
      not.setToolTipText("Negate this condition");
      not.setSelected(c != null && c.not());
      not.addActionListener(e -> changed());
      editor = new ConditionEditor(bar.ctx(), bar.registry(), true, "builder");
      if (c != null) {
        editor.setCond(c);
      }
      editor.onChange(
          () -> {
            mark();
            changed();
          });
      JButton remove = new JButton("−");
      remove.setName("removeCondition");
      remove.setToolTipText("Remove this condition");
      remove.addActionListener(e -> this.parent.removePart(this));
      add(dragHandle(this));
      add(not);
      add(editor, "growx");
      add(remove);
      mark();
    }

    GroupPanel parentGroup() {
      return parent;
    }

    public ConditionEditor editor() {
      return editor;
    }

    public void setNot(boolean on) {
      not.setSelected(on);
      changed();
    }

    /** Unfinished: shown red (4.2). */
    private void mark() {
      setBorder(
          editor.complete()
              ? BorderFactory.createEmptyBorder(1, 1, 1, 1)
              : BorderFactory.createLineBorder(Tokens.DANGER.color()));
    }

    @Override
    public FilterNode node() {
      Cond c = editor.cond();
      return c == null ? null : not.isSelected() ? c.negate() : c;
    }

    @Override
    public int unfinished() {
      return editor.complete() ? 0 : 1;
    }

    @Override
    public int conditionCount() {
      return 1;
    }
  }

  /** All condition rows under a container (tests). */
  public static List<CondRow> rows(Container c) {
    List<CondRow> out = new ArrayList<>();
    for (Component k : c.getComponents()) {
      if (k instanceof CondRow r) {
        out.add(r);
      } else if (k instanceof Container ct) {
        out.addAll(rows(ct));
      }
    }
    return out;
  }
}
