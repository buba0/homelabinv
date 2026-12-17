package dev.homelabinv.desktop.tags;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.repo.TagHistoryDao;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import net.miginfocom.swing.MigLayout;

/**
 * Label ▸ Code History (LABEL-REASSIGN.md 9.3): the timeline of one code, with Undo where the user
 * may undo. Item names are links; a purged item's name is greyed with "deleted".
 */
public final class CodeHistoryWindow extends JDialog {
  static final DateTimeFormatter DAY =
      DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault());

  private final AppContext ctx;
  private final TagService tags;
  private final String code;
  private final Runnable onChanged;
  private final Consumer<UUID> openItem;
  private final JLabel state = new JLabel(" ");
  private final JPanel list = new JPanel(new MigLayout("insets 4, wrap 1, gap 6", "[grow,fill]"));

  /** One item as the timeline names it. */
  record Name(String text, boolean gone) {}

  private record Data(
      String state,
      List<TagHistoryDao.Row> rows,
      List<TagHistoryDao.Reassignment> reassignments,
      Map<UUID, Name> names) {}

  private CodeHistoryWindow(
      Window owner, AppContext ctx, String code, Runnable onChanged, Consumer<UUID> openItem) {
    super(owner, "Code History · " + code, ModalityType.MODELESS);
    this.ctx = ctx;
    this.tags = new TagService(ctx.db());
    this.code = code;
    this.onChanged = onChanged == null ? () -> {} : onChanged;
    this.openItem = openItem;
    setName("codeHistoryWindow");
    setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    list.setName("codeHistoryList");
    state.setName("codeState");
    JLabel title = new JLabel(code);
    title.setName("codeTitle");
    title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() * 1.4f));
    JButton close = new JButton("Close");
    close.addActionListener(e -> dispose());
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 1, gap 6", "[grow,fill,560]"));
    p.add(title);
    p.add(state);
    JScrollPane sp = new JScrollPane(list);
    sp.setBorder(null);
    p.add(sp, "h 120:260:600, grow");
    p.add(close, "tag ok, growx 0");
    setContentPane(p);
    getRootPane()
        .registerKeyboardAction(
            e -> dispose(), KeyStroke.getKeyStroke("ESCAPE"), JComponent.WHEN_IN_FOCUSED_WINDOW);
    reload();
    pack();
    setLocationRelativeTo(owner);
  }

  public static void open(MainFrame frame, String code) {
    show(
        frame,
        frame.ctx(),
        code,
        () -> ReassignLabelWindow.refreshScreens(frame),
        id -> frame.nav().go("item", id));
  }

  /** Opens the window over {@code owner} (tests, other windows). */
  public static CodeHistoryWindow show(
      Window owner, AppContext ctx, String code, Runnable onChanged, Consumer<UUID> openItem) {
    CodeHistoryWindow w = new CodeHistoryWindow(owner, ctx, code, onChanged, openItem);
    w.setVisible(true);
    return w;
  }

  private void reload() {
    Background.run(this::load, this::fill, e -> ErrorDialog.show(this, e));
  }

  private Data load() {
    String now = stateText(tags.stateOf(code));
    List<TagHistoryDao.Row> rows = tags.history(code);
    List<TagHistoryDao.Reassignment> rs = tags.reassignmentsForCode(code);
    Set<UUID> ids = new HashSet<>();
    rows.forEach(r -> ids.add(r.itemId()));
    for (var r : rs) {
      if (r.fromItemId() != null) {
        ids.add(r.fromItemId());
      }
      if (r.toItemId() != null) {
        ids.add(r.toItemId());
      }
    }
    return new Data(now, rows, rs, names(ctx, ids, rows));
  }

  /** Current names of {@code ids}; purged items keep their name from history, marked gone. */
  static Map<UUID, Name> names(AppContext ctx, Set<UUID> ids, List<TagHistoryDao.Row> rows) {
    Map<UUID, Name> out = new HashMap<>();
    ctx.db()
        .jdbi()
        .useHandle(
            h -> {
              ItemDao d = new ItemDao(h);
              for (UUID id : ids) {
                if (id == null) {
                  continue;
                }
                Item i = d.findAnyById(id).orElse(null);
                if (i != null) {
                  out.put(id, new Name(i.name(), false));
                } else {
                  String n =
                      rows.stream()
                          .filter(r -> id.equals(r.itemId()))
                          .map(TagHistoryDao.Row::itemName)
                          .findFirst()
                          .orElse("an item");
                  out.put(id, new Name(n, true));
                }
              }
            });
    return out;
  }

  static String stateText(TagService.CodeState s) {
    return switch (s) {
      case TagService.Owned o ->
          "Now on " + o.item().name() + (o.deleted() ? " (deleted, restorable)" : "");
      case TagService.Unclaimed u -> "Unclaimed in the blank-tag pool";
      case TagService.Retired r -> "Retired";
      case TagService.Voided v -> "Blank tag, thrown away";
      case TagService.NeverIssued n -> "Never issued by HomelabInv";
      case TagService.NotAnItemCode x -> x.message();
    };
  }

  /** One timeline entry. */
  private record Entry(Instant at, TagHistoryDao.Row row, TagHistoryDao.Reassignment r) {}

  private void fill(Data d) {
    state.setText(d.state());
    list.removeAll();
    Set<UUID> shown = new HashSet<>();
    d.reassignments().forEach(r -> shown.add(r.id()));
    List<Entry> entries = new ArrayList<>();
    for (var row : d.rows()) {
      // a row opened by a listed reassignment is that reassignment's line (closing a row also
      // stamps the reassignment on it, so "created" and "undone" rows always show)
      boolean openedByShown =
          row.reassignmentId() != null
              && shown.contains(row.reassignmentId())
              && !Set.of("created", "migration", "claimed", "undone").contains(row.howAssigned());
      if (!openedByShown) {
        entries.add(new Entry(row.assignedAt(), row, null));
      }
    }
    for (var r : d.reassignments()) {
      entries.add(new Entry(r.createdAt(), null, r));
    }
    entries.sort(Comparator.comparing(Entry::at, Comparator.nullsFirst(Comparator.naturalOrder())));
    for (Entry e : entries) {
      list.add(e.row() != null ? rowLine(e.row(), d.names()) : reassignmentLine(e.r(), d.names()));
    }
    if (entries.isEmpty()) {
      list.add(new JLabel("No history for this code."));
    }
    list.revalidate();
    list.repaint();
    pack();
  }

  private JPanel line(Instant at) {
    JPanel p = new JPanel(new MigLayout("insets 0, gap 4, wrap 1", "[grow,fill]"));
    p.setName("historyRow");
    return p;
  }

  private JPanel rowLine(TagHistoryDao.Row row, Map<UUID, Name> names) {
    JPanel p = line(row.assignedAt());
    String how =
        switch (row.howAssigned() == null ? "" : row.howAssigned()) {
          case "created" -> "Created on";
          case "migration" -> "On";
          case "claimed" -> "Claimed by";
          case "undone" -> "Back on (undo)";
          case "new_code" -> "Given as a new code to";
          case "adopted" -> "Adopted for";
          case "reused" -> "Reused for";
          case "claimed_existing" -> "Put on";
          case "swapped" -> "Swapped onto";
          default -> "Moved to";
        };
    JPanel first = flow();
    first.add(new JLabel(day(row.assignedAt()) + "  " + how));
    first.add(link(row.itemId(), names));
    p.add(first);
    p.setToolTipText(day(row.assignedAt()) + "  " + how + " " + nameOf(row.itemId(), names));
    return p;
  }

  private JPanel reassignmentLine(TagHistoryDao.Reassignment r, Map<UUID, Name> names) {
    JPanel p = line(r.createdAt());
    JPanel first = flow();
    String verb;
    UUID who = r.toItemId();
    if (code.equals(r.code())) {
      verb =
          switch (r.mode()) {
            case "swap" -> "Swapped onto";
            case "claim_existing" -> "Put on";
            case "adopt" -> "Adopted for";
            case "reuse" -> "Reused for";
            default -> "Moved to";
          };
    } else if (code.equals(r.fromItemNewCode())) {
      verb = "Given to";
      who = r.fromItemId();
    } else {
      verb =
          "swap".equals(r.mode())
              ? "Swapped onto"
              : "pool".equals(r.toItemOldCodeFate())
                  ? "Back in the blank-tag pool from"
                  : "Retired from";
    }
    String by = r.actorName() == null ? "" : " by " + r.actorName();
    String why = r.reason() == null ? "" : " · \"" + r.reason() + "\"";
    first.add(new JLabel(day(r.createdAt()) + "  " + verb));
    first.add(link(who, names));
    first.add(new JLabel(by + why));
    if (r.undoneAt() == null && TagService.canUndo(ctx.actor(), r)) {
      JButton undo = new JButton("Undo");
      undo.setName("undoReassignment");
      undo.addActionListener(
          e -> {
            undo.setEnabled(false);
            ReassignLabelWindow.undo(
                ctx,
                tags,
                r.id(),
                this,
                () -> {
                  onChanged.run();
                  reload();
                });
          });
      first.add(undo, "gapleft 12");
    }
    p.add(first);
    String detail = detail(r, names);
    JLabel d = new JLabel(detail);
    d.setForeground(Tokens.MUTED_TEXT.color());
    p.add(d, "gapleft 84");
    p.setToolTipText(
        day(r.createdAt()) + "  " + verb + " " + nameOf(who, names) + by + why + " · " + detail);
    return p;
  }

  /** "Mouse A got HL-000512 · Mouse B's old HL-000200 retired", plus "undone …". */
  static String detail(TagHistoryDao.Reassignment r, Map<UUID, Name> names) {
    List<String> parts = new ArrayList<>();
    String a = nameOf(r.fromItemId(), names);
    String b = nameOf(r.toItemId(), names);
    if ("swap".equals(r.mode())) {
      parts.add(a + " got " + r.toItemOldCode() + ", " + b + " got " + r.code());
    } else {
      if (r.fromItemId() != null && r.fromItemNewCode() != null) {
        parts.add(a + " got " + r.fromItemNewCode());
      }
      if (r.toItemWasNew()) {
        parts.add(b + " was added with this label");
      } else if (r.toItemOldCode() != null) {
        parts.add(
            b
                + "'s old "
                + r.toItemOldCode()
                + ("pool".equals(r.toItemOldCodeFate())
                    ? " went back to the blank-tag pool"
                    : " retired"));
      }
    }
    if (r.undoneAt() != null) {
      parts.add("undone " + day(r.undoneAt()));
    }
    return String.join(" · ", parts);
  }

  /**
   * The item screen's "Codes" lines (9.3), newest first: "HL-000200 · 2025-03-02 to 2026-12-09 ·
   * retired when this item took HL-000123".
   */
  public static List<String> itemCodeLines(
      List<TagHistoryDao.Row> rows, List<TagHistoryDao.Reassignment> rs, UUID itemId) {
    List<String> out = new ArrayList<>();
    for (TagHistoryDao.Row row : rows) {
      String c = row.assetTag();
      if (row.open()) {
        out.add(c + " · since " + day(row.assignedAt()) + " · current code");
        continue;
      }
      String span = day(row.assignedAt()) + " to " + day(row.unassignedAt());
      TagHistoryDao.Reassignment r = closedBy(row, rs);
      String how;
      if ("undone".equals(row.howUnassigned())) {
        how = "given back when a reassignment was undone";
      } else if (r == null) {
        how = row.howUnassigned() == null ? "" : row.howUnassigned().replace('_', ' ');
      } else if ("swap".equals(r.mode())) {
        how = "swapped with " + (c.equals(r.code()) ? r.toItemOldCode() : r.code());
      } else if (c.equals(r.code())) {
        how = "moved to another item" + (r.reason() == null ? "" : " (\"" + r.reason() + "\")");
      } else if (c.equals(r.toItemOldCode()) && itemId.equals(r.toItemId())) {
        how =
            ("pool".equals(r.toItemOldCodeFate())
                    ? "back in the blank-tag pool when this item took "
                    : "retired when this item took ")
                + r.code();
      } else {
        how = row.howUnassigned() == null ? "" : row.howUnassigned().replace('_', ' ');
      }
      out.add(c + " · " + span + (how.isEmpty() ? "" : " · " + how));
    }
    return out;
  }

  /** The reassignment that closed {@code row}: the one involving its code nearest its end. */
  private static TagHistoryDao.Reassignment closedBy(
      TagHistoryDao.Row row, List<TagHistoryDao.Reassignment> rs) {
    TagHistoryDao.Reassignment best = null;
    long bestGap = Long.MAX_VALUE;
    for (var r : rs) {
      String c = row.assetTag();
      boolean involves =
          c.equals(r.code()) || c.equals(r.toItemOldCode()) || c.equals(r.fromItemNewCode());
      if (!involves || r.createdAt() == null || row.unassignedAt() == null) {
        continue;
      }
      long gap = Math.abs(r.createdAt().toEpochMilli() - row.unassignedAt().toEpochMilli());
      if (gap < bestGap && gap < 60_000) {
        best = r;
        bestGap = gap;
      }
    }
    return best;
  }

  static String nameOf(UUID id, Map<UUID, Name> names) {
    Name n = id == null ? null : names.get(id);
    return n == null ? "an item" : n.text() + (n.gone() ? " (deleted)" : "");
  }

  private JLabel link(UUID id, Map<UUID, Name> names) {
    Name n = id == null ? null : names.get(id);
    JLabel l = new JLabel(nameOf(id, names));
    l.setName("itemLink");
    if (n == null || n.gone() || openItem == null) {
      l.setForeground(Tokens.MUTED_TEXT.color());
      return l;
    }
    l.setForeground(Tokens.ACCENT.color());
    l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    l.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            openItem.accept(id);
          }
        });
    return l;
  }

  private static JPanel flow() {
    return new JPanel(new MigLayout("insets 0, gap 4"));
  }

  static String day(Instant i) {
    return i == null ? "" : DAY.format(i);
  }

  /** The rows' texts (tests). */
  List<String> lines() {
    List<String> out = new ArrayList<>();
    for (var c : list.getComponents()) {
      if (c instanceof JPanel p && "historyRow".equals(p.getName())) {
        out.add(p.getToolTipText());
      }
    }
    return out;
  }
}
