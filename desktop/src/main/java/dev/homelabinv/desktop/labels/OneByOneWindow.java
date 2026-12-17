package dev.homelabinv.desktop.labels;

import dev.homelabinv.core.domain.LabelJob;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.error.PrinterException;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Buttons;
import dev.homelabinv.desktop.ui.Toast;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import java.awt.Font;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.WindowConstants;
import net.miginfocom.swing.MigLayout;

/**
 * Print One by One (PENDING-LABELS.md 3.6, MUST): the DYMO LabelManager 280 has a manual cutter, so
 * the next label is sent only when you press Next. Each label goes pending as soon as it is
 * printed; Stop (Esc) leaves the rest reserved. One session per DYMO at a time.
 */
public final class OneByOneWindow extends JDialog {
  private static final long serialVersionUID = 1L;

  /**
   * Sends one label and returns once the printer reports it printed (throws with the printer's
   * message when it fails). Returns true when the print was already recorded on the label (the
   * direct-print hook or the agent did it), false when the window should record it.
   */
  @FunctionalInterface
  public interface Sender {
    boolean send(String code) throws Exception;
  }

  /** Who is printing a batch on a DYMO (3.6 rule 1). In-process only: see DECISIONS.md. */
  record Session(String user, int index, int total) {}

  static final Map<String, Session> SESSIONS = new ConcurrentHashMap<>();

  private enum Step {
    SENDING,
    PRINTED,
    FAILED,
    DONE
  }

  private final AppContext ctx;
  private final Printer printer;
  private final LabelTemplate template;
  private final Sender sender;
  private final String key;
  private final List<String> steps = new ArrayList<>(); // one entry per copy, in order
  private final int copies;
  private int at;
  private int printed;
  private int skipped;
  private Step step;
  private final java.util.Set<String> donePrinted = new java.util.LinkedHashSet<>();
  private final JLabel counter = new JLabel();
  private final JLabel code = new JLabel();
  private final JLabel preview = new JLabel();
  private final JLabel status = new JLabel(" ");
  private final JButton again = new JButton("Print Again");
  private final JButton skip = new JButton("Skip");
  private final JButton stop = new JButton("Stop");
  private final JButton next = Buttons.primary("Next ▸");
  private final JButton close = Buttons.primary("Close");
  private Runnable onClosed = () -> {};

