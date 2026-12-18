package dev.homelabinv.desktop.labels;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.filter.Cmp;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.PendingLabelFields;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.Batch;
import dev.homelabinv.core.service.LabelPoolService.Event;
import dev.homelabinv.core.service.LabelPoolService.Filter;
import dev.homelabinv.core.service.LabelPoolService.Label;
import dev.homelabinv.core.service.LabelPoolService.State;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.HTable;
import dev.homelabinv.desktop.components.Popups;
import dev.homelabinv.desktop.filter.FilterBar;
import dev.homelabinv.desktop.filter.ListFilter;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.ui.EmptyState;
import dev.homelabinv.desktop.ui.InlineMessage;
import dev.homelabinv.desktop.ui.ScreenHeader;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.swing.AbstractAction;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import net.miginfocom.swing.MigLayout;

/**
 * Pending Labels (PENDING-LABELS.md 4.1–4.2): printed labels that aren't items yet, next to Items
 * but separate from it. Tabs: Labels (filter bar, FILTERS 7.1; Fill on Enter or double-click),
 * Batches (3.5) and Filled and voided (a read-only record). A bar names batches that weren't
 * printed.
 */
public final class PendingLabelsScreen
    implements Screen, dev.homelabinv.desktop.filter.HasFilterBar {
  public static final String ID = "pendingLabels";

  private final AppContext ctx;
  private final MainFrame frame;
  private final LabelPoolService pool;
  private final JPanel panel =
      new JPanel(new MigLayout("insets 12, wrap 1, hidemode 3", "[grow,fill]")); // tabs: grow, push
  private final JPanel bars = new JPanel(new MigLayout("insets 0, wrap 1, gap 4", "[grow,fill]"));
  private final JTabbedPane tabs = new JTabbedPane();

  // ---- Labels tab
  private final LabelModel labels = new LabelModel();
  private final HTable labelTable = new HTable(labels);
  private final java.awt.CardLayout labelCards = new java.awt.CardLayout();
  private final JPanel labelArea = new JPanel(labelCards);
  private final ListFilter filter;
  private final ListFilter batchFilter;
  private List<Batch> shownBatches = List.of();

  // ---- Batches tab
  private final BatchModel batches = new BatchModel();
  private final HTable batchTable = new HTable(batches);

  // ---- Filled and voided tab
  private final EventModel events = new EventModel();
  private final HTable eventTable = new HTable(events);
  private final JTextField eventSearch = new JTextField(18);
  private List<Event> allEvents = List.of();

  private Map<UUID, String> printerNames = new HashMap<>();
  private Map<UUID, String> templateNames = new HashMap<>();
  private Map<UUID, String> categoryNames = new HashMap<>();
  private List<Batch> batchList = List.of();
  private int loads;
  private int shown;

  public PendingLabelsScreen(AppContext ctx, MainFrame frame) {
    this.ctx = ctx;
    this.frame = frame;
    this.pool = new LabelPoolService(ctx.db());
    panel.setName("pendingLabelsScreen");
    ScreenHeader head = new ScreenHeader("Pending labels");
    head.setSubtitle("Printed labels that aren't items yet. Fill one to make it an item.");
    JButton fillOne = head.secondary(action("Fill a Label…", this::fillALabel));
    fillOne.setName("plFillALabel");
    fillOne.setEnabled(ctx.can(Action.EDIT_ITEMS));
    JButton printNew = head.primary(action("Print New Labels…", this::printNew));
    printNew.setName("plPrintNew");
    printNew.setEnabled(ctx.can(Action.EDIT_ITEMS));
    panel.add(head);
    bars.setName("plBars");
    bars.setOpaque(false);
    panel.add(bars);
    // FILTERS.md 7.1: the old toggle chips are the bar's quick chips; without a state condition
    // the list shows labels waiting to be filled, as "Clear filters" did
    filter =
        new ListFilter(
            ctx, PendingLabelFields.SCREEN.key(), "has:draft loc:RACKA waiting>30", this::refresh);
    filter.table(labelTable);
    batchFilter = new ListFilter(ctx, "batches", "notprinted>=1 date:last30d", this::refresh);
    batchFilter.table(batchTable);
    tabs.setName("pendingTabs");
    tabs.addTab("Labels", labelsTab());
    tabs.addTab("Batches", batchesTab());
    tabs.addTab("Filled and voided", eventsTab());
    panel.add(tabs, "grow, push");
    FillWindow.CHANGED.add(
        () -> {
          if (panel.isShowing()) {
            refresh();
          }
        });
  }

  private static AbstractAction action(String name, Runnable r) {
    return new AbstractAction(name) {
      private static final long serialVersionUID = 1L;

      @Override
      public void actionPerformed(ActionEvent e) {
        r.run();
      }
    };
  }

  private Window window() {
    return SwingUtilities.getWindowAncestor(panel);
  }

  // ================================================================ Labels tab

  private JComponent labelsTab() {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow,fill]"));
    p.add(filter.bar(), "growx");
    labelTable.setName("pendingTable");
    labelTable.setAutoCreateRowSorter(true);
    labelTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
    labelTable.setFillsViewportHeight(true);
    labelTable.setEmptyText("No labels match these filters");
    labelTable.getColumnModel().getColumn(0).setCellRenderer(mono());
    labelTable.getColumnModel().getColumn(1).setCellRenderer(stateRenderer());
    labelTable.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2 && labelTable.getSelectedRow() >= 0) {
              fill(selectedLabels());
            }
          }
        });
    labelTable
        .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "pl.fill");
    labelTable.getActionMap().put("pl.fill", action("Fill", () -> fill(selectedLabels())));
    Popups.install(labelTable, this::labelMenu);
    JScrollPane sp = new JScrollPane(labelTable);
    labelArea.add(sp, "table");
    labelArea.add(
        new EmptyState(
            "tag",
            "No labels waiting",
            "Print a batch to label new gear quickly.",
            action("Print New Labels…", this::printNew)),
        "empty");
    p.add(labelArea, "grow, push");
    return p;
  }

  private static DefaultTableCellRenderer mono() {
    return new DefaultTableCellRenderer() {
      private static final long serialVersionUID = 1L;

      @Override
      public Component getTableCellRendererComponent(
          JTable t, Object v, boolean s, boolean f, int row, int col) {
        Component c = super.getTableCellRendererComponent(t, v, s, f, row, col);
        c.setFont(Ui.mono());
        return c;
      }
    };
  }

  private static DefaultTableCellRenderer stateRenderer() {
    return new DefaultTableCellRenderer() {
      private static final long serialVersionUID = 1L;

      @Override
      public Component getTableCellRendererComponent(
          JTable t, Object v, boolean s, boolean f, int row, int col) {
        Component c = super.getTableCellRendererComponent(t, v, s, f, row, col);
        if (!s) {
          c.setForeground(
              State.RESERVED.label().equals(v) ? Tokens.WARNING.color() : Tokens.TEXT.color());
        }
        return c;
      }
    };
  }

  /** The selected label rows. */
  public List<Label> selectedLabels() {
    List<Label> out = new ArrayList<>();
    for (int r : labelTable.getSelectedRows()) {
      out.add(labels.rows.get(labelTable.convertRowIndexToModel(r)));
    }
    return out;
  }

  /** Show labels of a batch (3.5) and "Show Batch" (4.2). */
  public void showBatch(UUID id) {
    tabs.setSelectedIndex(0);
    filter.show(
        FilterSpec.of(
            filter.screen(),
            Cond.of("state", Cmp.ANY_OF, List.of("pending", "reserved")),
            Cond.of("batch", Cmp.ANY_OF, List.of(id.toString()))));
  }

  /** Filters to labels tagged at {@code l} (the location screen's link, 4.3). */
  public void showTaggedAt(Location l) {
    tabs.setSelectedIndex(0);
    filter.show(
        FilterSpec.of(
            filter.screen(),
            Cond.of("state", Cmp.ANY_OF, List.of("pending", "reserved")),
            new Cond("draft_location", Cmp.IS, l.id().toString(), Map.of("inside", false), false)));
  }

  private JPopupMenu labelMenu() {
    List<Label> sel = selectedLabels();
    if (sel.isEmpty()) {
      return null;
    }
    boolean edit = ctx.can(Action.EDIT_ITEMS);
    JPopupMenu m = new JPopupMenu();
    m.setName("pendingPopup");
    Window w = window();
    if (sel.size() == 1) {
      Label l = sel.get(0);
      m.add(Popups.item("Fill…", edit, () -> fill(sel)));
      m.add(
          Popups.item(
              "Fill Into Existing Item…",
              edit,
              () -> FillIntoExisting.open(w, ctx, l, this::refresh)));
      m.addSeparator();
      m.add(Popups.item("Edit Draft…", edit, () -> FillWindow.editDraft(w, ctx, l.code())));
      m.add(
          Popups.item(
              "Clear Draft",
              edit && l.hasDraft(),
              () -> PendingLabelActions.clearDraft(w, ctx, l, this::refresh)));
      m.addSeparator();
      m.add(
          Popups.item(
              "Print Again",
              edit,
              () ->
                  PendingLabelActions.printAgain(
                      w, ctx, sel, l.printerId(), l.templateId(), this::refresh)));
      if (l.state() == State.RESERVED) {
        m.add(
            Popups.item(
                "Mark as Printed",
                edit,
                () -> PendingLabelActions.markPrinted(w, ctx, sel, this::refresh)));
      } else {
        m.add(
            Popups.item(
                "Mark as Not Printed",
                edit,
                () -> PendingLabelActions.markNotPrinted(w, ctx, sel, this::refresh)));
      }
      m.add(
          Popups.item(
              "Void…", edit, () -> PendingLabelActions.voidLabels(w, ctx, sel, this::refresh)));
      m.addSeparator();
      m.add(Popups.item("Copy Code", true, () -> Popups.copy(l.code())));
      m.add(Popups.item("Show Batch", l.batchId() != null, () -> showBatch(l.batchId())));
    } else {
      // 4.2: with several rows selected
      m.add(Popups.item("Fill These", edit, () -> fill(sel)));
      m.add(
          Popups.item(
              "Set Draft Fields…",
              edit,
              () -> PendingLabelActions.setDraftFields(w, ctx, sel, this::refresh)));
      m.add(
          Popups.item(
              "Print Again",
              edit,
              () ->
                  PendingLabelActions.printAgain(
                      w,
                      ctx,
                      sel,
                      sel.get(0).printerId(),
                      sel.get(0).templateId(),
                      this::refresh)));
      boolean allReserved = sel.stream().allMatch(l -> l.state() == State.RESERVED);
      boolean allPending = sel.stream().allMatch(l -> l.state() == State.PENDING);
      if (allReserved) {
        m.add(
            Popups.item(
                "Mark as Printed",
                edit,
                () -> PendingLabelActions.markPrinted(w, ctx, sel, this::refresh)));
      } else if (allPending) {
        m.add(
            Popups.item(
                "Mark as Not Printed",
                edit,
                () -> PendingLabelActions.markNotPrinted(w, ctx, sel, this::refresh)));
      }
      m.add(
          Popups.item(
              "Void…", edit, () -> PendingLabelActions.voidLabels(w, ctx, sel, this::refresh)));
      m.add(
          Popups.item(
              "Export…",
              true,
              () ->
                  PendingLabelActions.saveCsv(
                      w, "pending-labels.csv", PendingLabelActions.csv(sel))));
    }
    return m;
  }

  /** Fill (one) or Fill These (queued, in code order). */
  private void fill(List<Label> sel) {
    if (sel.isEmpty() || !ctx.can(Action.EDIT_ITEMS)) {
      return;
    }
    List<String> codes = new ArrayList<>(PendingLabelActions.codes(sel));
    codes.sort(null);
    FillWindow.openQueue(window(), ctx, frame, codes);
  }

  private void fillALabel() {
    FillLabelBox.open(window(), ctx);
  }

  private void printNew() {
    if (PrintNewLabelsDialog.open(window(), ctx)) {
      refresh();
    }
  }

  /** Label list model (4.2 columns). */
  final class LabelModel extends AbstractTableModel {
    private static final long serialVersionUID = 1L;
    List<Label> rows = new ArrayList<>();
    private final String[] cols = {
      "Code", "State", "Draft", "Tagged at", "Printed", "Waiting", "Batch"
    };

    void set(List<Label> r) {
      rows = new ArrayList<>(r);
      fireTableDataChanged();
    }

    @Override
    public int getRowCount() {
      return rows.size();
    }

    @Override
    public int getColumnCount() {
      return cols.length;
    }

    @Override
    public String getColumnName(int c) {
      return cols[c];
    }

    @Override
    public Class<?> getColumnClass(int c) {
      return c == 5 ? Long.class : String.class;
    }

    @Override
    public Object getValueAt(int r, int c) {
      Label l = rows.get(r);
      return switch (c) {
        case 0 -> l.code();
        case 1 -> l.state().label();
        case 2 ->
            l.hasDraft() ? l.draft().summary(categoryNames.get(l.draft().id("category_id"))) : "";
        case 3 ->
            l.draftLocationCode() == null
                ? ""
                : l.draftLocationCode()
                    + (l.hasDraft() && l.draft().integer("rack_u") != null
                        ? " U" + l.draft().integer("rack_u")
                        : "");
        case 4 -> printed(l);
        case 5 -> l.waitingDays(Instant.now());
        default -> LabelText.batch(l.batchCreatedAt(), l.batchNote());
      };
    }
  }

  private String printed(Label l) {
    if (l.printedAt() == null) {
      return "";
    }
    String t =
        l.templateId() == null
            ? ""
            : " · " + templateNames.getOrDefault(l.templateId(), "(deleted template)");
    return LabelText.date(l.printedAt()) + t + (l.printCount() > 1 ? " ×" + l.printCount() : "");
  }

  // ================================================================ Batches tab

  private JComponent batchesTab() {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow,fill][]"));
    p.add(batchFilter.bar(), "growx");
    batchTable.setName("batchTable");
    batchTable.setAutoCreateRowSorter(true);
    batchTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    batchTable.setFillsViewportHeight(true);
    batchTable.setEmptyText("No batches yet · Print New Labels… makes one");
    batchTable.getColumnModel().getColumn(7).setCellRenderer(new CountsRenderer());
    p.add(new JScrollPane(batchTable), "grow, push");
    JButton again = new JButton("Print Again");
    again.setName("batchPrintAgain");
    JButton cancel = new JButton("Cancel Batch…");
    cancel.setName("batchCancel");
    JButton export = new JButton("Export Codes…");
    export.setName("batchExport");
    JButton show = new JButton("Show Labels");
    show.setName("batchShow");
    again.addActionListener(e -> withBatch(this::printAgain));
    cancel.addActionListener(e -> withBatch(this::cancelBatch));
    export.addActionListener(e -> withBatch(this::exportBatch));
    show.addActionListener(e -> withBatch(b -> showBatch(b.id())));
    again.setEnabled(ctx.can(Action.EDIT_ITEMS));
    cancel.setEnabled(ctx.can(Action.EDIT_ITEMS));
    p.add(again, "split 4, growx 0");
    p.add(cancel, "growx 0");
    p.add(export, "growx 0");
    p.add(show, "growx 0");
    batchTable.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2) {
              withBatch(b -> showBatch(b.id()));
            }
          }
        });
    Popups.install(
        batchTable,
        () -> {
          Batch b = selectedBatch();
          if (b == null) {
            return null;
          }
          boolean edit = ctx.can(Action.EDIT_ITEMS);
          JPopupMenu m = new JPopupMenu();
          m.add(Popups.item("Print Again", edit && b.reserved() > 0, () -> printAgain(b)));
          m.add(
              Popups.item("Cancel Batch…", edit && b.cancelledAt() == null, () -> cancelBatch(b)));
          m.add(Popups.item("Export Codes…", true, () -> exportBatch(b)));
          m.add(Popups.item("Show Labels", true, () -> showBatch(b.id())));
          return m;
        });
    return p;
  }

  private Batch selectedBatch() {
    int r = batchTable.getSelectedRow();
    return r < 0 ? null : batches.rows.get(batchTable.convertRowIndexToModel(r));
  }

  private void withBatch(java.util.function.Consumer<Batch> c) {
    Batch b = selectedBatch();
    if (b != null) {
      c.accept(b);
    }
  }

  /** Print again: only the batch's reserved labels (3.5). */
  public void printAgain(Batch b) {
    Window w = window();
    Background.run(
        () ->
            pool.list(new Filter(EnumSet.of(State.RESERVED), b.id(), null, null, null, null, 5000)),
        ls -> {
          if (ls.isEmpty()) {
            dev.homelabinv.desktop.ui.Toast.show(w, "Every label in this batch is printed.");
            return;
          }
          PendingLabelActions.printAgain(w, ctx, ls, b.printerId(), b.templateId(), this::refresh);
        },
        e -> ErrorDialog.show(w, e));
  }

  /** Cancel batch (3.5): asks with the count; labels with drafts are left and listed. */
  public void cancelBatch(Batch b) {
    Window w = window();
    Background.run(
        () ->
            pool.list(
                new Filter(
                    EnumSet.of(State.RESERVED, State.PENDING),
                    b.id(),
                    null,
                    null,
                    null,
                    null,
                    5000)),
        ls -> {
          long drafts = ls.stream().filter(Label::hasDraft).count();
          long voids = ls.size() - drafts;
          String msg =
              "Cancel batch "
                  + LabelText.batch(b)
                  + "?\n\n"
                  + voids
                  + (voids == 1 ? " label is" : " labels are")
                  + " voided (not printed and waiting labels without a draft)."
                  + (drafts == 0
                      ? ""
                      : "\n"
                          + drafts
                          + (drafts == 1 ? " label has" : " labels have")
                          + " a draft and stays.");
          Object[] opts = {"Cancel Batch", "Keep It"};
          int r =
              javax.swing.JOptionPane.showOptionDialog(
                  w,
                  msg,
                  "Cancel Batch",
                  javax.swing.JOptionPane.DEFAULT_OPTION,
                  javax.swing.JOptionPane.WARNING_MESSAGE,
                  null,
                  opts,
                  opts[1]);
          if (r != 0) {
            return;
          }
          Background.run(
              () -> pool.cancelBatch(ctx.actor(), b.id()),
              kept -> {
                dev.homelabinv.desktop.ui.Toast.show(
                    w,
                    "Batch cancelled: "
                        + voids
                        + " voided"
                        + (kept.isEmpty() ? "" : ", kept with drafts: " + String.join(", ", kept)));
                FillWindow.changed();
                refresh();
              },
              e -> ErrorDialog.show(w, e));
        },
        e -> ErrorDialog.show(w, e));
  }

  private void exportBatch(Batch b) {
    Window w = window();
    Background.run(
        () -> pool.list(new Filter(null, b.id(), null, null, null, null, 5000)),
        ls -> {
          StringBuilder csv = new StringBuilder("code,state,filled_item\n");
          for (Label l : ls) {
            csv.append(PendingLabelActions.cell(l.code()))
                .append(',')
                .append(l.state().db())
                .append(',')
                .append(PendingLabelActions.cell(l.filledItemName()))
                .append('\n');
          }
          PendingLabelActions.saveCsv(w, "batch-" + b.firstTag() + ".csv", csv.toString());
        },
        e -> ErrorDialog.show(w, e));
  }

  /** Batches table (3.5). */
  final class BatchModel extends AbstractTableModel {
    private static final long serialVersionUID = 1L;
    List<Batch> rows = new ArrayList<>();
    private final String[] cols = {
      "Date", "By", "Prefix", "Range", "Printer", "Template", "Note", "Labels"
    };

    void set(List<Batch> r) {
      rows = new ArrayList<>(r);
      fireTableDataChanged();
    }

    @Override
    public int getRowCount() {
      return rows.size();
    }

    @Override
    public int getColumnCount() {
      return cols.length;
    }

    @Override
    public String getColumnName(int c) {
      return cols[c];
    }

    @Override
    public Object getValueAt(int r, int c) {
      Batch b = rows.get(r);
      return switch (c) {
        case 0 -> LabelText.date(b.createdAt()) + (b.cancelledAt() == null ? "" : " (cancelled)");
        case 1 -> b.createdByName() == null ? "" : b.createdByName();
        case 2 -> b.prefix();
        case 3 -> b.firstTag() + " … " + b.lastTag();
        case 4 ->
            b.printerId() == null ? "None / PDF" : printerNames.getOrDefault(b.printerId(), "?");
        case 5 ->
            b.templateId() == null
                ? ""
                : templateNames.getOrDefault(b.templateId(), "(deleted template)");
        case 6 -> b.note() == null ? "" : b.note();
        default -> b;
      };
    }
  }

  /** A small bar: reserved / pending / filled / voided (3.5). */
  static final class CountsRenderer extends DefaultTableCellRenderer {
    private static final long serialVersionUID = 1L;
    private transient Batch b;

    @Override
    public Component getTableCellRendererComponent(
        JTable t, Object v, boolean s, boolean f, int row, int col) {
      b = v instanceof Batch x ? x : null;
      super.getTableCellRendererComponent(t, "", s, f, row, col);
      if (b != null) {
        setToolTipText(
            b.reserved()
                + " not printed · "
                + b.pending()
                + " waiting · "
                + b.filled()
                + " filled · "
                + b.voided()
                + " voided");
      }
      return this;
    }

    @Override
    protected void paintComponent(Graphics g) {
      super.paintComponent(g);
      if (b == null) {
        return;
      }
      int total = Math.max(1, b.reserved() + b.pending() + b.filled() + b.voided());
      int w = getWidth() - 8;
      int h = Math.max(6, getHeight() / 3);
      int y = (getHeight() - h) / 2;
      int x = 4;
      int[] n = {b.reserved(), b.pending(), b.filled(), b.voided()};
      Color[] c = {
        Tokens.WARNING.color(), Tokens.ACCENT.color(), Tokens.SUCCESS.color(), Tokens.BORDER.color()
      };
      for (int i = 0; i < n.length; i++) {
        int seg = (int) Math.round((double) w * n[i] / total);
        g.setColor(c[i]);
        g.fillRect(x, y, seg, h);
        x += seg;
      }
    }
  }

  // ================================================================ Filled and voided tab

  private JComponent eventsTab() {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow,fill]"));
    eventSearch.setName("plEventSearch");
    eventSearch.putClientProperty("JTextField.placeholderText", "Search");
    eventSearch
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                filterEvents();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                filterEvents();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {}
            });
    JButton export = new JButton("Export…");
    export.setName("eventExport");
    export.addActionListener(
        e -> PendingLabelActions.saveCsv(window(), "labels-filled-voided.csv", eventsCsv()));
    p.add(eventSearch, "split 2, " + Ui.w(240) + ", growx 0");
    p.add(export, "growx 0");
    eventTable.setName("eventTable");
    eventTable.setAutoCreateRowSorter(true);
    eventTable.setFillsViewportHeight(true);
    eventTable.setEmptyText("No label was filled or thrown away yet");
    eventTable.getColumnModel().getColumn(0).setCellRenderer(mono());
    eventTable.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            int r = eventTable.getSelectedRow();
            if (e.getClickCount() == 2 && r >= 0) {
              Event ev = events.rows.get(eventTable.convertRowIndexToModel(r));
              FillWindow.open(window(), ctx, frame, ev.code(), false);
            }
          }
        });
    Popups.install(
        eventTable,
        () -> {
          int r = eventTable.getSelectedRow();
          if (r < 0) {
            return null;
          }
          Event ev = events.rows.get(eventTable.convertRowIndexToModel(r));
          JPopupMenu m = new JPopupMenu();
          m.add(
              Popups.item(
                  "Open", true, () -> FillWindow.open(window(), ctx, frame, ev.code(), false)));
          m.add(Popups.item("Copy Code", true, () -> Popups.copy(ev.code())));
          if ("voided".equals(ev.toState())) {
            m.add(
                Popups.item(
                    "Bring Back",
                    ctx.can(Action.ADMIN_LABELS),
                    () ->
                        PendingLabelActions.bringBack(
                            window(), ctx, List.of(ev.code()), this::refresh)));
          }
          return m;
        });
    p.add(new JScrollPane(eventTable), "grow, push");
    return p;
  }

  private void filterEvents() {
    String q = eventSearch.getText().trim().toLowerCase(Locale.ROOT);
    events.set(
        q.isEmpty()
            ? allEvents
            : allEvents.stream()
                .filter(e -> eventText(e).toLowerCase(Locale.ROOT).contains(q))
                .toList());
  }

  private String eventText(Event e) {
    return e.code() + " " + happened(e) + " " + (e.actorName() == null ? "" : e.actorName());
  }

  /** "Filled → Dell R720", "Voided (lost)", "Retired". */
  static String happened(Event e) {
    return switch (e.toState()) {
      case "filled" -> "Filled" + (e.detail() == null ? "" : itemName(e));
      case "voided" -> "Voided" + reason(e.detail());
      default -> "Retired";
    };
  }

  private static String itemName(Event e) {
    return e.itemId() == null ? "" : " → item";
  }

  private static String reason(String detail) {
    if (detail == null) {
      return "";
    }
    java.util.regex.Matcher m =
        java.util.regex.Pattern.compile("\"reason\"\\s*:\\s*\"([a-z]+)\"").matcher(detail);
    return m.find() ? " (" + m.group(1) + ")" : "";
  }

  private String eventsCsv() {
    StringBuilder b = new StringBuilder("code,what,when,by\n");
    for (Event e : events.rows) {
      b.append(PendingLabelActions.cell(e.code()))
          .append(',')
          .append(PendingLabelActions.cell(happenedWithName(e)))
          .append(',')
          .append(PendingLabelActions.cell(LabelText.date(e.at())))
          .append(',')
          .append(PendingLabelActions.cell(e.actorName()))
          .append('\n');
    }
    return b.toString();
  }

  private final Map<UUID, String> filledNames = new HashMap<>();

  private String happenedWithName(Event e) {
    if ("filled".equals(e.toState()) && e.itemId() != null) {
      String n = filledNames.get(e.itemId());
      return "Filled → " + (n == null ? "(item gone)" : n);
    }
    return happened(e);
  }

  /** Filled and voided table (4.2). */
  final class EventModel extends AbstractTableModel {
    private static final long serialVersionUID = 1L;
    List<Event> rows = new ArrayList<>();
    private final String[] cols = {"Code", "What happened", "When", "By"};

    void set(List<Event> r) {
      rows = new ArrayList<>(r);
      fireTableDataChanged();
    }

    @Override
    public int getRowCount() {
      return rows.size();
    }

    @Override
    public int getColumnCount() {
      return cols.length;
    }

    @Override
    public String getColumnName(int c) {
      return cols[c];
    }

    @Override
    public Object getValueAt(int r, int c) {
      Event e = rows.get(r);
      return switch (c) {
        case 0 -> e.code();
        case 1 -> happenedWithName(e);
        case 2 -> LabelText.date(e.at());
        default -> e.actorName() == null ? "" : e.actorName();
      };
    }
  }

  // ================================================================ loading

  @Override
  public String id() {
    return ID;
  }

  @Override
  public String title() {
    return "Pending labels";
  }

  @Override
  public JComponent component() {
    return panel;
  }

  @Override
  public void open(Object arg) {
    if (arg instanceof Location l) {
      showTaggedAt(l);
      return;
    }
    if (arg instanceof UUID id) { // a location id (4.3 "3 pending labels tagged here")
      Background.run(
          () -> new dev.homelabinv.core.service.LocationService(ctx.db()).get(id),
          this::showTaggedAt,
          e -> refresh());
      return;
    }
    if (arg instanceof String s && s.startsWith("batch:")) {
      showBatch(UUID.fromString(s.substring("batch:".length())));
      return;
    }
    // a saved view of the Batches tab (FILTERS.md 7.1)
    if (arg instanceof dev.homelabinv.core.filter.ViewService.View v
        && batchFilter.screen().equals(v.screen())) {
      tabs.setSelectedIndex(1);
      batchFilter.open(v);
      return;
    }
    if (!filter.open(arg)) {
      refresh();
    }
  }

  /** The Labels tab's filter bar (tests). */
  public FilterBar labelsFilterBar() {
    return filter.bar();
  }

  /** The bar of the tab in front: Labels or Batches (View → Filter). */
  @Override
  public FilterBar filterBar() {
    return tabs.getSelectedIndex() == 1 ? batchFilter.bar() : filter.bar();
  }

  /** The Batches tab's filter bar. */
  public FilterBar batchFilterBar() {
    return batchFilter.bar();
  }

  @Override
  public void refresh() {
    int run = ++loads;
    FilterSpec spec = filter.spec();
    String sort = filter.sort();
    FilterSpec bspec = batchFilter.spec();
    String bsort = batchFilter.sort();
    Background.run(
        () -> {
          List<Label> ls = pool.list(spec, sort, 5000);
          int labelsAll = pool.count(FilterSpec.empty(filter.screen()));
          List<Batch> bs = pool.batches();
          Map<Object, Batch> byId = new HashMap<>();
          bs.forEach(b -> byId.put(b.id(), b));
          List<Batch> shownB = new ArrayList<>();
          for (Object k : ListFilter.keys(ctx, "batches", bspec, bsort, 5000)) {
            Batch b = byId.get(k);
            if (b != null) {
              shownB.add(b);
            }
          }
          List<Event> ev = pool.leftThePendingList(1000);
          PrintService ps = new PrintService(ctx.db());
          Map<UUID, String> pn = new HashMap<>();
          for (Printer p : ps.printers()) {
            pn.put(p.id(), p.name());
          }
          Map<UUID, String> tn = new HashMap<>();
          for (LabelTemplate t : ps.templates()) {
            tn.put(t.id(), t.name());
          }
          Map<UUID, String> cn = new HashMap<>();
          for (Category c : new CategoryService(ctx.db()).list()) {
            cn.put(c.id(), c.name());
          }
          Map<UUID, String> items = new HashMap<>();
          List<UUID> ids =
              ev.stream().map(Event::itemId).filter(java.util.Objects::nonNull).distinct().toList();
          if (!ids.isEmpty()) {
            ctx.db()
                .jdbi()
                .useHandle(
                    h ->
                        h.createQuery("SELECT id, asset_tag, name FROM items WHERE id IN (<ids>)")
                            .bindList("ids", ids)
                            .map(
                                (rs, c) -> {
                                  byte[] b = rs.getBytes("id");
                                  java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(b);
                                  items.put(
                                      new UUID(bb.getLong(), bb.getLong()),
                                      rs.getString("name")
                                          + " ("
                                          + rs.getString("asset_tag")
                                          + ")");
                                  return 0;
                                })
                            .list());
          }
          int waitingAll = pool.counts().waiting();
          return new Object[] {ls, bs, ev, pn, tn, cn, items, waitingAll, labelsAll, shownB};
        },
        r -> {
          if (run != loads) {
            return;
          }
          show(r);
        },
        e -> {
          if (run == loads) {
            filter.failed(e);
          }
        });
  }

  @SuppressWarnings("unchecked")
  private void show(Object[] r) {
    shown++;
    printerNames = (Map<UUID, String>) r[3];
    templateNames = (Map<UUID, String>) r[4];
    categoryNames = (Map<UUID, String>) r[5];
    filledNames.clear();
    filledNames.putAll((Map<UUID, String>) r[6]);
    batchList = (List<Batch>) r[1];
    List<Label> ls = (List<Label>) r[0];
    labels.set(ls);
    labelCards.show(
        labelArea, ls.isEmpty() && filter.spec().isEmpty() && (int) r[7] == 0 ? "empty" : "table");
    shownBatches = (List<Batch>) r[9];
    batches.set(shownBatches);
    filter.loaded(ls.size(), (int) r[8]);
    batchFilter.loaded(shownBatches.size(), batchList.size());
    allEvents = (List<Event>) r[2];
    filterEvents();
    bars();
  }

  /** 3.3 step 4 / 7.8: "50 labels in batch 2026-12-12 weren't printed · Print again · Cancel". */
  private void bars() {
    bars.removeAll();
    int shown = 0;
    int more = 0;
    for (Batch b : batchList) {
      if (b.cancelledAt() != null || b.reserved() == 0) {
        continue;
      }
      if (shown == 3) {
        more++;
        continue;
      }
      shown++;
      InlineMessage m =
          new InlineMessage(
              InlineMessage.Kind.WARNING,
              b.reserved()
                  + (b.reserved() == 1 ? " label" : " labels")
                  + " in batch "
                  + LabelText.batch(b)
                  + (b.reserved() == 1 ? " wasn't printed" : " weren't printed"));
      m.setName("batchBar");
      if (ctx.can(Action.EDIT_ITEMS)) {
        m.action("Print Again", () -> printAgain(b)).setName("barPrintAgain");
        m.action("Cancel Batch", () -> cancelBatch(b)).setName("barCancel");
      }
      bars.add(m);
    }
    if (more > 0) {
      bars.add(Ui.secondaryLabel("… and " + more + " more batches with labels not printed"));
    }
    bars.setVisible(shown > 0);
    panel.revalidate();
    panel.repaint();
  }

  // ---------------------------------------------------------------- location screen (4.3)

  /**
   * The line on a location screen: "3 pending labels tagged here", linking to the Labels tab
   * filtered to it. Hidden when there are none; filled in off the EDT.
   */
  public static JComponent taggedHere(AppContext ctx, Location l, Runnable reload) {
    JLabel link = new JLabel();
    link.setName("pendingTaggedHere");
    link.setVisible(false);
    link.setForeground(Tokens.ACCENT.color());
    link.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
    link.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (SwingUtilities.getWindowAncestor(link) instanceof MainFrame f) {
              f.nav().go(ID, l.id());
            }
          }
        });
    Background.run(
        () -> new LabelPoolService(ctx.db()).taggedAt(l.id()),
        n -> {
          link.setText(
              "<html><u>"
                  + n
                  + (n == 1 ? " pending label" : " pending labels")
                  + " tagged here</u></html>");
          link.setToolTipText("Labels with this place in their draft. They aren't items yet.");
          link.setVisible(n > 0);
          if (link.getParent() != null) {
            link.getParent().revalidate();
          }
        },
        e -> {});
    return link;
  }

  // ---------------------------------------------------------------- tests

  /** The codes listed in the Labels tab, in view order. */
  public List<String> shownCodes() {
    List<String> out = new ArrayList<>();
    for (int i = 0; i < labelTable.getRowCount(); i++) {
      out.add(labels.rows.get(labelTable.convertRowIndexToModel(i)).code());
    }
    return out;
  }

  /** The number of finished loads (tests wait for it). */
  public int loads() {
    return loads;
  }

  /** The number of loads shown (tests wait for it to grow). */
  public int shown() {
    return shown;
  }
}
