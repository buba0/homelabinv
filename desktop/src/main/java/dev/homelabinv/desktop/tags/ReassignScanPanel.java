package dev.homelabinv.desktop.tags;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.scan.ReassignScan;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.scan.Beeper;
import dev.homelabinv.desktop.util.Background;
import java.awt.Color;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import net.miginfocom.swing.MigLayout;

/**
 * The bar of Reassign scan mode (LABEL-REASSIGN.md 5.3): the session's defaults, a large two-step
 * banner, the last message, and every finished pair with Undo. Scans arrive through {@link
 * #handle}; the window around it supplies {@link Hooks} for the dialogs.
 */
public final class ReassignScanPanel extends JPanel {
  private static final long serialVersionUID = 1L;

  static final String STEP1 = "Step 1 of 2 · Scan the label to move";
  static final String STEP2 =
      "Step 2 of 2 · Scan the device's current label, or press F4 to pick it";

  /** What the panel asks of its window. */
  public interface Hooks {
    /** The full Reassign dialog for this pair; {@code onDone} after it reassigned. */
    void decide(String code, Item to, Runnable onDone);

    /** F4: pick the device; {@code picked} gets it (not called on cancel). */
    void pick(Consumer<Item> picked);

    /** Mod+N: Add Item with {@code code} locked; {@code create} makes the item and the move. */
    void newItem(String code, Function<Map<String, Object>, Item> create, Consumer<Item> done);

    /** Mod+N with a blank tag at step 2: the Claim Tag dialog for {@code code}. */
    void claimNew(String code, Consumer<Item> done);

    /** Finish: "N labels moved", then print these items when any. */
    void finished(int moved, List<Item> toPrint);
  }

  private final transient AppContext ctx;
  private final transient ReassignScan session;
  private final transient Hooks hooks;
  private final JComboBox<String> fate =
      new JComboBox<>(new String[] {"Retire it", "Back to the blank tags"});
  private final JComboBox<String> printing =
      new JComboBox<>(new String[] {"Collect labels to print at the end", "Don't print"});
  private final JLabel banner = new JLabel(STEP1);
  private final JLabel message = new JLabel(" ");
  private final JPanel list = new JPanel(new MigLayout("insets 0, gap 2, wrap 1", "[grow,fill]"));
  private final List<JButton> undoButtons = new ArrayList<>();
  private boolean busy;

