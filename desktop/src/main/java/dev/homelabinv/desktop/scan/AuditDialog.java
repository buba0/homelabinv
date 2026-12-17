package dev.homelabinv.desktop.scan;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.scan.AuditService;
import dev.homelabinv.core.scan.ScanProcessor;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import net.miginfocom.swing.MigLayout;

/**
 * The audit window (SPEC 7.5): Expected / Found / Problems side by side, a progress bar, and Finish
 * with a summary. Scans go here while it is open, from its own field or the scanner.
 */
public final class AuditDialog extends JDialog {
  private final AppContext ctx;
  private final MainFrame frame;
  private final AuditService audits;
  private final UUID sessionId;

  /** False for a filter audit without a location (FILTERS 7.2): no "here" to move to. */
  private final boolean located;

  private final ScanController sc;
  private final DefaultListModel<String> expected = new DefaultListModel<>();
  private final DefaultListModel<String> found = new DefaultListModel<>();
  private final DefaultListModel<String> problems = new DefaultListModel<>();
  private final JProgressBar progress = new JProgressBar();
  private final JLabel last = new JLabel(" ");
  private final dev.homelabinv.desktop.components.Picker<
          dev.homelabinv.desktop.components.Pickers.Found>
      picker;
  private final JTextField field;

  private AuditDialog(MainFrame frame, AuditService.Session s) {
    super(frame, "Audit – " + s.title(), ModalityType.MODELESS);
    this.frame = frame;
    this.ctx = frame.ctx();
    this.audits = new AuditService(ctx.db());
    this.sessionId = s.id();
    this.located = s.locationId() != null;
    this.sc = ScanController.of(frame);
    // FIXES F-05: suggestions while typing; Enter on a scan or unknown code sends it raw
    picker =
        dev.homelabinv.desktop.components.Pickers.itemOrLocation(
            ctx,
            "audit",
            code -> {
              picker().setValue(null);
              sc.handle(code);
            });
    picker.onChange(
        v -> {
          if (v != null) {
            String code = v.code();
            javax.swing.SwingUtilities.invokeLater(
                () -> {
                  picker.setValue(null);
                  sc.handle(code);
                });
          }
        });
    field = picker.field();
    field.setColumns(20);
    JPanel p =
        new JPanel(
            new MigLayout(
                "insets 10, wrap 3", "[grow,fill][grow,fill][grow,fill]", "[][][grow,fill][]"));
    field.setName("auditField");
    field.putClientProperty(ScanDispatcher.SCAN_TARGET, true); // FIXES B-02
    progress.setName("auditProgress");
    progress.setStringPainted(true);
    p.add(new JLabel("Scan:"), "span 3, split 3, growx 0");
    p.add(picker, "growx 0, w 240:300");
    p.add(last, "growx");
    p.add(new JLabel("Expected"));
    p.add(new JLabel("Found"));
    p.add(new JLabel("Problems"));
    JList<String> e = new dev.homelabinv.desktop.components.HList<>(expected);
    e.setName("auditExpected");
    JList<String> f = new dev.homelabinv.desktop.components.HList<>(found);
    f.setName("auditFound");
    JList<String> pr = new dev.homelabinv.desktop.components.HList<>(problems);
    pr.setName("auditProblems");
    p.add(new JScrollPane(e));
    p.add(new JScrollPane(f));
    p.add(new JScrollPane(pr));
    p.add(progress, "span 2");
    JButton finish = new JButton("Finish…");
    finish.setName("auditFinish");
    JButton close = new JButton("Close (keep open)");
    p.add(close, "split 2, growx 0, right");
    p.add(finish, "growx 0");
    setContentPane(p);
    close.addActionListener(a -> dispose());
    finish.addActionListener(a -> finish());
    sc.startAudit(sessionId, this, this::onScan);
    setSize(900, 520);
    setLocationRelativeTo(frame);
    reload();
  }

  private dev.homelabinv.desktop.components.Picker<dev.homelabinv.desktop.components.Pickers.Found>
      picker() {
    return picker;
  }

  @Override
  public void dispose() {
    sc.endAudit();
    super.dispose();
  }

