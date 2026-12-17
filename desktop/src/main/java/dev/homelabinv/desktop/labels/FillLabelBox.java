package dev.homelabinv.desktop.labels;

import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.Label;
import dev.homelabinv.core.service.LabelPoolService.Match;
import dev.homelabinv.core.service.LabelPoolService.State;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.ui.Buttons;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.UiState;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import net.miginfocom.swing.MigLayout;

/**
 * File → Fill Label… (PENDING-LABELS.md 5.1, Mod+Shift+K): one field and the last 5 codes. Takes
 * {@code HL-000612}, {@code hl612}, {@code 612}; a number under several prefixes shows the 7.2
 * picker. The label then goes through {@link FillWindow#open}, which explains filled, voided and
 * unknown codes.
 */
public final class FillLabelBox {
  static final String RECENT = "fill.recent";

  private FillLabelBox() {}

  /** What a typed value can mean: the matches, and which one to preselect (7.2). */
  public record Found(List<Match> matches, String preselect, List<String> waiting) {
    boolean isEmpty() {
      return matches.isEmpty();
    }
  }

  /** Off the EDT: the codes {@code typed} can mean, with what each one is. */
  public static Found find(LabelPoolService pool, String typed) {
    List<String> codes = pool.resolveTyped(typed);
    if (codes.isEmpty()) {
      return new Found(List.of(), null, List.of());
    }
    List<String> waiting = new ArrayList<>();
    for (String c : codes) {
      Optional<Label> l = pool.find(c);
      if (l.isPresent()
          && (l.get().state() == State.PENDING || l.get().state() == State.RESERVED)) {
        waiting.add(c);
      }
    }
    List<Match> matches =
        codes.size() == 1 ? List.of(new Match(codes.get(0), codes.get(0))) : pool.describe(codes);
    return new Found(matches, waiting.size() == 1 ? waiting.get(0) : null, waiting);
  }

  /**
   * The one label waiting to be filled that {@code typed} names, or null (Open by Tag, 5.1). A
   * number matching several waiting labels gives null: the picker there can't choose.
   */
  public static String waitingCode(AppContext ctx, String typed) {
    try {
      Found f = find(new LabelPoolService(ctx.db()), typed);
      return f.waiting().size() == 1 ? f.waiting().get(0) : null;
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** Fill &amp; Next: only labels waiting to be filled (pending or not printed). */
  static List<Match> candidates(LabelPoolService pool, String typed) {
    Found f = find(pool, typed);
    return f.matches().stream().filter(m -> f.waiting().contains(m.code())).toList();
  }

  /** Opens the box over the main window. */
  public static void open(MainFrame frame) {
    show(frame, frame.ctx(), frame, "Fill Label", true);
  }

  /** Opens the box over any window; the picked label opens in a Fill window. */
  public static void open(Window owner, AppContext ctx) {
    show(owner, ctx, owner instanceof MainFrame mf ? mf : null, "Fill Label", true);
  }

  /** Asks for a waiting label's code without opening it (7.4 "Save as draft of another label"). */
  static String ask(Window owner, AppContext ctx, String title) {
    return show(owner, ctx, null, title, false);
  }

  private static String show(
      Window owner, AppContext ctx, MainFrame frame, String title, boolean openIt) {
    LabelPoolService pool = new LabelPoolService(ctx.db());
    JDialog d = new JDialog(owner, title, JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("fillLabelBox");
    JTextField field = new JTextField(20);
    field.setName("fillLabelField");
    field.putClientProperty("JTextField.placeholderText", "HL-000612, hl612 or 612");
    JLabel error = new JLabel(" ");
    error.setName("fillLabelError");
    error.setForeground(Tokens.DANGER.color());
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1", "[grow,fill,320:]"));
    p.add(new JLabel("Which label? Scan it, or type its code or number."));
    p.add(field);
    p.add(error);
    String[] out = {null};
    List<String> recent = new ArrayList<>(UiState.getList(RECENT));
    if (!recent.isEmpty()) {
      p.add(Ui.secondaryLabel("Last filled"), "gaptop 4");
      JPanel links = new JPanel(new MigLayout("insets 0, gap 8"));
      for (String c : recent.subList(0, Math.min(5, recent.size()))) {
        JButton b = new JButton(c);
        b.setName("fillRecent." + c);
        b.putClientProperty("JButton.buttonType", "roundRect");
        b.addActionListener(e -> field.setText(c));
        b.setFocusable(false);
        links.add(b);
      }
      p.add(links);
    }
    JButton go = Buttons.primary(openIt ? "Fill" : "OK");
    go.setName("fillLabelGo");
    JButton cancel = new JButton("Cancel");
    cancel.addActionListener(e -> d.dispose());
    Runnable submit =
        () -> {
          String typed = field.getText().trim();
          if (typed.isEmpty()) {
            return;
          }
          go.setEnabled(false);
          Background.run(
              () -> find(pool, typed),
              f -> {
                go.setEnabled(true);
                List<Match> pickFrom =
                    openIt
                        ? f.matches()
                        : f.matches().stream().filter(m -> f.waiting().contains(m.code())).toList();
                if (pickFrom.isEmpty()) {
                  error.setText(
                      openIt
                          ? "Type a label's code, like HL-000612, or just its number."
                          : "No label " + typed + " is waiting to be filled.");
                  field.selectAll();
                  return;
                }
                String code =
                    pickFrom.size() == 1
                        ? pickFrom.get(0).code()
                        : NumberPicker.pick(d, typed, pickFrom, f.preselect());
                if (code == null) {
                  return;
                }
                out[0] = code;
                d.dispose();
              },
              e -> {
                go.setEnabled(true);
                error.setText(e.getMessage());
              });
        };
    go.addActionListener(e -> submit.run());
    field.addActionListener(e -> submit.run());
    p.add(Buttons.bar(d.getRootPane(), go, cancel));
    d.getRootPane()
        .registerKeyboardAction(
            e -> d.dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
    d.addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowOpened(java.awt.event.WindowEvent e) {
            field.requestFocusInWindow();
          }
        });
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
    if (out[0] != null && openIt) {
      remember(out[0]);
      FillWindow.open(owner, ctx, frame, out[0], false);
    }
    return out[0];
  }

  /** The last 5 codes typed here (5.1). */
  static void remember(String code) {
    List<String> recent = new ArrayList<>(UiState.getList(RECENT));
    recent.remove(code);
    recent.add(0, code);
    UiState.putList(RECENT, recent.subList(0, Math.min(5, recent.size())));
    UiState.save();
  }
}
