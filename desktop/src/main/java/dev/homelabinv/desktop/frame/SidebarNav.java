package dev.homelabinv.desktop.frame;

import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.desktop.ui.Icons;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.UiState;
import dev.homelabinv.desktop.views.ViewCounts;
import dev.homelabinv.desktop.views.ViewsUi;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

/**
 * FIXES F-09: the "where you can go" half of the sidebar. A painted list of screens in small
 * collapsible groups (not a JTree): 28 px rows with a 16 px icon, the label and a badge pill. The
 * current screen has a rounded accent background; hover is a light highlight. In rail mode (Mod+B)
 * it is 48 px wide: icons only, names in tooltips, badges as dots.
 *
 * <p>FILTERS.md 5.3: pinned views sit in the VIEWS group with grey count badges (amber for "warn
 * when not empty" views with rows), can be dragged into a new order and have a context menu.
 */
public final class SidebarNav extends JComponent {
  private static final long serialVersionUID = 1L;
  static final int ROW = 28;
  static final int HEADER = 24;
  public static final int RAIL = 48;

  /** One navigation entry. {@code arg} is a {@link View} for pinned views. */
  public record Entry(String label, String screen, String icon, String group, Object arg) {
    public Entry(String label, String screen, String icon, String group) {
      this(label, screen, icon, group, null);
    }

    @Override
    public String toString() {
      return label;
    }
  }

  private record Row(String group, Entry entry) {
    boolean header() {
      return entry == null;
    }
  }

  private final List<Entry> fixed;
  private final BiConsumer<String, Object> go;
  private final List<Entry> pinned = new ArrayList<>();
  private final Map<String, Integer> badges = new HashMap<>();
  private final Map<String, Boolean> danger = new HashMap<>();
  private final Map<UUID, ViewCounts.Count> viewCounts = new HashMap<>();
  private BiConsumer<View, MouseEvent> viewPopup = (v, e) -> {};
  private Consumer<List<View>> reordered = l -> {};
  private int dragFrom = -1;
  private int dropAt = -1;
  private int pressY;
  private List<Row> rows = List.of();
  private Entry current;
  private int hover = -1;
  private int focusRow = -1;
  private boolean rail;

  public SidebarNav(List<Entry> entries, BiConsumer<String, Object> go) {
    this.fixed = List.copyOf(entries);
    this.go = go;
    setName("sidebarNav");
    setFocusable(true);
    setOpaque(false);
    setToolTipText("");
    rebuild();
    MouseAdapter m =
        new MouseAdapter() {
          @Override
          public void mouseMoved(MouseEvent e) {
            int r = rowAt(e.getY());
            if (r != hover) {
              hover = r;
              repaint();
            }
          }

          @Override
          public void mouseExited(MouseEvent e) {
            hover = -1;
            repaint();
          }

          @Override
          public void mousePressed(MouseEvent e) {
            if (popup(e)) {
              return;
            }
            int r = rowAt(e.getY());
            dragFrom = SwingUtilities.isLeftMouseButton(e) && viewAt(r) != null ? r : -1;
            dropAt = -1;
            pressY = e.getY();
          }

          @Override
          public void mouseDragged(MouseEvent e) {
            if (dragFrom < 0 || Math.abs(e.getY() - pressY) < 5) {
              return;
            }
            int target = dropIndex(e.getY());
            if (target != dropAt) {
              dropAt = target;
              repaint();
            }
          }

          @Override
          public void mouseReleased(MouseEvent e) {
            if (popup(e)) {
              return;
            }
            boolean dropped = dragFrom >= 0 && dropAt >= 0;
            if (dropped) {
              drop(dragFrom, dropAt);
            } else if (SwingUtilities.isLeftMouseButton(e)
                && Math.abs(e.getY() - pressY) < 5
                && rowAt(e.getY()) == rowAt(pressY)
                && rowAt(e.getY()) >= 0) {
              // navigate on release, not mouseClicked: Swing drops the click when the mouse moves
              // a pixel between press and release, so Items seemed dead while an item was open
              focusRow = rowAt(e.getY());
              activate(focusRow);
            }
            dragFrom = -1;
            dropAt = -1;
            repaint();
          }

          private boolean popup(MouseEvent e) {
            if (!e.isPopupTrigger()) {
              return false;
            }
            View v = viewAt(rowAt(e.getY()));
            if (v != null) {
              viewPopup.accept(v, e);
            }
            return true;
          }
        };
    addMouseListener(m);
    addMouseMotionListener(m);
    key("UP", () -> step(-1));
    key("DOWN", () -> step(1));
    key("ENTER", () -> activate(focusRow));
    key("SPACE", () -> activate(focusRow));
    addFocusListener(
        new java.awt.event.FocusAdapter() {
          @Override
          public void focusGained(java.awt.event.FocusEvent e) {
            if (focusRow < 0) {
              focusRow = Math.max(0, indexOf(current));
            }
            repaint();
          }

          @Override
          public void focusLost(java.awt.event.FocusEvent e) {
            repaint();
          }
        });
  }

