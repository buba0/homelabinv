package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.LabelJob;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import dev.homelabinv.desktop.util.UiState;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Image;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import javax.swing.DefaultComboBoxModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.Timer;
import net.miginfocom.swing.MigLayout;

/**
 * Print dialog (SPEC 6.7): printer (remembered per user), template (category default for that
 * printer family), copies 1–20, preview, Print. Queued jobs are polled every second: queued →
 * printing → printed | failed, with Retry.
 */
public final class PrintDialog extends JDialog {
  /** Shown in the template box for "each target's default". */
  static final String DEFAULT = "(category default)";

  private final AppContext ctx;
  private final PrintService ps;
  private final Callable<List<PrintService.Target>> targetsLoader;
  private Callable<List<PrintService.Target>> linkedLoader;
  private final javax.swing.JCheckBox alsoLinked =
      new javax.swing.JCheckBox("Also print linked items");
  private List<PrintService.Target> targets = List.of();
  private final JComboBox<Printer> printer = new JComboBox<>();
  private final JComboBox<Object> template = new JComboBox<>();
  private final JSpinner copies = new JSpinner(new SpinnerNumberModel(1, 1, 20, 1));
  private final JLabel preview = new JLabel();
  private final JLabel status = new JLabel(" ");
  private final JButton print = new JButton("Print");
  private final JButton retry = new JButton("Retry");
  private Timer poll;
  private UUID job;
  private long queuedSince;

  /** A queued job no agent picked up within this time gets Retry. */
  static final long STUCK_MS = 20_000;

