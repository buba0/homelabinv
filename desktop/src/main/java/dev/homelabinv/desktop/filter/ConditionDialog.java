package dev.homelabinv.desktop.filter;

import dev.homelabinv.core.filter.Field;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Buttons;
import dev.homelabinv.desktop.ui.Ui;
import java.awt.Component;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import net.miginfocom.swing.MigLayout;

/**
 * Add filter / edit a chip (FILTERS.md 2.2): a searchable field list, then the operator and a typed
 * value. Apply (Enter) · Cancel (Esc). Not modal: the list stays usable behind it.
 */
public final class ConditionDialog extends JDialog {
  private static final long serialVersionUID = 1L;

  private final transient AppContext ctx;
  private final transient FieldRegistry registry;
  private final transient Consumer<Cond> onApply;
  private final JPanel body = new JPanel(new MigLayout("insets 0, wrap 1", "[grow,fill]"));
  private final JButton apply = Buttons.primary("Apply");
  private final JCheckBox not = new JCheckBox("Not");
  private transient ConditionEditor editor;
  private transient java.util.function.Supplier<dev.homelabinv.core.filter.FilterSpec> facets;

  private ConditionDialog(
      Window owner, AppContext ctx, FieldRegistry registry, String title, Consumer<Cond> onApply) {
    super(owner, title, ModalityType.MODELESS);
    this.ctx = ctx;
    this.registry = registry;
    this.onApply = onApply;
    setName("conditionDialog");
    apply.setName("applyFilter");
    apply.setEnabled(false);
    apply.addActionListener(e -> doApply());
    not.setName("conditionNot");
    not.setToolTipText("Keep the items that don't match");
    JButton cancel = new JButton("Cancel");
    cancel.setName("cancelFilter");
    cancel.addActionListener(e -> dispose());
    JPanel c =
        new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1", "[grow,fill]", "[grow,fill][]"));
    body.setOpaque(false);
    c.add(body, "grow");
    c.add(Buttons.bar(getRootPane(), apply, cancel));
    setContentPane(c);
    getRootPane()
        .registerKeyboardAction(
            e -> dispose(),
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW);
  }

  /**
   * Opens the dialog under {@code anchor}. {@code field} null: starts with the field list; {@code
   * initial} non-null: edits that condition.
   */
  public static ConditionDialog open(
      Component anchor,
      AppContext ctx,
      FieldRegistry registry,
      Field field,
      Cond initial,
      Predicate<String> pinned,
      Consumer<Field> togglePin,
      Consumer<Cond> onApply) {
    return open(anchor, ctx, registry, field, initial, pinned, togglePin, onApply, null);
  }

  /**
   * As above; {@code facets} gives the list's current filter for value counts in checklists
   * (FILTERS 2.2, 8.6), or null for none.
   */
  public static ConditionDialog open(
      Component anchor,
      AppContext ctx,
      FieldRegistry registry,
      Field field,
      Cond initial,
      Predicate<String> pinned,
      Consumer<Field> togglePin,
      Consumer<Cond> onApply,
      java.util.function.Supplier<dev.homelabinv.core.filter.FilterSpec> facets) {
    Window owner = anchor == null ? null : SwingUtilities.getWindowAncestor(anchor);
    ConditionDialog d =
        new ConditionDialog(
            owner, ctx, registry, initial == null ? "Add filter" : "Edit filter", onApply);
    d.facets = facets;
    // back to the list's window when done (no window manager may do it for us)
    d.addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowClosed(java.awt.event.WindowEvent e) {
            if (owner != null && owner.isShowing()) {
              owner.toFront();
              if (anchor != null && anchor.isShowing()) {
                anchor.requestFocusInWindow();
              }
            }
          }
        });
    if (initial != null) {
      d.showEditor(registry.byKey(initial.field()).orElse(field), initial);
    } else if (field != null) {
      d.showEditor(field, null);
    } else {
      FieldList list = new FieldList(registry, pinned, togglePin);
      list.onPick(f -> d.showEditor(f, null));
      d.body.add(new JLabel("Filter on"));
      d.body.add(list, "grow");
      d.pack();
      d.place(anchor);
      d.setVisible(true);
      SwingUtilities.invokeLater(() -> list.searchField().requestFocusInWindow());
      return d;
    }
    d.pack();
    d.place(anchor);
    d.setVisible(true);
    return d;
  }

  private void place(Component anchor) {
    if (anchor != null && anchor.isShowing()) {
      java.awt.Point p = anchor.getLocationOnScreen();
      setLocation(p.x, p.y + anchor.getHeight() + 2);
    } else {
      setLocationRelativeTo(getOwner());
    }
  }

  public ConditionEditor editor() {
    return editor;
  }

  private void showEditor(Field f, Cond initial) {
    body.removeAll();
    editor = new ConditionEditor(ctx, registry, false, "cond");
    editor.setFacets(facets);
    editor.onChange(() -> apply.setEnabled(editor.complete()));
    body.add(new JLabel(f.label()), "split 2");
    body.add(not, "growx 0, gapbefore push");
    editor.setField(f);
    if (initial != null) {
      editor.setCond(initial);
      not.setSelected(initial.not());
    }
    body.add(editor, "grow");
    apply.setEnabled(editor.complete());
    getRootPane().setDefaultButton(apply);
    body.revalidate();
    pack();
    SwingUtilities.invokeLater(() -> editor.focusTarget().requestFocusInWindow());
  }

  private void doApply() {
    if (editor == null) {
      return;
    }
    Cond c = editor.cond();
    if (c == null) {
      return;
    }
    if (not.isSelected()) {
      c = c.negate();
    }
    onApply.accept(c);
    dispose();
  }
}