  private void key(String stroke, Runnable r) {
    getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(stroke), "nav." + stroke);
    getActionMap()
        .put(
            "nav." + stroke,
            new AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(ActionEvent e) {
                r.run();
              }
            });
  }

  private void step(int d) {
    if (rows.isEmpty()) {
      return;
    }
    int r = focusRow < 0 ? Math.max(0, indexOf(current)) : focusRow + d;
    focusRow = Math.max(0, Math.min(rows.size() - 1, r));
    repaint();
    scrollRectToVisible(rowBounds(focusRow));
  }

  private void activate(int r) {
    if (r < 0 || r >= rows.size()) {
      return;
    }
    Row row = rows.get(r);
    if (row.header()) {
      if (!rail) {
        UiState.putBool(collapseKey(row.group()), !collapsed(row.group()));
        rebuild();
      }
      return;
    }
    go.accept(row.entry().screen(), row.entry().arg());
  }

  private static String collapseKey(String group) {
    return "sidebar.collapsed." + group;
  }

  private static boolean collapsed(String group) {
    return UiState.getBool(collapseKey(group), false);
  }

  /** Pinned views in the user's order, shown in the VIEWS group before "Manage views…". */
  public void setViews(List<View> views) {
    pinned.clear();
    for (View v : views) {
      pinned.add(new Entry(v.name(), v.screen(), "search", "VIEWS", v));
    }
    viewCounts.keySet().retainAll(views.stream().map(View::id).toList());
    rebuild();
  }

  /** The pinned views shown, in order. */
  public List<View> views() {
    return pinned.stream().map(e -> (View) e.arg()).toList();
  }

  /** A view's badge (5.3): its count, or "…" while counting or when slow. */
  public void setViewCount(UUID viewId, ViewCounts.Count c) {
    viewCounts.put(viewId, c);
    repaint();
  }

  /** The badge text of a pinned view, or null (tests). */
  public String viewBadge(String name) {
    for (Entry e : pinned) {
      if (e.label().equals(name)) {
        ViewCounts.Count c = viewCounts.get(((View) e.arg()).id());
        return c == null ? null : c.text();
      }
    }
    return null;
  }

  /** Is the pinned view's badge amber (warn when not empty, and it has rows)? */
  public boolean viewWarns(String name) {
    for (Entry e : pinned) {
      if (e.label().equals(name)) {
        return warns((View) e.arg());
      }
    }
    return false;
  }

  private boolean warns(View v) {
    ViewCounts.Count c = viewCounts.get(v.id());
    return v.warnWhenNotEmpty() && c != null && c.value() != null && c.value() > 0;
  }

  /** Right-click on a pinned view. */
  public void onViewPopup(BiConsumer<View, MouseEvent> handler) {
    viewPopup = handler;
  }

  /** A pinned view was dragged: the new order. */
  public void onViewsReordered(Consumer<List<View>> handler) {
    reordered = handler;
  }

  private View viewAt(int r) {
    if (r < 0 || r >= rows.size() || rows.get(r).header()) {
      return null;
    }
    return rows.get(r).entry().arg() instanceof View v ? v : null;
  }

  /** Where a dragged view would go: an index into the pinned list, or -1 outside the group. */
  private int dropIndex(int y) {
    int first = -1;
    int lastRow = -1;
    for (int i = 0; i < rows.size(); i++) {
      if (viewAt(i) != null) {
        first = first < 0 ? i : first;
        lastRow = i;
      }
    }
    if (first < 0) {
      return -1;
    }
    int top = rowY(first);
    int bottom = rowY(lastRow) + row();
    if (y < top - row() / 2 || y > bottom + row() / 2) {
      return -1;
    }
    int idx = (int) Math.round((y - top) / (double) row());
    return Math.max(0, Math.min(pinned.size(), idx));
  }

  /** Moves the pinned view at row {@code fromRow} to pinned index {@code to}. */
  void drop(int fromRow, int to) {
    View moved = viewAt(fromRow);
    if (moved == null) {
      return;
    }
    List<View> order = new ArrayList<>(views());
    int from = order.indexOf(moved);
    order.remove(from);
    int at = to > from ? to - 1 : to;
    order.add(Math.max(0, Math.min(order.size(), at)), moved);
    if (order.equals(views())) {
      return;
    }
    setViews(order);
    reordered.accept(order);
  }

  /** Moves a pinned view to a new position (keyboard and tests): same as a drag. */
  public void move(String name, int to) {
    for (int i = 0; i < rows.size(); i++) {
      View v = viewAt(i);
      if (v != null && v.name().equals(name)) {
        drop(i, to);
        return;
      }
    }
  }

  /** Badge counts by screen id; {@code red} marks overdue-style badges. */
  public void setBadge(String screen, int count, boolean red) {
    badges.put(screen, count);
    danger.put(screen, red);
    repaint();
  }

  public int badge(String screen) {
    return badges.getOrDefault(screen, 0);
  }

  public void setRail(boolean on) {
    rail = on;
    rebuild();
  }

  public boolean rail() {
    return rail;
  }

  private void rebuild() {
    List<Row> out = new ArrayList<>();
    List<Entry> all = new ArrayList<>();
    for (Entry e : fixed) {
      if ("view.manage".equals(e.screen())) {
        all.addAll(pinned);
      }
      all.add(e);
    }
    String group = null;
    for (Entry e : all) {
      if (e.group() != null && !e.group().equals(group)) {
        group = e.group();
        if (!rail) {
          out.add(new Row(group, null));
        }
      }
      if (e.group() == null || rail || !collapsed(e.group())) {
        out.add(new Row(e.group(), e));
      }
    }
    rows = List.copyOf(out);
    focusRow = Math.min(focusRow, rows.size() - 1);
    revalidate();
    repaint();
  }

  /** Marks the row for the place the navigator shows (FIXES B-03). Never navigates itself. */
  public void follow(Navigator.Place place) {
    Entry best = null;
    if (place != null) {
      String screen = place.screen().equals("item") ? "items" : place.screen();
      if (screen.equals("location")) {
        screen = "locations";
      }
      if (place.arg() instanceof View v) {
        for (Entry e : pinned) {
          if (((View) e.arg()).id().equals(v.id())) {
            best = e;
          }
        }
      }
      if (best == null) {
        for (Entry e : fixed) {
          if (e.screen().equals(screen) && e.arg() == null) {
            best = e;
            break;
          }
        }
      }
    }
    current = best;
    repaint();
  }

  /** The label of the highlighted entry, or null. */
  public String currentLabel() {
    return current == null ? null : current.label();
  }

  /** Entry labels in display order (tests, the command palette). */
  public List<String> labels() {
    return rows.stream().filter(r -> !r.header()).map(r -> r.entry().label()).toList();
  }

  /** Screen bounds of the entry with this label (tests). */
  public Rectangle bounds(String label) {
    for (int i = 0; i < rows.size(); i++) {
      if (!rows.get(i).header() && rows.get(i).entry().label().equals(label)) {
        return rowBounds(i);
      }
    }
    return null;
  }

  private int indexOf(Entry e) {
    for (int i = 0; i < rows.size(); i++) {
      if (rows.get(i).entry() != null && rows.get(i).entry().equals(e)) {
        return i;
      }
    }
    return -1;
  }

  /** Row and group-header heights follow the text size (FIXES F-18b pass 2). */
  private static int row() {
    return Ui.px(ROW);
  }

  private static int header() {
    return Ui.px(HEADER);
  }

  private int rowY(int i) {
    int y = 4;
    for (int k = 0; k < i; k++) {
      y += rows.get(k).header() ? header() : row();
    }
    return y;
  }

  private Rectangle rowBounds(int i) {
    return new Rectangle(0, rowY(i), getWidth(), rows.get(i).header() ? header() : row());
  }

  private int rowAt(int y) {
    int top = 4;
    for (int i = 0; i < rows.size(); i++) {
      int h = rows.get(i).header() ? header() : row();
      if (y >= top && y < top + h) {
        return i;
      }
      top += h;
    }
    return -1;
  }

  @Override
  public Dimension getPreferredSize() {
    return new Dimension(rail ? RAIL : Ui.px(200), rows.isEmpty() ? 8 : rowY(rows.size()) + 6);
  }

  @Override
  public String getToolTipText(MouseEvent e) {
    int r = rowAt(e.getY());
    if (r < 0) {
      return null;
    }
    Row row = rows.get(r);
    if (row.header()) {
      return collapsed(row.group()) ? "Show " + row.group() : "Hide " + row.group();
    }
    if (row.entry().arg() instanceof View v) {
      ViewCounts.Count c = viewCounts.get(v.id());
      return v.name()
          + (c == null ? "" : " (" + c.text() + ")")
          + (v.shortcut() == null
              ? ""
              : " · "
                  + dev.homelabinv.desktop.actions.Shortcuts.text(
                      dev.homelabinv.desktop.actions.Shortcuts.key("view.view" + v.shortcut())));
    }
    int n = badge(row.entry().screen());
    String tip = row.entry().label() + (row.entry().arg() == null && n > 0 ? " (" + n + ")" : "");
    return rail || n > 0 ? tip : null;
  }

  @Override
  protected void paintComponent(Graphics g) {
    Graphics2D g2 = (Graphics2D) g.create();
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g2.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    Font body = Ui.body();
    Font head = body.deriveFont(Font.BOLD, (float) Ui.px(11));
    int w = getWidth();
    for (int i = 0; i < rows.size(); i++) {
      Row row = rows.get(i);
      Rectangle b = rowBounds(i);
      if (row.header()) {
        g2.setFont(head);
        g2.setColor(Tokens.MUTED_TEXT.color());
        Icon chev =
            Icons.get(
                collapsed(row.group()) ? "chevron-right" : "chevron-down",
                12,
                Tokens.MUTED_TEXT.color());
        chev.paintIcon(this, g2, 10, b.y + (b.height - 12) / 2 + 2);
        FontMetrics fm = g2.getFontMetrics();
        drawSpaced(g2, row.group(), 26, b.y + (b.height - fm.getHeight()) / 2 + fm.getAscent() + 2);
        if (hasFocus() && i == focusRow) {
          g2.setColor(Tokens.ACCENT.color());
          g2.drawRoundRect(4, b.y + 1, w - 9, b.height - 3, 8, 8);
        }
        continue;
      }
      Entry e = row.entry();
      boolean cur = e.equals(current);
      if (cur || i == hover) {
        g2.setColor(cur ? Tokens.ACCENT_TINT.color() : Tokens.HOVER.color());
        g2.fillRoundRect(6, b.y + 2, w - 12, b.height - 4, 8, 8);
      }
      if (hasFocus() && i == focusRow) {
        g2.setColor(Tokens.ACCENT.color());
        g2.drawRoundRect(6, b.y + 2, w - 13, b.height - 5, 8, 8);
      }
      Color fg = cur ? Tokens.ACCENT.color() : Tokens.TEXT.color();
      int iconX = rail ? (w - 16) / 2 : 14;
      View view = e.arg() instanceof View v ? v : null;
      Color dot = view == null ? null : ViewsUi.colour(view.colour());
      if (dot != null) {
        g2.setColor(dot);
        g2.fillOval(iconX + 3, b.y + (b.height - 10) / 2, 10, 10);
      } else {
        Icons.get(e.icon(), 16, fg).paintIcon(this, g2, iconX, b.y + (b.height - 16) / 2);
      }
      int n = e.arg() == null ? badge(e.screen()) : 0;
      Color pill = danger.getOrDefault(e.screen(), false) ? Tokens.DANGER.color() : Color.GRAY;
      String text = n > 99 ? "99+" : String.valueOf(n);
      if (view != null && viewCounts.get(view.id()) != null) {
        ViewCounts.Count c = viewCounts.get(view.id());
        text = c.text();
        n = c.value() == null ? 1 : Math.max(1, c.value()); // a zero count still shows "0"
        pill = warns(view) ? Tokens.WARNING.color() : Color.GRAY;
      }
      if (rail) {
        if (n > 0) {
          g2.setColor(pill);
          g2.fillOval(iconX + 12, b.y + 5, 7, 7);
        }
        continue;
      }
      g2.setFont(cur ? body.deriveFont(Font.BOLD) : body);
      FontMetrics fm = g2.getFontMetrics();
      int right = w - 12;
      if (n > 0) {
        Font bf = Ui.secondary().deriveFont(Font.BOLD);
        FontMetrics bm = g2.getFontMetrics(bf);
        String t = text;
        int ph = bm.getHeight();
        int pw = Math.max(ph, bm.stringWidth(t) + 10);
        int py = b.y + (b.height - ph) / 2;
        g2.setColor(pill);
        g2.fillRoundRect(right - pw, py, pw, ph, ph, ph);
        g2.setColor(Color.WHITE);
        g2.setFont(bf);
        g2.drawString(t, right - pw + (pw - bm.stringWidth(t)) / 2, py + bm.getAscent());
        right -= pw + 6;
        g2.setFont(cur ? body.deriveFont(Font.BOLD) : body);
      }
      g2.setColor(fg);
      String label = clip(e.label(), fm, right - 38);
      g2.drawString(label, 38, b.y + (b.height - fm.getHeight()) / 2 + fm.getAscent());
    }
    if (dropAt >= 0) {
      int firstView = -1;
      for (int i = 0; i < rows.size() && firstView < 0; i++) {
        firstView = viewAt(i) != null ? i : -1;
      }
      if (firstView >= 0) {
        int y = rowY(firstView) + dropAt * row();
        g2.setColor(Tokens.ACCENT.color());
        g2.fillRect(10, y - 1, w - 20, 2);
      }
    }
    g2.dispose();
  }

  private static String clip(String s, FontMetrics fm, int width) {
    if (fm.stringWidth(s) <= width) {
      return s;
    }
    String out = s;
    while (out.length() > 1 && fm.stringWidth(out + "…") > width) {
      out = out.substring(0, out.length() - 1);
    }
    return out + "…";
  }

  private static void drawSpaced(Graphics2D g2, String s, int x, int y) {
    FontMetrics fm = g2.getFontMetrics();
    for (char c : s.toCharArray()) {
      g2.drawString(String.valueOf(c), x, y);
      x += fm.charWidth(c) + 1;
    }
  }
}
