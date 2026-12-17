package dev.homelabinv.desktop.views;

import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Component;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import javax.swing.ButtonGroup;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;
import net.miginfocom.swing.MigLayout;

/**
 * "Which items?" for the uses of a filter elsewhere (FILTERS 7.2): the current Items filter or a
 * saved view, with the number of matching items shown before anything happens. Print → Labels For…,
 * New Audit from Filter…, Reports' "Limit to".
 */
public final class FilterPick extends JDialog {
  private static final long serialVersionUID = 1L;

  /** What was picked: the filter, a label for titles, its count, the view (null = current). */
  public record Choice(FilterSpec spec, String label, int count, View view) {}

  final JRadioButton current = new JRadioButton();
  final JRadioButton byView = new JRadioButton("Saved view:");
  final JComboBox<View> views = new JComboBox<>();
  final JLabel count = new JLabel(" ");
  final JButton ok = new JButton();
  private final transient AppContext ctx;
  private final transient FilterSpec currentSpec;
  private final String currentLabel;
  private final transient IntFunction<String> okText;
  private transient Choice choice;
  private int generation;

  private FilterPick(
      Component owner,
      AppContext ctx,
      String title,
      FilterSpec currentSpec,
      String currentLabel,
      IntFunction<String> okText,
      JComponent extra) {
    super(SwingUtilities.getWindowAncestor(owner), title, ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    this.currentSpec = currentSpec == null ? FilterSpec.empty("items") : currentSpec;
    this.currentLabel = currentLabel;
    this.okText = okText;
    setName("filterPick");
    current.setName("pickCurrent");
    byView.setName("pickView");
    views.setName("pickViewCombo");
    count.setName("pickCount");
    ok.setName("pickOk");
    current.setText(
        this.currentSpec.isEmpty()
            ? "All items (the Items list has no filter)"
            : "Current Items filter");
    ButtonGroup g = new ButtonGroup();
    g.add(current);
    g.add(byView);
    current.setSelected(true);
    views.setEnabled(false);
    views.setRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof View vw) {
              setText(
                  vw.name()
                      + switch (vw.kind()) {
                        case MINE -> "";
                        case SHARED -> "  (shared)";
                        case BUILTIN -> "  (built-in)";
                      });
            }
            return this;
          }
        });
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 2", "[][grow,fill]"));
    p.add(current, "span 2");
    p.add(byView);
    p.add(views, "w 260!");
    if (extra != null) {
      p.add(extra, "span 2, growx, gaptop 6");
    }
    p.add(count, "span 2, gaptop 8");
    JButton cancel = new JButton("Cancel");
    cancel.setName("pickCancel");
    p.add(ok, "span 2, split 2, tag ok, gaptop 8");
    p.add(cancel, "tag cancel");
    setContentPane(p);
    getRootPane().setDefaultButton(ok);
    current.addActionListener(e -> recount());
    byView.addActionListener(
        e -> {
          views.setEnabled(true);
          recount();
        });
    current.addActionListener(e -> views.setEnabled(false));
    views.addActionListener(e -> recount());
    cancel.addActionListener(e -> dispose());
    ok.addActionListener(
        e -> {
          if (choice != null && choice.count() > 0) {
            Choice c = choice;
            dispose();
            picked.accept(c);
          }
        });
    pack();
    setMinimumSize(getSize());
    setLocationRelativeTo(owner);
  }

  private transient Consumer<Choice> picked = c -> {};

  /**
   * Opens the dialog (modal). {@code okText} turns the count into the button text ("Print 23
   * Labels…"); {@code extra} adds fields (a name); {@code then} runs with the choice when the user
   * goes on, never for 0 items.
   */
  public static void open(
      Component owner,
      AppContext ctx,
      String title,
      FilterSpec currentSpec,
      String currentLabel,
      IntFunction<String> okText,
      JComponent extra,
      Consumer<Choice> then) {
    create(owner, ctx, title, currentSpec, currentLabel, okText, extra).showFor(then);
  }

  /** The dialog, not shown yet: add {@link #onViewPicked} and then {@link #showFor(Consumer)}. */
  public static FilterPick create(
      Component owner,
      AppContext ctx,
      String title,
      FilterSpec currentSpec,
      String currentLabel,
      IntFunction<String> okText,
      JComponent extra) {
    return new FilterPick(owner, ctx, title, currentSpec, currentLabel, okText, extra);
  }

  /** Called with the view when the user picks one (e.g. to name an audit after it). */
  public FilterPick onViewPicked(Consumer<View> c) {
    views.addActionListener(
        e -> {
          if (byView.isSelected() && views.getSelectedItem() instanceof View v) {
            c.accept(v);
          }
        });
    byView.addActionListener(
        e -> {
          if (views.getSelectedItem() instanceof View v) {
            c.accept(v);
          }
        });
    return this;
  }

  /** Shows the dialog (modal); {@code then} gets the choice. */
  public void showFor(Consumer<Choice> then) {
    picked = then;
    loadViews();
    recount();
    setVisible(true);
  }

  private void loadViews() {
    Background.run(
        () -> new ViewService(ctx.db()).list(ctx.actor(), "items"),
        (List<View> list) -> {
          DefaultComboBoxModel<View> m = new DefaultComboBoxModel<>();
          list.forEach(m::addElement);
          views.setModel(m);
          byView.setEnabled(!list.isEmpty());
          if (byView.isSelected()) {
            recount();
          }
        },
        e -> ErrorDialog.show(this, e));
  }

  /** Picks a view (tests, and callers that start from one). */
  void selectView(View v) {
    byView.setSelected(true);
    views.setEnabled(true);
    for (int i = 0; i < views.getItemCount(); i++) {
      if (views.getItemAt(i).id().equals(v.id())) {
        views.setSelectedIndex(i);
      }
    }
    recount();
  }

  private void recount() {
    int gen = ++generation;
    choice = null;
    ok.setEnabled(false);
    ok.setText(okText.apply(-1));
    count.setText("Counting…");
    View v = byView.isSelected() ? (View) views.getSelectedItem() : null;
    if (byView.isSelected() && v == null) {
      count.setText("Pick a view.");
      return;
    }
    ViewService vs = new ViewService(ctx.db());
    SearchService ss = new SearchService(ctx.db());
    Background.run(
        () -> {
          FilterSpec spec = v == null ? currentSpec : vs.spec(v);
          return new Choice(spec, v == null ? currentLabel : v.name(), ss.count(spec), v);
        },
        c -> {
          if (gen != generation) {
            return; // a newer pick
          }
          choice = c;
          count.setText(
              c.count() == 0
                  ? "No items match."
                  : c.count() + (c.count() == 1 ? " item matches." : " items match."));
          ok.setText(okText.apply(c.count()));
          ok.setEnabled(c.count() > 0);
        },
        e -> {
          if (gen == generation) {
            count.setText("Can't count: " + e.getMessage());
          }
        });
  }

  /** The current choice (null while counting). */
  Choice choice() {
    return choice;
  }
}