  public ReassignScanPanel(AppContext ctx, Hooks hooks) {
    super(new MigLayout("insets 6 8 6 8, gap 6, wrap 1, hidemode 3", "[grow,fill]"));
    this.ctx = ctx;
    this.hooks = hooks;
    this.session = new ReassignScan(ctx.db(), ctx.actor());
    setName("reassignScanBar");
    setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Color.GRAY));
    fate.setName("reassignFate");
    printing.setName("reassignPrint");
    fate.addActionListener(
        e ->
            session.fate(
                fate.getSelectedIndex() == 1
                    ? ReassignRequest.OldCodeFate.POOL
                    : ReassignRequest.OldCodeFate.RETIRE));
    JButton finish = new JButton("Finish");
    finish.setName("reassignFinish");
    finish.addActionListener(e -> finish());
    JPanel defaults = new JPanel(new MigLayout("insets 0, gap 6", "[][][][][][]push[]"));
    defaults.setOpaque(false);
    JLabel title = new JLabel("Reassign Mode");
    title.setFont(title.getFont().deriveFont(Font.BOLD));
    defaults.add(title);
    defaults.add(new JLabel("· Old owner: new code ·"));
    defaults.add(new JLabel("Device's old code:"));
    defaults.add(fate);
    defaults.add(new JLabel("Print:"));
    defaults.add(printing);
    defaults.add(finish);
    add(defaults);
    banner.setName("reassignBanner");
    banner.setOpaque(true);
    banner.setFont(banner.getFont().deriveFont(Font.BOLD, banner.getFont().getSize2D() * 1.8f));
    banner.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
    add(banner);
    message.setName("reassignMessage");
    add(message);
    list.setOpaque(false);
    list.setName("reassignPairs");
    add(list);
    showStep();
  }

  /** The session (tests, the Finish summary). */
  public ReassignScan session() {
    return session;
  }

  public String bannerText() {
    return banner.getText();
  }

  public String messageText() {
    return message.getText();
  }

  /** One scan, from the scan field or the burst catcher. */
  public void handle(String code) {
    if (busy) {
      Beeper.error();
      say(false, "Still working on the last scan");
      return;
    }
    run(() -> session.scan(code));
  }

  /** F4 at step 2: pick the device. */
  public void pick() {
    if (session.step() != ReassignScan.Step.DEVICE) {
      Beeper.error();
      say(false, "Scan the label to move first");
      return;
    }
    hooks.pick(item -> run(() -> session.pick(item)));
  }

  /** Mod+N at step 2: the device is new; Add Item opens with the label's code locked. */
  public void newItem() {
    String code = session.first();
    if (session.step() != ReassignScan.Step.DEVICE || code == null) {
      Beeper.error();
      say(false, "Scan the label to move first");
      return;
    }
    if (session.firstNeedsDecision()) {
      // a sold old owner needs "I understand": the full dialog, with B as a new item there
      session.cancel();
      Beeper.error();
      say(false, code + " was on a sold item · opening Reassign Label");
      showStep();
      hooks.decide(code, null, () -> recordAfterDialog(code));
      return;
    }
    if (session.firstIsBlank()) {
      // a blank tag onto a new item is plain Claim Tag (SPEC 6.6)
      session.cancel();
      showStep();
      hooks.claimNew(
          code,
          item -> {
            Beeper.rising();
            say(true, code + " claimed by " + item.name() + " (new item)");
          });
      return;
    }
    hooks.newItem(
        code,
        fields -> session.completeNew(code, fields, Map.of(), List.of()),
        item -> {
          Beeper.rising();
          say(true, code + " → " + item.name() + " (new item)");
          showStep();
          rebuildList();
        });
  }

  /** Esc: forget a half-done pair. Returns true when there was one. */
  public boolean cancel() {
    if (session.step() != ReassignScan.Step.DEVICE) {
      return false;
    }
    session.cancel();
    say(true, "Pair cancelled");
    showStep();
    return true;
  }

  /** Finish: summary, then the print dialog with what needs a label. */
  public void finish() {
    boolean collect = printing.getSelectedIndex() == 0;
    int moved = session.moved();
    List<UUID> ids = collect ? session.toPrint() : List.of();
    Background.run(
        () -> {
          ItemService items = new ItemService(ctx.db());
          List<Item> out = new ArrayList<>();
          for (UUID id : ids) {
            out.add(items.get(id));
          }
          return out;
        },
        out -> {
          session.cancel();
          say(true, moved + (moved == 1 ? " label moved" : " labels moved"));
          hooks.finished(moved, out);
        },
        e -> say(false, e.getMessage()));
  }

  private void run(java.util.function.Supplier<ReassignScan.Outcome> work) {
    busy = true;
    Background.run(
        work::get,
        o -> {
          busy = false;
          show(o);
        },
        e -> {
          busy = false;
          Beeper.error();
          say(false, e.getMessage());
          showStep();
        });
  }

  private void show(ReassignScan.Outcome o) {
    switch (o.kind()) {
      case FIRST -> {
        Beeper.high();
        say(true, o.message());
      }
      case DONE -> {
        Beeper.rising();
        say(true, o.message());
        rebuildList();
      }
      case ERROR -> {
        Beeper.error();
        say(false, o.message());
      }
      case DECIDE -> {
        Beeper.error();
        say(false, o.message() + " · opening Reassign Label");
        String code = o.code();
        hooks.decide(code, o.to(), () -> recordAfterDialog(code));
      }
    }
    showStep();
  }

  /** After Reassign Label finished a pair handed to it: add its row. */
  private void recordAfterDialog(String code) {
    Background.run(
        () -> session.recordLatest(code),
        p -> {
          if (p != null) {
            say(true, p.text());
            rebuildList();
          }
        },
        e -> {});
  }

  private void say(boolean ok, String text) {
    message.setText(text);
    message.setForeground(
        ok ? javax.swing.UIManager.getColor("Label.foreground") : new Color(0xb91c1c));
  }

  private void showStep() {
    boolean two = session.step() == ReassignScan.Step.DEVICE;
    banner.setText(two ? STEP2 : STEP1);
    banner.setToolTipText(two ? session.firstText() : null);
    banner.setBackground(two ? new Color(0xbfdbfe) : new Color(0xfef08a));
    banner.setForeground(new Color(0x111827));
    revalidate();
    repaint();
  }

  /** The finished pairs, newest first, each with Undo. */
  private void rebuildList() {
    list.removeAll();
    undoButtons.clear();
    List<ReassignScan.Pair> pairs = session.pairs();
    for (int i = pairs.size() - 1; i >= 0; i--) {
      ReassignScan.Pair p = pairs.get(i);
      JPanel row = new JPanel(new MigLayout("insets 0, gap 6", "[grow,fill][]"));
      row.setOpaque(false);
      boolean undone = session.undone(p);
      JLabel l =
          new JLabel(undone ? "<html><s>" + esc(p.text()) + "</s> (undone)</html>" : p.text());
      l.setName("reassignPair" + i);
      row.add(l);
      JButton undo = new JButton("Undo");
      undo.setName("reassignUndo" + i);
      undo.setEnabled(!undone);
      undo.addActionListener(
          e -> {
            undo.setEnabled(false);
            Background.run(
                () -> {
                  session.undo(p);
                  return null;
                },
                x -> {
                  say(true, "Undone: " + p.code() + " is back on its old item");
                  rebuildList();
                },
                err -> {
                  undo.setEnabled(true);
                  Beeper.error();
                  say(false, err.getMessage());
                });
          });
      undoButtons.add(undo);
      row.add(undo);
      list.add(row);
    }
    list.revalidate();
    SwingUtilities.invokeLater(this::repaint);
  }

  private static String esc(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }
}