  private void onScan(ScanProcessor.Outcome o) {
    last.setText(o.message());
    if (o.next() == ScanProcessor.Next.UNUSED_LABEL && o.result() != null) {
      unusedLabel(o.result().code(), o.message());
      return;
    }
    if (o.next() == ScanProcessor.Next.MISPLACED && o.item() != null && located) {
      Object[] opts = {"Move it here", "Leave it"};
      int c =
          JOptionPane.showOptionDialog(
              this,
              o.message() + "\nMove it here?",
              "Misplaced",
              JOptionPane.DEFAULT_OPTION,
              JOptionPane.QUESTION_MESSAGE,
              null,
              opts,
              opts[0]);
      if (c == 0) {
        Item i = o.item();
        Background.run(
            () -> audits.moveHere(ctx.actor(), sessionId, i.id()),
            x -> reload(),
            err -> ErrorDialog.show(this, err));
        return;
      }
    }
    if (o.ok() && o.item() != null && o.item().consumable()) {
      String n =
          JOptionPane.showInputDialog(
              this,
              "Counted quantity of "
                  + o.item().name()
                  + " (system: "
                  + (o.item().quantity() == null
                      ? "0"
                      : o.item().quantity().stripTrailingZeros().toPlainString())
                  + ")",
              o.item().quantity() == null
                  ? "0"
                  : o.item().quantity().stripTrailingZeros().toPlainString());
      if (n != null && !n.isBlank()) {
        try {
          BigDecimal counted = new BigDecimal(n.trim().replace(',', '.'));
          Item i = o.item();
          Background.run(
              () -> audits.count(ctx.actor(), sessionId, i.id(), counted),
              x -> reload(),
              err -> ErrorDialog.show(this, err));
          return;
        } catch (NumberFormatException ex) {
          last.setText("Not a number: " + n);
        }
      }
    }
    reload();
  }

  /**
   * PENDING-LABELS 7.7: "Unused label found at Rack A" with Fill… · Set draft location here · Void.
   * Choices without the permission are left out.
   */
  private void unusedLabel(String code, String message) {
    List<String> opts = new java.util.ArrayList<>();
    boolean editor = ctx.can(dev.homelabinv.core.domain.Action.EDIT_ITEMS);
    if (editor) {
      opts.add("Fill…");
      if (located) {
        opts.add("Set draft location here");
      }
      opts.add("Void…");
    }
    opts.add("Leave it");
    int c =
        JOptionPane.showOptionDialog(
            this,
            message,
            "Unused label found",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            opts.toArray(),
            opts.get(0));
    String pick = c < 0 ? "Leave it" : opts.get(c);
    switch (pick) {
      case "Fill…" -> {
        dev.homelabinv.desktop.labels.FillWindow.open(frame, code);
        reload();
      }
      case "Set draft location here" ->
          Background.run(
              () -> audits.tagHere(ctx.actor(), sessionId, code),
              x -> {
                last.setText(code + " tagged here (still waiting to be filled)");
                reload();
              },
              err -> ErrorDialog.show(this, err));
      case "Void…" -> {
        Object[] reasons = {"misprinted", "damaged", "lost", "other"};
        Object r =
            JOptionPane.showInputDialog(
                this,
                "Why is " + code + " thrown away?",
                "Void",
                JOptionPane.QUESTION_MESSAGE,
                null,
                reasons,
                reasons[1]);
        if (r == null) {
          reload();
          return;
        }
        String note =
            "other".equals(r)
                ? JOptionPane.showInputDialog(this, "Say why:", "Void", JOptionPane.PLAIN_MESSAGE)
                : null;
        Background.run(
            () ->
                new dev.homelabinv.core.service.LabelPoolService(ctx.db())
                    .voidLabels(
                        ctx.actor(),
                        List.of(code),
                        dev.homelabinv.core.service.LabelPoolService.VoidReason.valueOf(
                            r.toString().toUpperCase(java.util.Locale.ROOT)),
                        note),
            x -> {
              last.setText(code + " voided");
              reload();
            },
            err -> ErrorDialog.show(this, err));
      }
      default -> reload();
    }
  }

