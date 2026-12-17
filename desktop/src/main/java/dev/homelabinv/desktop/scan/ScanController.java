package dev.homelabinv.desktop.scan;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.DatabaseUnavailableException;
import dev.homelabinv.core.scan.ScanProcessor;
import dev.homelabinv.core.scan.ScanProcessor.Mode;
import dev.homelabinv.core.scan.ScanResult;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.service.StockService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.dialogs.ClaimDialog;
import dev.homelabinv.desktop.dialogs.StatusDialog;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import javax.swing.JOptionPane;
import javax.swing.Timer;

/**
 * The desktop side of scanning (SPEC 7): runs each code through a {@link ScanProcessor} off the
 * EDT, then opens what the outcome asks for. Scans made while the database is unreachable wait in
 * memory and replay in order (7.6).
 */
public final class ScanController {
  private static final Map<MainFrame, ScanController> BY_FRAME = new WeakHashMap<>();

  private final MainFrame frame;
  private final AppContext ctx;
  private final ScanProcessor proc;
  private final List<Consumer<ScanController>> listeners = new ArrayList<>();
  private final Deque<Waiting> waiting = new ArrayDeque<>();
  private Consumer<String> router;
  private ScanInfoBar infoBar;

  /**
   * A scan waiting to run, with when it was scanned (LABEL-REASSIGN 6.3). {@code at} null: run it
   * as it is (a choice the user already made).
   */
  record Waiting(String code, java.time.Instant at) {}

  /** The answer to "HL-… was reassigned after this scan": owner at scan time, owner now, skip. */
  public enum DriftChoice {
    THEN,
    NOW,
    SKIP
  }

  private java.util.function.Function<dev.homelabinv.core.service.TagService.ScanDrift, DriftChoice>
      driftChooser = this::askDrift;
  private final Timer retry;
  private String lastMessage = " ";
  private boolean lastOk = true;
  private boolean busy;
  private Window auditWindow;
  private Consumer<ScanProcessor.Outcome> auditSink;
  private ScanDispatcher dispatcher;

  private ScanController(MainFrame frame) {
    this(frame, frame.ctx());
  }

  /** {@code frame} may be null in tests: nothing is opened then. */
  ScanController(MainFrame frame, AppContext ctx) {
    this.frame = frame;
    this.ctx = ctx;
    this.proc = new ScanProcessor(ctx.db(), ctx.actor());
    retry = new Timer(5000, e -> replay());
  }

  public static synchronized ScanController of(MainFrame f) {
    return BY_FRAME.computeIfAbsent(f, ScanController::new);
  }

  public ScanProcessor processor() {
    return proc;
  }

  public void onChange(Consumer<ScanController> l) {
    listeners.add(l);
  }

  void fire() {
    for (Consumer<ScanController> l : listeners) {
      l.accept(this);
    }
  }

  public String lastMessage() {
    return lastMessage;
  }

  public boolean lastOk() {
    return lastOk;
  }

  public int waiting() {
    return waiting.size();
  }

  /**
   * While {@code r} is set, every scan goes to it instead of the scan modes (Reassign scan mode,
   * LABEL-REASSIGN 5.3). Null gives scans back.
   */
  public void route(Consumer<String> r) {
    router = r;
    fire();
  }

  public boolean routed() {
    return router != null;
  }

  /** Tests: answers the waiting-scan question instead of a dialog. */
  void driftChooser(
      java.util.function.Function<dev.homelabinv.core.service.TagService.ScanDrift, DriftChoice>
          c) {
    driftChooser = c;
  }

  /** Tests: a scan that waited during an outage, made at {@code at}. */
  void enqueue(String code, java.time.Instant at) {
    waiting.add(new Waiting(code, at));
  }

  /** Tests and the retry timer: run the waiting scans now. */
  void replayNow() {
    if (!busy) {
      replay();
    }
  }

  public void mode(Mode m) {
    if (m == Mode.AUDIT && proc.auditSession() == null) {
      return;
    }
    Mode was = proc.mode();
    if (was == m && (m == Mode.FILL || m == Mode.TAG_PLACE)) {
      fire(); // the running session stays
      return;
    }
    proc.mode(m);
    if (frame != null && was != m) {
      // PENDING-LABELS 6.1 / 6.2: the two label modes dock their own panel
      LabelScanModes.modeChanged(frame, this, was, m);
    }
    fire();
  }

