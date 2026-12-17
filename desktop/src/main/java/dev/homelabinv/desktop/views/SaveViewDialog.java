package dev.homelabinv.desktop.views;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.filter.ViewService.Input;
import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.ButtonBar;
import dev.homelabinv.desktop.ui.InlineMessage;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Window;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListCellRenderer;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import net.miginfocom.swing.MigLayout;

/**
 * Save / Save as View… (FILTERS.md 5.2): name, colour, what to keep, sidebar pin and shortcut,
 * sharing (editors and admins) and default view (for everyone: admins). Overwrites the open view
 * when the user may edit it; otherwise only Save as New. Errors (name taken, changed by someone
 * else) show inline.
 */
public final class SaveViewDialog extends JDialog {
  private static final long serialVersionUID = 1L;

  /** What the list shows now: the parts a view can keep. */
  public record Draft(String screen, FilterSpec spec, String sort, List<String> columns) {}

  /** Loaded before the dialog opens. */
  record Init(
      String suggested, Integer nextShortcut, Map<Integer, String> taken, boolean isDefault) {}

  private final transient AppContext ctx;
  private final transient Draft draft;
  private final transient View base;
  private final transient Consumer<View> onSaved;
  private final transient Init init;
  private final boolean overwrite;

  final JTextField name = Ui.named(new JTextField(28), "viewName");
  final JComboBox<String> colour = Ui.named(new JComboBox<>(), "viewColour");
  final JCheckBox keepFilter = Ui.named(new JCheckBox("Filter", true), "keepFilter");
  final JCheckBox keepSort = Ui.named(new JCheckBox("Sort", true), "keepSort");
  final JCheckBox keepColumns = Ui.named(new JCheckBox("Columns", true), "keepColumns");
  final JCheckBox keepGrouping = Ui.named(new JCheckBox("Grouping", false), "keepGrouping");
  final JCheckBox pin = Ui.named(new JCheckBox("Show in sidebar", true), "viewPin");
  final JComboBox<Integer> shortcut = Ui.named(new JComboBox<>(), "viewShortcut");
  final JRadioButton onlyMe = Ui.named(new JRadioButton("Only me", true), "shareOnlyMe");
  final JRadioButton everyone = Ui.named(new JRadioButton("Everyone"), "shareEveryone");
  final JCheckBox warn = Ui.named(new JCheckBox("Warn when not empty (amber badge)"), "viewWarn");

  /** FILTERS 7.2: a notification when the count goes from 0 to more. */
  final JCheckBox notifyMe =
      Ui.named(
          new JCheckBox("Notify me when items appear (count goes from 0 to more)"), "viewNotify");

  final JCheckBox isDefault =
      Ui.named(new JCheckBox("Default view for this screen"), "viewDefault");
  final JCheckBox defaultAll = Ui.named(new JCheckBox("for everyone"), "viewDefaultAll");
  final InlineMessage error = new InlineMessage(InlineMessage.Kind.ERROR, null);
  final JButton save = Ui.named(new JButton("Save"), "viewSave");
  final JButton saveNew = Ui.named(new JButton("Save as New"), "viewSaveNew");
  private final JButton cancel = Ui.named(new JButton("Cancel"), "viewCancel");