  private void reload() {
    Background.run(
        () -> audits.state(sessionId),
        st -> {
          expected.clear();
          found.clear();
          problems.clear();
          st.expected().forEach(i -> expected.addElement(i.assetTag() + "  " + i.name()));
          st.found().forEach(i -> found.addElement(i.assetTag() + "  " + i.name()));
          for (AuditService.ScanOutcome p : st.problems()) {
            problems.addElement(
                switch (p.result()) {
                  case "misplaced" -> p.item().assetTag() + "  belongs in " + p.livesIn();
                  // LABEL-REASSIGN 6.4
                  case "old_label" -> "Old label found  " + p.code();
                  // PENDING-LABELS 7.7
                  case "unused_label" -> "Unused label found  " + p.code();
                  default -> "unknown  " + p.code();
                });
          }
          progress.setMaximum(Math.max(1, st.expectedTotal()));
          progress.setValue(st.foundCount());
          progress.setString(st.foundCount() + " / " + st.expectedTotal() + " found");
        },
        e -> ErrorDialog.show(this, e));
  }

  private void finish() {
    if (JOptionPane.showConfirmDialog(
            this, "Finish this audit?", "Finish", JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) {
      return;
    }
    Background.run(
        () -> audits.finish(ctx.actor(), sessionId),
        sum -> {
          dispose();
          summary(sum);
        },
        e -> ErrorDialog.show(this, e));
  }

  private void summary(AuditService.Summary sum) {
    JDialog d = new JDialog(frame, "Audit finished", ModalityType.APPLICATION_MODAL);
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 1", "[grow,fill,420]", "[][grow,fill][]"));
    p.add(
        new JLabel(
            sum.found()
                + " found, "
                + sum.missing().size()
                + " missing, "
                + sum.movedHere()
                + " moved here, "
                + sum.unknown()
                + " unknown"
                + (sum.oldLabels() == 0 ? "" : ", " + sum.oldLabels() + " old label(s) found")
                + (sum.unusedLabels() == 0
                    ? ""
                    : ", " + sum.unusedLabels() + " unused label(s) found")));

    DefaultListModel<Item> m = new DefaultListModel<>();
    sum.missing().forEach(m::addElement);
    JList<Item> list = new dev.homelabinv.desktop.components.HList<>(m);
    list.setName("auditMissing");
    list.setCellRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof Item it) {
              setText(it.assetTag() + "  " + it.name());
            }
            return this;
          }
        });
    p.add(new JScrollPane(list));
    if (!sum.notes().isEmpty()) {
      JLabel notes =
          new JLabel(
              "<html>"
                  + String.join(
                      "<br>",
                      sum.notes().stream()
                          .map(n -> n.replace("&", "&amp;").replace("<", "&lt;"))
                          .toList())
                  + "</html>");
      notes.setName("auditPairNotes");
      p.add(notes);
    }
    JButton lost = new JButton("Mark lost");
    JButton setLoc = new JButton("Set location…");
    JButton ignore = new JButton("Ignore");
    JButton done = new JButton("Done");
    lost.addActionListener(
        a -> {
          for (Item i : list.getSelectedValuesList()) {
            Background.run(
                () -> audits.markLost(ctx.actor(), i, null),
                x -> m.removeElement(i),
                err -> ErrorDialog.show(d, err));
          }
        });
    setLoc.addActionListener(
        a -> {
          List<Item> sel = list.getSelectedValuesList();
          if (!sel.isEmpty()) {
            dev.homelabinv.desktop.dialogs.MoveDialog.open(
                d, ctx, sel, () -> sel.forEach(m::removeElement));
          }
        });
    ignore.addActionListener(a -> list.getSelectedValuesList().forEach(m::removeElement));
    done.addActionListener(a -> d.dispose());
    p.add(lost, "split 4, growx 0");
    p.add(setLoc, "growx 0");
    p.add(ignore, "growx 0");
    p.add(done, "growx 0, gapleft push");
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(frame);
    d.setVisible(true);
    frame.nav().refresh();
  }

  /** Location screen → Start audit (or reopen the open one). */
  public static void start(MainFrame frame, Location l) {
    int inc =
        JOptionPane.showConfirmDialog(
            frame,
            "Include sub-locations?",
            "Start audit – " + l.code(),
            JOptionPane.YES_NO_CANCEL_OPTION);
    if (inc == JOptionPane.CANCEL_OPTION || inc == JOptionPane.CLOSED_OPTION) {
      return;
    }
    AppContext ctx = frame.ctx();
    Background.run(
        () -> new AuditService(ctx.db()).start(ctx.actor(), l.id(), inc == JOptionPane.YES_OPTION),
        s -> new AuditDialog(frame, s).setVisible(true),
        e -> ErrorDialog.show(frame, e));
  }

  public static void reopen(MainFrame frame, AuditService.Session s) {
    new AuditDialog(frame, s).setVisible(true);
  }
}