  private OneByOneWindow(
      Window owner,
      AppContext ctx,
      Printer printer,
      LabelTemplate template,
      List<String> codes,
      int copies,
      Sender sender) {
    super(owner, title(printer), ModalityType.MODELESS); // it can stay in the background
    this.ctx = ctx;
    this.printer = printer;
    this.template = template;
    this.sender = sender;
    this.copies = Math.max(1, copies);
    this.key = key(printer);
    for (String c : codes) {
      for (int k = 0; k < this.copies; k++) {
        steps.add(c); // copies go one at a time too: copy 1, Next, copy 2, Next
      }
    }
    setName("oneByOne");
    counter.setName("oboCounter");
    code.setName("oboCode");
    code.setFont(code.getFont().deriveFont(Font.BOLD, (float) Ui.px(20)));
    status.setName("oboStatus");
    again.setName("oboAgain");
    skip.setName("oboSkip");
    stop.setName("oboStop");
    next.setName("oboNext");
    close.setName("oboClose");
    preview.setName("oboPreview");
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1, hidemode 3", "[grow,fill]"));
    p.add(counter);
    p.add(code, "split 2");
    p.add(preview, "gapleft 16");
    p.add(status, "gaptop 8");
    p.add(again, "split 5, gaptop 12, growx 0");
    p.add(skip, "growx 0");
    p.add(stop, "growx 0");
    p.add(next, "pushx, right, growx 0");
    p.add(close, "right, growx 0");
    setContentPane(p);
    again.addActionListener(e -> again());
    skip.addActionListener(e -> skip());
    stop.addActionListener(e -> stop());
    next.addActionListener(e -> next());
    close.addActionListener(e -> dispose());
    JComponent rp = getRootPane();
    rp.registerKeyboardAction(
        e -> stop(),
        KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
        JComponent.WHEN_IN_FOCUSED_WINDOW);
    for (int k : new int[] {KeyEvent.VK_ENTER, KeyEvent.VK_SPACE}) {
      rp.registerKeyboardAction(
          e -> {
            if (next.isEnabled() && next.isVisible()) {
              next();
            } else if (close.isVisible()) {
              dispose();
            }
          },
          KeyStroke.getKeyStroke(k, 0),
          JComponent.WHEN_IN_FOCUSED_WINDOW);
    }
    setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
    addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowClosing(java.awt.event.WindowEvent e) {
            stop(); // closing it means Stop
          }
        });
    setMinimumSize(Ui.size(460, 200));
  }

  private static String title(Printer p) {
    return "Printing on " + p.name() + (p.viaAgent() ? " (agent: " + p.agentName() + ")" : "");
  }

  private static String key(Printer p) {
    return p.id() != null ? p.id().toString() : p.name();
  }

  /**
   * Starts a session on {@code printer} (refused while another one runs there, 3.6) with the real
   * sender: one print job per label and copy.
   */
  public static OneByOneWindow start(
      Window owner,
      AppContext ctx,
      Printer printer,
      LabelTemplate template,
      List<String> codes,
      int copies,
      Runnable onClosed) {
    return start(
        owner, ctx, printer, template, codes, copies, realSender(ctx, printer, template), onClosed);
  }

  /** The same with a given sender (tests use a stub). Null when the DYMO is busy. */
  public static OneByOneWindow start(
      Window owner,
      AppContext ctx,
      Printer printer,
      LabelTemplate template,
      List<String> codes,
      int copies,
      Sender sender,
      Runnable onClosed) {
    String k = key(printer);
    Session busy = SESSIONS.get(k);
    if (busy != null) {
      JOptionPane.showMessageDialog(
          owner,
          busyText(printer, busy),
          "Printing on " + printer.name(),
          JOptionPane.INFORMATION_MESSAGE);
      return null;
    }
    OneByOneWindow w = new OneByOneWindow(owner, ctx, printer, template, codes, copies, sender);
    w.onClosed = onClosed == null ? () -> {} : onClosed;
    SESSIONS.put(k, new Session(ctx.user().username(), 1, w.steps.size()));
    w.pack();
    w.setLocationRelativeTo(owner);
    w.setVisible(true);
    w.send(); // label 1 goes at once: nothing needs cutting yet
    return w;
  }

  /** "The DYMO is printing a batch for bob (label 4 of 10). Try again when it's done." */
  static String busyText(Printer p, Session s) {
    String name = p.family().equals("dymo_d1") ? "The DYMO" : p.name();
    return name
        + " is printing a batch for "
        + s.user()
        + " (label "
        + s.index()
        + " of "
        + s.total()
        + "). Try again when it's done.";
  }

  /** One job per label: a direct print returns once sent; an agent's job is watched until done. */
  static Sender realSender(AppContext ctx, Printer printer, LabelTemplate template) {
    return c -> {
      PrintService ps = new PrintService(ctx.db());
      PrintService.Outcome o =
          ps.print(ctx.actor(), printer, template, List.of(PrintService.blankTarget(c)), 1);
      if (!"queued".equals(o.mode())) {
        return true; // printed here: PrintService marked it pending (3.3 step 3)
      }
      long end = System.currentTimeMillis() + 5 * 60_000;
      while (System.currentTimeMillis() < end) {
        LabelJob j = ps.job(o.jobId());
        switch (j.status()) {
          case "printed" -> {
            return true; // the agent's jobPrinted hook marked it
          }
          case "failed", "cancelled" ->
              throw new PrinterException(
                  j.error() == null || j.error().isBlank()
                      ? "The print job " + j.status() + "."
                      : j.error());
          default -> Thread.sleep(500);
        }
      }
      throw new PrinterException(
          "The agent " + printer.agentName() + " hasn't printed the label yet.");
    };
  }

  // ---------------------------------------------------------------- the steps

  private void send() {
    step = Step.SENDING;
    String c = steps.get(at);
    SESSIONS.put(key, new Session(ctx.user().username(), at + 1, steps.size()));
    counter.setText(
        "Label "
            + (at + 1)
            + " of "
            + steps.size()
            + (copies > 1 ? " (copy " + (at % copies + 1) + " of " + copies + ")" : ""));
    code.setText(c);
    status.setText("Printing…");
    status.setForeground(Tokens.MUTED_TEXT.color());
    again.setText("Print Again");
    buttons();
    renderPreview(c);
    Background.run(
        () -> {
          boolean recorded = sender.send(c);
          if (!recorded) {
            ctx.db()
                .jdbi()
                .useTransaction(
                    h ->
                        LabelPoolService.printed(
                            h, List.of(c), template == null ? null : template.id(), printer.id()));
          }
          return c;
        },
        x -> {
          if (!isDisplayable()) {
            return;
          }
          step = Step.PRINTED;
          printed++;
          donePrinted.add(x);
          FillWindow.changed(); // this label is pending now, not at the end of the batch
          status.setText("● Printed. Cut it off, then press Next.");
          status.setForeground(Tokens.SUCCESS.color());
          if (at == steps.size() - 1) {
            finish();
            return;
          }
          buttons();
          next.requestFocusInWindow();
        },
        e -> {
          if (!isDisplayable()) {
            return;
          }
          step = Step.FAILED; // nothing advances on its own
          status.setText("✕ " + (e.getMessage() == null ? e.toString() : e.getMessage()));
          status.setForeground(Tokens.DANGER.color());
          again.setText("Try Again");
          buttons();
        });
  }

  private void renderPreview(String c) {
    if (template == null) {
      preview.setIcon(null);
      return;
    }
    Background.run(
        () -> {
          List<BufferedImage> imgs =
              PrintService.renderEach(
                      printer, List.of(template), List.of(PrintService.blankTarget(c)), 1)
                  .previews();
          return imgs.isEmpty() ? null : imgs.get(0);
        },
        img ->
            preview.setIcon(
                img == null
                    ? null
                    : new ImageIcon(PrintNewLabelsDialog.realSize(img, printer.dpi()))),
        e -> preview.setIcon(null));
  }

  private void buttons() {
    boolean sending = step == Step.SENDING;
    boolean done = step == Step.DONE;
    next.setEnabled(step == Step.PRINTED); // MUST: disabled until the job reports printed
    again.setEnabled(!sending && !done);
    skip.setEnabled(step == Step.FAILED || step == Step.PRINTED);
    stop.setEnabled(!done);
    next.setVisible(!done);
    again.setVisible(!done);
    skip.setVisible(!done);
    stop.setVisible(!done);
    close.setVisible(done);
  }

  private void next() {
    if (step != Step.PRINTED) {
      return;
    }
    at++;
    send();
  }

  /** Print Again (crooked tape) or Try Again (after a failure): the same code once more. */
  private void again() {
    if (step == Step.SENDING || step == Step.DONE) {
      return;
    }
    if (step == Step.PRINTED) {
      printed--; // printed once more: counted once
    }
    send();
  }

  /** Skip: leaves this label reserved (when it didn't print) and moves on. */
  private void skip() {
    if (step != Step.FAILED && step != Step.PRINTED) {
      return;
    }
    if (step == Step.FAILED) {
      skipped++;
    }
    if (at == steps.size() - 1) {
      finish();
      return;
    }
    at++;
    send();
  }

  private void finish() {
    step = Step.DONE;
    counter.setText("Done");
    code.setText(" ");
    preview.setIcon(null);
    status.setText(
        printed + (printed == 1 ? " label" : " labels") + " printed, " + skipped + " skipped.");
    status.setForeground(Tokens.TEXT.color());
    buttons();
    close.requestFocusInWindow();
  }

  /** Stop (Esc, or closing the window): everything not printed stays reserved. */
  private void stop() {
    if (step == Step.DONE) {
      dispose();
      return;
    }
    int notPrinted = (int) steps.stream().distinct().filter(c -> !donePrinted.contains(c)).count();
    Window o = getOwner();
    dispose();
    if (o != null) {
      Toast.show(
          o,
          "Stopped: "
              + donePrinted.size()
              + " printed, "
              + notPrinted
              + " still not printed (Print again on the batch carries on)");
    }
  }

  @Override
  public void dispose() {
    SESSIONS.remove(key);
    super.dispose();
    Runnable r = onClosed;
    onClosed = () -> {};
    r.run();
  }

  /** The codes printed in this session (tests). */
  public List<String> printedCodes() {
    return new ArrayList<>(donePrinted);
  }
}