  public void linkType(dev.homelabinv.core.domain.LinkType t) {
    proc.linkType(t);
    fire();
  }

  public void endLinkGroup() {
    proc.endLinkGroup();
    lastMessage = "Link group ended – scan the next first item";
    fire();
  }

  public AppContext ctx() {
    return ctx;
  }

  public void statusTarget(Status s) {
    proc.statusTarget(s);
    fire();
  }

  /** Installs the global burst catcher (SPEC 7.1) using the scan.* settings. */
  public void installDispatcher(java.util.function.Predicate<java.awt.Component> ignore) {
    this.ignore = ignore;
    int[] cfg = {6, 35};
    try {
      ctx.db()
          .jdbi()
          .useHandle(
              h -> {
                cfg[0] = SettingsService.get(h, "scan.min_length").map(n -> n.asInt(6)).orElse(6);
                cfg[1] = SettingsService.get(h, "scan.burst_ms").map(n -> n.asInt(35)).orElse(35);
              });
    } catch (RuntimeException e) {
      // defaults
    }
    dispatcher =
        new ScanDispatcher(
            cfg[0], cfg[1], w -> w == frame || w == auditWindow, ignore, this::handle);
    dispatcher.install();
  }

  private java.util.function.Predicate<java.awt.Component> ignore;

  /** Settings → Scanning was saved: reads scan.* again and reinstalls the burst catcher. */
  public void reloadSettings() {
    if (dispatcher != null && ignore != null) {
      dispatcher.uninstall();
      installDispatcher(ignore);
    }
  }

  public void uninstall() {
    if (dispatcher != null) {
      dispatcher.uninstall();
    }
    retry.stop();
    savePending();
  }

  static java.nio.file.Path pendingFile() {
    return dev.homelabinv.desktop.util.UiState.file().resolveSibling("pending-scans.json");
  }