  /**
   * Opens the dialog for {@code draft}. {@code base} is the view being changed (or null for a new
   * one); {@code asNew} offers only Save as New. {@code onSaved} gets the saved view on the EDT.
   */
  public static void open(
      AppContext ctx, Window owner, Draft draft, View base, boolean asNew, Consumer<View> onSaved) {
    Background.run(
        () -> load(ctx, draft, base, asNew),
        init -> {
          SaveViewDialog d = new SaveViewDialog(ctx, owner, draft, base, asNew, onSaved, init);
          d.setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }

  private static Init load(AppContext ctx, Draft draft, View base, boolean asNew) {
    ViewService vs = new ViewService(ctx.db());
    String suggested;
    if (base != null) {
      suggested =
          asNew || !base.editableBy(ctx.actor())
              ? ViewsUi.freeName(vs, ctx, draft.screen(), base.name() + " copy")
              : base.name();
    } else {
      suggested = ViewsUi.freeName(vs, ctx, draft.screen(), vs.suggestName(draft.spec()));
    }
    Map<Integer, String> taken = new HashMap<>();
    for (View v : vs.pinned(ctx.actor())) {
      if (v.shortcut() != null) {
        taken.put(v.shortcut(), v.name());
      }
    }
    boolean isDefault =
        base != null
            && vs.defaultView(ctx.actor(), draft.screen())
                .filter(d -> d.id().equals(base.id()) && !d.defaultForAll())
                .isPresent();
    return new Init(suggested, vs.nextFreeShortcut(ctx.actor()), taken, isDefault);
  }

  @SuppressWarnings("this-escape")
  SaveViewDialog(
      AppContext ctx,
      Window owner,
      Draft draft,
      View base,
      boolean asNew,
      Consumer<View> onSaved,
      Init init) {
    super(
        owner,
        base != null && !asNew && base.editableBy(ctx.actor()) ? "Save View" : "Save as View",
        ModalityType.APPLICATION_MODAL);
    setName("saveViewDialog");
    this.ctx = ctx;
    this.draft = draft;
    this.base = base;
    this.onSaved = onSaved;
    this.init = init;
    this.overwrite = base != null && !asNew && base.editableBy(ctx.actor());
    boolean editing = base != null && overwrite;
    boolean admin = ctx.user().role() == Role.ADMIN;
    boolean canShare = ctx.can(Action.EDIT_ITEMS);

    name.setText(init.suggested());
    colour.addItem(null);
    ViewsUi.COLOURS.keySet().forEach(colour::addItem);
    colour.setRenderer(new ColourRenderer());
    shortcut.addItem(null);
    for (int i = 1; i <= 9; i++) {
      shortcut.addItem(i);
    }
    shortcut.setRenderer(new ShortcutRenderer(init.taken()));
    ButtonGroup g = new ButtonGroup();
    g.add(onlyMe);
    g.add(everyone);
    if (base != null) {
      colour.setSelectedItem(base.colour());
      keepSort.setSelected(base.sort() != null || draft.sort() != null);
      keepColumns.setSelected(base.columns() != null || draft.columns() != null);
      warn.setSelected(base.warnWhenNotEmpty());
      notifyMe.setSelected(base.notifyWhenFound());
    }
    if (editing) {
      pin.setSelected(base.pinned());
      shortcut.setSelectedItem(base.shortcut());
      everyone.setSelected(base.shared());
      onlyMe.setSelected(!base.shared());
      isDefault.setSelected(init.isDefault());
      defaultAll.setSelected(base.defaultForAll());
    } else {
      shortcut.setSelectedItem(init.nextShortcut());
    }
    keepSort.setEnabled(draft.sort() != null);
    keepColumns.setEnabled(draft.columns() != null);
    if (draft.sort() == null) {
      keepSort.setSelected(false);
    }
    if (draft.columns() == null) {
      keepColumns.setSelected(false);
    }
    keepGrouping.setEnabled(false);
    keepGrouping.setToolTipText("This list has no grouping yet");
    if (!canShare) {
      onlyMe.setSelected(true);
      onlyMe.setEnabled(false);
      everyone.setEnabled(false);
      everyone.setToolTipText("Viewers can't share views");
    }
    defaultAll.setVisible(admin);
    pin.addActionListener(e -> shortcut.setEnabled(pin.isSelected()));
    shortcut.setEnabled(pin.isSelected());

    JPanel p = new JPanel(new MigLayout(Ui.formLayout(), Ui.formColumns()));
    p.add(error, "span, growx");
    p.add(new JLabel("Name:"));
    p.add(name);
    p.add(new JLabel("Colour:"));
    p.add(colour, "growx 0");
    p.add(new JLabel("Save:"));
    JPanel keep = new JPanel(new MigLayout("insets 0, gap " + Ui.S8));
    keep.setOpaque(false);
    keep.add(keepFilter);
    keep.add(keepSort);
    keep.add(keepColumns);
    keep.add(keepGrouping);
    p.add(keep);
    p.add(new JLabel(""));
    p.add(pin);
    p.add(new JLabel("Shortcut:"));
    p.add(shortcut, "growx 0");
    p.add(new JLabel("Shared with:"));
    JPanel share = new JPanel(new MigLayout("insets 0, gap " + Ui.S8));
    share.setOpaque(false);
    share.add(onlyMe);
    share.add(everyone);
    p.add(share);
    p.add(new JLabel(""));
    JPanel dflt = new JPanel(new MigLayout("insets 0, gap " + Ui.S8 + ", hidemode 3"));
    dflt.setOpaque(false);
    dflt.add(isDefault);
    dflt.add(defaultAll);
    p.add(dflt);
    p.add(new JLabel(""));
    p.add(warn);
    p.add(new JLabel(""));
    p.add(notifyMe);
    if (base != null && !overwrite) {
      p.add(
          new JLabel(
              base.kind() == ViewService.Kind.BUILTIN
                  ? "Built-in views can't be changed: this saves a copy."
                  : "This view belongs to " + base.ownerName() + ": this saves a copy."),
          "span, gaptop " + Ui.S8);
    }
    save.setVisible(overwrite);
    if (!overwrite) {
      saveNew.setText("Save");
    }
    save.addActionListener(e -> submit(true));
    saveNew.addActionListener(e -> submit(false));
    cancel.addActionListener(e -> dispose());
    JPanel buttons =
        overwrite
            ? ButtonBar.of(getRootPane(), save, cancel, saveNew)
            : ButtonBar.of(getRootPane(), saveNew, cancel);
    p.add(buttons, "span, growx, gaptop " + Ui.S12);
    setContentPane(p);
    pack();
    setLocationRelativeTo(owner);
  }

  /** Saves: {@code over} overwrites the open view, else a new one. */
  void submit(boolean over) {
    error.setMessage(null);
    String n = name.getText().trim();
    if (n.isEmpty()) {
      error.setMessage("Give the view a name.");
      name.requestFocusInWindow();
      return;
    }
    FilterSpec spec = keepFilter.isSelected() ? draft.spec() : FilterSpec.empty(draft.screen());
    Input in =
        new Input(
            over ? base.id() : null,
            over ? base.version() : 0,
            draft.screen(),
            n,
            spec,
            keepSort.isSelected() ? draft.sort() : null,
            keepColumns.isSelected() ? draft.columns() : null,
            null,
            everyone.isSelected(),
            warn.isSelected(),
            notifyMe.isSelected(),
            (String) colour.getSelectedItem(),
            defaultAll.isVisible() && defaultAll.isSelected());
    boolean pinIt = pin.isSelected();
    Integer key = pinIt ? (Integer) shortcut.getSelectedItem() : null;
    boolean dflt = isDefault.isSelected();
    boolean wasDefault = over && init.isDefault();
    save.setEnabled(false);
    saveNew.setEnabled(false);
    Background.run(
        () -> {
          ViewService vs = new ViewService(ctx.db());
          View v = vs.save(ctx.actor(), in);
          vs.pin(ctx.actor(), v.id(), pinIt);
          if (pinIt && !Objects.equals(key, v.shortcut())) {
            vs.shortcut(ctx.actor(), v.id(), key);
          }
          if (dflt) {
            vs.setDefaultView(ctx.actor(), draft.screen(), v.id());
          } else if (wasDefault) {
            vs.setDefaultView(ctx.actor(), draft.screen(), null);
          }
          return vs.find(ctx.actor(), v.id()).orElse(v);
        },
        v -> {
          dispose();
          ViewsUi.changed();
          onSaved.accept(v);
        },
        e -> {
          save.setEnabled(true);
          saveNew.setEnabled(true);
          if (e instanceof StaleDataException) {
            error.setMessage(
                e.getMessage() + " Close this and open the view again, or Save as New.");
          } else if (e instanceof ValidationException || e instanceof PermissionDeniedException) {
            error.setMessage(e.getMessage());
            if (e instanceof ValidationException ve && "name".equals(ve.field())) {
              name.requestFocusInWindow();
              name.selectAll();
            }
          } else {
            ErrorDialog.show(this, e);
          }
          pack();
        });
  }

  /** The view this dialog changes, or null (tests). */
  View base() {
    return base;
  }

  /** A colour name with its dot. */
  private static final class ColourRenderer extends DefaultListCellRenderer {
    private static final long serialVersionUID = 1L;

    @Override
    public Component getListCellRendererComponent(
        JList<?> list, Object value, int index, boolean selected, boolean focus) {
      super.getListCellRendererComponent(list, value, index, selected, focus);
      String k = (String) value;
      setText(k == null ? "None" : Character.toUpperCase(k.charAt(0)) + k.substring(1));
      setIcon(k == null ? null : new Dot(ViewsUi.colour(k)));
      return this;
    }
  }

  /** "None", "1", "2 (Overdue)" — a taken number says which view has it now. */
  private static final class ShortcutRenderer extends DefaultListCellRenderer {
    private static final long serialVersionUID = 1L;
    private final Map<Integer, String> taken;

    ShortcutRenderer(Map<Integer, String> taken) {
      this.taken = new HashMap<>(taken);
    }

    @Override
    public Component getListCellRendererComponent(
        JList<?> list, Object value, int index, boolean selected, boolean focus) {
      super.getListCellRendererComponent(list, value, index, selected, focus);
      if (value == null) {
        setText("None");
      } else {
        String keys = dev.homelabinv.desktop.actions.Shortcuts.text("view.view" + value);
        String who = taken.get((Integer) value);
        setText(keys + (who == null ? "" : "  (now " + who + ")"));
      }
      return this;
    }
  }

  /** A small filled circle in a view's colour (sidebar, combo). */
  public static final class Dot implements Icon {
    private final Color c;

    public Dot(Color c) {
      this.c = c;
    }

    @Override
    public void paintIcon(Component comp, Graphics g, int x, int y) {
      Graphics2D g2 = (Graphics2D) g.create();
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g2.setColor(c);
      g2.fillOval(x + 2, y + 2, 8, 8);
      g2.dispose();
    }

    @Override
    public int getIconWidth() {
      return 12;
    }

    @Override
    public int getIconHeight() {
      return 12;
    }
  }
}