  private PrintDialog(
      Window owner, AppContext ctx, String what, Callable<List<PrintService.Target>> loader) {
    super(owner, "Print labels – " + what, ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    this.ps = new PrintService(ctx.db());
    this.targetsLoader = loader;
    JPanel p =
        new JPanel(new MigLayout("insets 12, wrap 2", "[right][grow,fill," + Ui.px(320) + "]"));
    printer.setName("printer");
    template.setName("template");
    copies.setName("copies");
    print.setName("printButton");
    retry.setName("retryButton");
    status.setName("printStatus");
    preview.setName("preview");
    p.add(new JLabel("Printer"));
    p.add(printer);
    p.add(new JLabel("Template"));
    p.add(template);
    p.add(new JLabel("Copies"));
    p.add(copies, "growx 0, " + Ui.w(70));
    alsoLinked.setName("alsoPrintLinked");
    alsoLinked.setVisible(false);
    alsoLinked.addActionListener(a -> reloadTargets());
    p.add(alsoLinked, "skip 1");
    p.add(preview, "span 2, center, " + Ui.h(140));
    p.add(status, "span 2");
    JButton close = new JButton("Close");
    close.addActionListener(a -> dispose());
    retry.setVisible(false);
    p.add(retry, "span 2, split 3, tag left");
    p.add(print, "tag ok");
    p.add(close, "tag cancel");
    setContentPane(p);
    getRootPane().setDefaultButton(print);
    printer.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              javax.swing.JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof Printer pr) {
              setText(pr.name() + (pr.viaAgent() ? "  (via " + pr.agentName() + ")" : ""));
            }
            return this;
          }
        });
    template.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              javax.swing.JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof LabelTemplate t) {
              setText(t.name());
            }
            return this;
          }
        });
    printer.addActionListener(a -> printerChanged());
    template.addActionListener(a -> refreshPreview());
    print.addActionListener(a -> doPrint());
    retry.addActionListener(a -> doRetry());
    print.setEnabled(false);
    setSize(Ui.size(520, 400));
    setLocationRelativeTo(owner);
    load();
  }

  private String key() {
    return "print.printer." + ctx.actor().username();
  }

  private void load() {
    Background.run(
        () -> new Object[] {ps.printers(), targetsLoader.call()},
        r -> {
          @SuppressWarnings("unchecked")
          List<Printer> list = (List<Printer>) r[0];
          @SuppressWarnings("unchecked")
          List<PrintService.Target> tg = (List<PrintService.Target>) r[1];
          targets = tg;
          DefaultComboBoxModel<Printer> m = new DefaultComboBoxModel<>();
          list.forEach(m::addElement);
          printer.setModel(m);
          String remembered = UiState.getString(key(), null);
          for (Printer pr : list) {
            if (pr.name().equals(remembered)) {
              printer.setSelectedItem(pr);
            }
          }
          print.setEnabled(!list.isEmpty() && !targets.isEmpty());
          printerChanged();
        },
        e -> ErrorDialog.show(this, e));
  }

  /** F-04: "Also print linked items" adds each item's print-together links (or all links). */
  private void reloadTargets() {
    Callable<List<PrintService.Target>> l =
        alsoLinked.isSelected() && linkedLoader != null ? linkedLoader : targetsLoader;
    Background.run(
        l,
        tg -> {
          targets = tg;
          status.setText(tg.size() + (tg.size() == 1 ? " label" : " labels"));
          print.setEnabled(printer.getItemCount() > 0 && !targets.isEmpty());
          refreshPreview();
        },
        e -> ErrorDialog.show(this, e));
  }

  private void printerChanged() {
    Printer p = (Printer) printer.getSelectedItem();
    if (p == null) {
      return;
    }
    String kind = targets.isEmpty() ? "item" : targets.get(0).kind();
    Background.run(
        () -> ps.templatesFor(p, kind),
        list -> {
          DefaultComboBoxModel<Object> m = new DefaultComboBoxModel<>();
          m.addElement(DEFAULT);
          list.forEach(m::addElement);
          template.setModel(m);
          refreshPreview();
        },
        e -> ErrorDialog.show(this, e));
  }

  private LabelTemplate chosenTemplate() {
    return template.getSelectedItem() instanceof LabelTemplate t ? t : null;
  }

  private void refreshPreview() {
    Printer p = (Printer) printer.getSelectedItem();
    if (p == null || targets.isEmpty()) {
      return;
    }
    LabelTemplate t = chosenTemplate();
    Background.run(
        () -> ps.render(p, t, targets.subList(0, 1), 1).previews().get(0),
        img -> preview.setIcon(new ImageIcon(scaled(img, 460, 130))),
        e -> {
          preview.setIcon(null);
          status.setText(e.getMessage());
        });
  }

  public static Image scaled(BufferedImage img, int maxW, int maxH) {
    double k = Math.min((double) maxW / img.getWidth(), (double) maxH / img.getHeight());
    k = k >= 1 ? Math.floor(k) : k;
    int w = Math.max(1, (int) (img.getWidth() * k));
    int h = Math.max(1, (int) (img.getHeight() * k));
    BufferedImage out = new BufferedImage(w + 2, h + 2, BufferedImage.TYPE_INT_RGB);
    var g = out.createGraphics();
    g.setColor(Color.GRAY);
    g.fillRect(0, 0, w + 2, h + 2);
    g.drawImage(img.getScaledInstance(w, h, Image.SCALE_FAST), 1, 1, null);
    g.dispose();
    return out;
  }

  private void doPrint() {
    Printer p = (Printer) printer.getSelectedItem();
    if (p == null) {
      return;
    }
    UiState.putString(key(), p.name());
    LabelTemplate t = chosenTemplate();
    int n = (Integer) copies.getValue();
    print.setEnabled(false);
    retry.setVisible(false);
    job = null;
    queuedSince = 0;
    status.setForeground(javax.swing.UIManager.getColor("Label.foreground"));
    status.setText("Printing…");
    Background.run(
        () -> ps.print(ctx.actor(), p, t, targets, n),
        o -> {
          print.setEnabled(true);
          switch (o.mode()) {
            case "sent" -> status.setText("Sent to " + p.name() + ".");
            case "pdf" -> {
              status.setText("PDF saved: " + o.pdf());
              try {
                if (Desktop.isDesktopSupported()) {
                  Desktop.getDesktop().open(o.pdf().toFile());
                }
              } catch (Exception e) {
                status.setText(
                    "PDF saved: " + o.pdf() + " (can't open it: " + e.getMessage() + ")");
              }
            }
            default -> {
              job = o.jobId();
              status.setText("Queued" + (o.warning() == null ? "" : " – " + o.warning()));
              startPolling();
            }
          }
        },
        e -> {
          print.setEnabled(true);
          failed("Couldn't print on " + p.name() + ": " + reason(e));
        });
  }

  /** Shows a failure in red with Retry (FIXES: retry when the printer is unavailable or fails). */
  private void failed(String message) {
    status.setText("<html>" + message.replace("&", "&amp;").replace("<", "&lt;") + "</html>");
    status.setForeground(dev.homelabinv.desktop.ui.Tokens.DANGER.color());
    retry.setText("Retry");
    retry.setVisible(true);
    retry.requestFocusInWindow();
    pack();
  }

  /** The useful part of an error: the deepest message, with a hint for an unplugged DYMO. */
  static String reason(Throwable e) {
    Throwable c = e;
    while (c.getCause() != null && c.getMessage() == null) {
      c = c.getCause();
    }
    for (Throwable x = e; x != null; x = x.getCause()) {
      if (x instanceof dev.homelabinv.core.print.DymoNotFoundException) {
        return "the DYMO isn't connected. Plug it in or switch it on, then Retry.";
      }
    }
    String m = c.getMessage() == null ? c.getClass().getSimpleName() : c.getMessage();
    return m + " Check that the printer is on and connected, or pick another printer, then Retry.";
  }

  private void startPolling() {
    if (poll != null) {
      poll.stop();
    }
    poll =
        new Timer(
            1000,
            a ->
                Background.run(
                    () -> ps.job(job),
                    this::showJob,
                    e -> status.setText("Can't read the job: " + e.getMessage())));
    poll.start();
  }

  private void showJob(LabelJob j) {
    switch (j.status()) {
      case "queued" -> {
        if (queuedSince == 0) {
          queuedSince = System.currentTimeMillis();
        }
        if (System.currentTimeMillis() - queuedSince > STUCK_MS) {
          // the agent is offline or its printer is unavailable: offer Retry, keep watching
          if (!retry.isVisible()) {
            failed(
                "No print agent has picked up the job for "
                    + j.printerName()
                    + " yet. Is the agent running and the printer connected? Retry sends it again,"
                    + " or pick another printer first.");
          }
        } else {
          status.setText("Queued, waiting for agent…");
        }
      }
      case "claimed" -> {
        retry.setVisible(false);
        status.setForeground(javax.swing.UIManager.getColor("Label.foreground"));
        status.setText("Printing on " + j.claimedBy() + "…");
      }
      case "printed" -> {
        retry.setVisible(false);
        status.setForeground(javax.swing.UIManager.getColor("Label.foreground"));
        status.setText("Printed.");
        poll.stop();
      }
      case "failed" -> {
        poll.stop();
        failed("The printer reported an error: " + (j.error() == null ? "unknown" : j.error()));
      }
      default -> {
        status.setText(j.status());
        poll.stop();
      }
    }
  }

  /**
   * Retry: drops the old job (a failed one, or one no agent picked up) and prints again with the
   * dialog's current printer, template and copies, so another printer can be picked first.
   */
  private void doRetry() {
    retry.setVisible(false);
    if (poll != null) {
      poll.stop();
    }
    UUID old = job;
    if (old == null) {
      doPrint();
      return;
    }
    Background.run(
        () -> {
          try {
            ps.cancel(ctx.actor(), old);
          } catch (RuntimeException alreadyGone) {
            // printed or claimed meanwhile: nothing to cancel
          }
          return true;
        },
        ok -> doPrint(),
        e -> ErrorDialog.show(this, e));
  }

  @Override
  public void dispose() {
    if (poll != null) {
      poll.stop();
    }
    super.dispose();
  }

  // ---------- entry points ----------

  public static void forItems(Window owner, AppContext ctx, List<Item> items) {
    if (items.isEmpty()) {
      return;
    }
    PrintService ps = new PrintService(ctx.db());
    String what = items.size() == 1 ? items.get(0).assetTag() : items.size() + " items";
    PrintDialog d = new PrintDialog(owner, ctx, what, () -> ps.itemTargets(items));
    d.linkedLoader = () -> ps.itemTargets(withLinked(ctx, items));
    d.alsoLinked.setVisible(true);
    d.setVisible(true);
  }

  /**
   * The items plus their linked items: links whose type prints together, or every link when no link
   * of the selection prints together. Duplicates are dropped; order is kept.
   */
  static List<Item> withLinked(AppContext ctx, List<Item> items) {
    dev.homelabinv.core.service.LinkService links =
        new dev.homelabinv.core.service.LinkService(ctx.db());
    java.util.LinkedHashMap<UUID, Item> out = new java.util.LinkedHashMap<>();
    items.forEach(i -> out.put(i.id(), i));
    List<dev.homelabinv.core.service.LinkService.LinkView> all = new java.util.ArrayList<>();
    for (Item i : items) {
      all.addAll(links.links(i.id()));
    }
    boolean anyTogether = all.stream().anyMatch(v -> v.type().printTogether());
    for (var v : all) {
      if (!anyTogether || v.type().printTogether()) {
        out.putIfAbsent(v.other().id(), v.other());
      }
    }
    return List.copyOf(out.values());
  }

  public static void forLocation(Window owner, AppContext ctx, Location l) {
    PrintService ps = new PrintService(ctx.db());
    new PrintDialog(owner, ctx, l.code(), () -> List.of(ps.locationTarget(l))).setVisible(true);
  }

  public static void forTargets(
      Window owner, AppContext ctx, String what, List<PrintService.Target> targets) {
    new PrintDialog(owner, ctx, what, () -> targets).setVisible(true);
  }
}