  /** SPEC 7.6: scans still waiting when the app closes go to pending-scans.json. */
  void savePending() {
    if (waiting.isEmpty()) {
      return;
    }
    try {
      List<Map<String, Object>> list = new ArrayList<>();
      for (Waiting w : waiting) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("code", w.code());
        m.put("at", w.at() == null ? null : w.at().toString());
        list.add(m);
      }
      java.nio.file.Files.writeString(pendingFile(), dev.homelabinv.core.util.Json.write(list));
    } catch (java.io.IOException e) {
      // nothing more we can do on the way out
    }
  }

  /** At start: offer to replay scans saved when the app closed during an outage. */
  public void offerPending() {
    java.nio.file.Path f = pendingFile();
    if (!java.nio.file.Files.exists(f)) {
      return;
    }
    try {
      List<Waiting> codes = readPending(java.nio.file.Files.readString(f));
      java.nio.file.Files.delete(f);
      if (!codes.isEmpty()
          && JOptionPane.showConfirmDialog(
                  frame,
                  codes.size()
                      + " scan(s) were waiting when HomelabInv closed. Run them now (mode: "
                      + proc.mode().label()
                      + ")?",
                  "Waiting scans",
                  JOptionPane.YES_NO_OPTION)
              == JOptionPane.YES_OPTION) {
        waiting.addAll(codes);
        fire();
        replayNow();
      }
    } catch (java.io.IOException | RuntimeException e) {
      lastMessage = "Can't read pending-scans.json: " + e.getMessage();
      fire();
    }
  }

  /**
   * pending-scans.json: {@code [{"code": "HL-000123", "at": "2026-12-09T10:00:00Z"}]}; the older
   * plain list of codes still reads (no time: replayed as they are).
   */
  static List<Waiting> readPending(String json) throws java.io.IOException {
    List<Waiting> out = new ArrayList<>();
    com.fasterxml.jackson.databind.JsonNode n = dev.homelabinv.core.util.Json.MAPPER.readTree(json);
    if (n == null || !n.isArray()) {
      return out;
    }
    for (com.fasterxml.jackson.databind.JsonNode e : n) {
      if (e.isTextual()) {
        out.add(new Waiting(e.asText(), null));
      } else if (e.hasNonNull("code")) {
        String at = e.path("at").asText(null);
        out.add(
            new Waiting(
                e.get("code").asText(),
                at == null || at.isBlank() || "null".equals(at)
                    ? null
                    : java.time.Instant.parse(at)));
      }
    }
    return out;
  }

  /** The audit window takes over scans while it is open. */
  public void startAudit(java.util.UUID sessionId, Window w, Consumer<ScanProcessor.Outcome> sink) {
    proc.auditSession(sessionId);
    auditWindow = w;
    auditSink = sink;
    if (frame != null) {
      LabelScanModes.modeChanged(frame, this, proc.mode(), Mode.AUDIT);
    }
    proc.mode(Mode.AUDIT);
    fire();
  }

  public void endAudit() {
    proc.auditSession(null);
    auditWindow = null;
    auditSink = null;
    proc.mode(Mode.VIEW);
    fire();
  }

  public void handle(String code) {
    if (router != null) {
      router.accept(code);
      return;
    }
    Waiting w = new Waiting(code, java.time.Instant.now());
    if (busy || !waiting.isEmpty()) {
      waiting.add(w);
      fire();
      return;
    }
    run(w, false);
  }

  /** What running one scan gave: an outcome, or the question 6.3 asks first. */
  private record Ran(
      ScanProcessor.Outcome outcome, dev.homelabinv.core.service.TagService.ScanDrift drift) {}

  /** Runs one scan; {@code replayed}: it waited, so check its code didn't change owner since. */
  private void run(Waiting w, boolean replayed) {
    busy = true;
    Background.run(
        () -> {
          if (replayed && w.at() != null) {
            var d =
                new dev.homelabinv.core.service.TagService(ctx.db()).driftSince(w.code(), w.at());
            if (d.isPresent()) {
              return new Ran(null, d.get());
            }
          }
          return new Ran(proc.handle(w.code()), null);
        },
        r -> {
          busy = false;
          if (r.drift() != null) {
            var d = r.drift();
            DriftChoice c = driftChooser.apply(d);
            if (c == DriftChoice.THEN && d.thenCodeNow() != null) {
              run(new Waiting(d.thenCodeNow(), null), false);
              return;
            }
            if (c == DriftChoice.NOW) {
              run(new Waiting(w.code(), null), false);
              return;
            }
            lastOk = true;
            lastMessage = "Skipped waiting scan " + d.code();
            fire();
          } else {
            show(r.outcome());
            act(r.outcome());
          }
          if (!waiting.isEmpty() && !retry.isRunning()) {
            replay();
          }
        },
        e -> {
          busy = false;
          if (e instanceof DatabaseUnavailableException || isConnection(e)) {
            waiting.addFirst(w);
            lastOk = false;
            lastMessage = "Database unreachable – " + waiting.size() + " scan(s) waiting";
            fire();
            retry.start();
          } else {
            lastOk = false;
            lastMessage = e.getMessage();
            Beeper.error();
            fire();
          }
        });
  }

  /** "HL-… was reassigned after this scan. Apply it to A, to B, or skip it?" (6.3). */
  private DriftChoice askDrift(dev.homelabinv.core.service.TagService.ScanDrift d) {
    List<String> opts = new ArrayList<>();
    List<DriftChoice> map = new ArrayList<>();
    if (d.thenCodeNow() != null) {
      opts.add("Apply to " + d.thenName());
      map.add(DriftChoice.THEN);
    }
    if (d.nowItemId() != null) {
      opts.add("Apply to " + d.nowName());
      map.add(DriftChoice.NOW);
    }
    opts.add("Skip it");
    map.add(DriftChoice.SKIP);
    int c =
        JOptionPane.showOptionDialog(
            frame,
            d.question(),
            "Waiting scan",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            opts.toArray(),
            opts.get(opts.size() - 1));
    return c < 0 ? DriftChoice.SKIP : map.get(c);
  }

  static boolean isConnection(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof java.sql.SQLTransientConnectionException
          || t instanceof java.sql.SQLNonTransientConnectionException
          || t instanceof java.net.ConnectException) {
        return true;
      }
    }
    return false;
  }

  private void replay() {
    if (waiting.isEmpty()) {
      retry.stop();
      return;
    }
    retry.stop();
    run(waiting.poll(), true);
  }

  private void show(ScanProcessor.Outcome o) {
    lastOk = o.ok();
    lastMessage = o.message();
    if (!o.ignored()) {
      if (o.ok()) {
        Beeper.ok();
      } else {
        Beeper.error();
      }
    }
    fire();
  }

  private void act(ScanProcessor.Outcome o) {
    if (auditSink != null && proc.mode() == Mode.AUDIT) {
      auditSink.accept(o);
    }
    if (frame == null) {
      return;
    }
    if (!o.ignored()) {
      hideInfo();
    }
    Runnable refresh = () -> frame.nav().refresh();
    if (o.ok()
        && !o.ignored()
        && proc.mode() == Mode.MOVE
        && o.result() instanceof ScanResult.PendingLabel) {
      // 5.1: "HL-000612 tagged at Rack A (still waiting to be filled) · Undo"
      dev.homelabinv.desktop.ui.Toast.show(frame, o.message(), "Undo", this::undo);
    }

    if (o.ok() && !o.ignored() && o.item() != null && proc.mode() != Mode.VIEW) {
      refresh.run(); // the open screen shows the new place / status
    }
    switch (o.next()) {
      case OPEN -> {
        switch (o.result()) {
          case ScanResult.ItemHit h -> frame.openItem(h.item());
          case ScanResult.LocationHit l -> frame.openLocation(l.location());
          case ScanResult.ConnectionHit c ->
              Background.run(
                  () ->
                      new dev.homelabinv.core.service.NetworkService(ctx.db())
                          .connection(c.connectionId())
                          .aItemId(),
                  id -> frame.nav().go("item", id),
                  e -> ErrorDialog.show(frame, e));
          default -> {}
        }
      }
      case FILL -> {
        // PENDING-LABELS 5.1: a pending or not-printed label opens the Fill window, which asks
        // "Fill it anyway?" itself for a not-printed one
        String code = o.result().code();
        dev.homelabinv.desktop.labels.FillWindow.open(frame, code);
      }
      case NOT_AN_ITEM -> {
        String code = o.result().code();
        List<ScanInfoBar.Choice> choices = new ArrayList<>();
        if (ctx.can(dev.homelabinv.core.domain.Action.EDIT_ITEMS)) {
          choices.add(
              new ScanInfoBar.Choice(
                  "scanInfoFill",
                  "Fill…",
                  () -> dev.homelabinv.desktop.labels.FillWindow.open(frame, code)));
        }
        showInfo(code + " isn't an item yet.", choices);
      }
      case VOIDED -> {
        String code = o.result().code();
        List<ScanInfoBar.Choice> choices = new ArrayList<>();
        if (ctx.can(dev.homelabinv.core.domain.Action.ADMIN_LABELS)) {
          choices.add(
              new ScanInfoBar.Choice("scanInfoBringBack", "Bring back", () -> bringBack(code)));
        }
        showInfo(o.message(), choices);
      }
      case NOT_ISSUED, LABEL_INFO -> showInfo(o.message(), List.of());
      case PICK_CODE -> pickCode((ScanResult.Ambiguous) o.result());
      case UNUSED_LABEL, FILL_FORM, MOVE_HERE -> {
        // the audit window and the docked label-mode panels handle these themselves
      }
      case RETIRED -> {
        // LABEL-REASSIGN 6.4: say what happened to it; nothing else in any mode
        ScanResult.RetiredCode rc = (ScanResult.RetiredCode) o.result();
        List<ScanInfoBar.Choice> choices = new ArrayList<>();
        if (rc.lastOwnerId() != null) {
          choices.add(
              new ScanInfoBar.Choice(
                  "scanInfoOpenOwner",
                  "Open " + rc.lastOwnerName(),
                  () -> frame.nav().go("item", rc.lastOwnerId())));
        }
        if (ctx.can(dev.homelabinv.core.domain.Action.ADMIN_LABELS)) {
          choices.add(
              new ScanInfoBar.Choice(
                  "scanInfoReuse",
                  "Reuse this code…",
                  () -> dev.homelabinv.desktop.tags.ReassignLabelWindow.forCode(frame, rc.code())));
        }
        showInfo(rc.text(), choices);
      }
      case UNKNOWN -> {
        if (proc.mode() == Mode.AUDIT) {
          return;
        }
        Object[] opts = {"Create item with this serial", "Search for it", "Cancel"};
        int c =
            JOptionPane.showOptionDialog(
                frame,
                "Unknown code: " + o.result().code(),
                "Unknown code",
                JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE,
                null,
                opts,
                opts[0]);
        if (c == 0) {
          ClaimDialog.open(frame, ctx, null, o.result().code(), frame::openItem);
        } else if (c == 1) {
          frame.nav().go("items", "\"" + o.result().code() + "\"");
        }
      }
      case PICK -> {
        List<Item> list = ((ScanResult.MultipleItems) o.result()).items();
        Object pick =
            JOptionPane.showInputDialog(
                frame,
                "Several items have serial " + o.result().code() + ":",
                "Pick an item",
                JOptionPane.QUESTION_MESSAGE,
                null,
                list.stream().map(i -> i.assetTag() + "  " + i.name()).toArray(),
                null);
        if (pick != null) {
          String tag = pick.toString().split("\\s+")[0];
          list.stream()
              .filter(i -> i.assetTag().equals(tag))
              .findFirst()
              .ifPresent(frame::openItem);
        }
      }
      case LOAN_DIALOG ->
          StatusDialog.open(frame, ctx, List.of(o.item()), Status.LENT_OUT, refresh);
      case STATUS_DIALOG ->
          StatusDialog.open(frame, ctx, List.of(o.item()), proc.statusTarget(), refresh);
      case STOCK_DIALOG -> StockDialog.open(frame, ctx, o.item(), refresh);
      case MISPLACED -> {
        // the audit window asks "Move it here / Leave it" itself
      }
      default -> {}
    }
  }

  private void showInfo(String text, List<ScanInfoBar.Choice> choices) {
    if (infoBar == null) {
      infoBar = new ScanInfoBar(this::hideInfo);
    }
    infoBar.set(text, choices);
    frame.showUnderToolbar(infoBar);
  }

  private void hideInfo() {
    if (infoBar != null && frame != null) {
      frame.hideUnderToolbar(infoBar);
    }
  }

  /**
   * PENDING-LABELS 7.2: a number several codes have; a list with each code's state, the only
   * pending one preselected. The pick runs as a scan of that code.
   */
  private void pickCode(ScanResult.Ambiguous a) {
    Background.run(
        () -> new dev.homelabinv.core.service.LabelPoolService(ctx.db()).describe(a.codes()),
        matches -> {
          Object[] rows = matches.stream().map(m -> m.what()).toArray();
          Object pre =
              matches.stream().filter(m -> m.what().contains(" · waiting")).count() == 1
                  ? matches.stream()
                      .filter(m -> m.what().contains(" · waiting"))
                      .findFirst()
                      .orElseThrow()
                      .what()
                  : rows[0];
          Object pick =
              JOptionPane.showInputDialog(
                  frame,
                  "Which " + a.code() + "?",
                  "Pick a code",
                  JOptionPane.QUESTION_MESSAGE,
                  null,
                  rows,
                  pre);
          if (pick != null) {
            String code = pick.toString().split(" · ")[0];
            handle(code);
          }
        },
        e -> ErrorDialog.show(frame, e));
  }

  /** 7.7 Bring back (admin): a thrown-away label is waiting (or not printed) again. */
  private void bringBack(String code) {
    Background.run(
        () ->
            new dev.homelabinv.core.service.LabelPoolService(ctx.db())
                .bringBack(ctx.actor(), List.of(code)),
        n -> {
          hideInfo();
          lastOk = true;
          lastMessage = code + " is back";
          fire();
          frame.nav().refresh();
        },
        e -> ErrorDialog.show(frame, e));
  }

  /** FIXES F-04: moves the linked items offered after the last Move scan. */
  public void acceptAlsoMove() {
    if (proc.alsoMove().isEmpty()) {
      return;
    }
    Background.run(
        proc::acceptAlsoMove,
        moved -> {
          lastOk = true;
          lastMessage =
              "Also moved "
                  + String.join(", ", moved.stream().map(Item::assetTag).toList())
                  + " → "
                  + proc.moveTarget().code();
          fire();
          frame.nav().refresh();
        },
        e -> ErrorDialog.show(frame, e));
  }

  /** Undo the last move (or label tag, PENDING-LABELS 5.1) in Move mode. */
  public void undo() {
    Background.run(
        proc::undoLast,
        msg -> {
          lastOk = msg != null;
          lastMessage = msg == null ? "Nothing to undo" : "Undone: " + msg;
          fire();
          frame.nav().refresh();
        },
        e -> ErrorDialog.show(frame, e));
  }

  /** Stock mode dialog: big quantity spinner, Enter = use, Shift+Enter = add stock. */
  static final class StockDialog {
    private StockDialog() {}

    static void open(Window owner, AppContext ctx, Item item, Runnable after) {
      javax.swing.JDialog d =
          new javax.swing.JDialog(
              owner, "Stock – " + item.name(), java.awt.Dialog.ModalityType.APPLICATION_MODAL);
      javax.swing.JSpinner qty =
          new javax.swing.JSpinner(new javax.swing.SpinnerNumberModel(1, 1, 100000, 1));
      qty.setName("stockQty");
      qty.setFont(qty.getFont().deriveFont(28f));
      javax.swing.JPanel p =
          new javax.swing.JPanel(
              new net.miginfocom.swing.MigLayout("insets 16, wrap 1", "[grow,fill,260]"));
      p.add(
          new javax.swing.JLabel(
              item.assetTag()
                  + " · in stock: "
                  + (item.quantity() == null
                      ? "0"
                      : item.quantity().stripTrailingZeros().toPlainString())
                  + (item.unit() == null ? "" : " " + item.unit())));
      p.add(qty, "h 56!");
      p.add(
          new javax.swing.JLabel(
              "<html><small>Enter = use · Shift+Enter = add stock · Esc = cancel</small></html>"));
      d.setContentPane(p);
      Consumer<Integer> apply =
          sign -> {
            BigDecimal delta = BigDecimal.valueOf(((Number) qty.getValue()).longValue() * sign);
            Background.run(
                () ->
                    new StockService(ctx.db())
                        .move(
                            ctx.actor(), item.id(), delta, sign < 0 ? "used" : "purchase", "scan"),
                i -> {
                  d.dispose();
                  after.run();
                },
                e -> ErrorDialog.show(d, e));
          };
      javax.swing.JComponent rp = d.getRootPane();
      MainFrame.bind(
          rp, javax.swing.KeyStroke.getKeyStroke("ENTER"), "use", () -> apply.accept(-1));
      MainFrame.bind(
          rp, javax.swing.KeyStroke.getKeyStroke("shift ENTER"), "add", () -> apply.accept(1));
      MainFrame.bind(rp, javax.swing.KeyStroke.getKeyStroke("ESCAPE"), "cancel", d::dispose);
      javax.swing.JFormattedTextField tf =
          ((javax.swing.JSpinner.DefaultEditor) qty.getEditor()).getTextField();
      tf.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("ENTER"), "use");
      tf.getActionMap()
          .put(
              "use",
              new javax.swing.AbstractAction() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                  try {
                    tf.commitEdit();
                  } catch (java.text.ParseException ignored) {
                    // keep the old value
                  }
                  apply.accept(-1);
                }
              });
      tf.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("shift ENTER"), "add");
      tf.getActionMap()
          .put(
              "add",
              new javax.swing.AbstractAction() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                  try {
                    tf.commitEdit();
                  } catch (java.text.ParseException ignored) {
                    // keep the old value
                  }
                  apply.accept(1);
                }
              });
      d.pack();
      d.setLocationRelativeTo(owner);
      d.addWindowListener(
          new java.awt.event.WindowAdapter() {
            @Override
            public void windowOpened(java.awt.event.WindowEvent e) {
              tf.requestFocusInWindow();
              tf.selectAll();
            }
          });
      d.setVisible(true);
    }
  }
}
