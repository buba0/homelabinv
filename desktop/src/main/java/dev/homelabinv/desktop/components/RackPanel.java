package dev.homelabinv.desktop.components;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.domain.RackNumbering;
import dev.homelabinv.core.service.ItemService;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * The rack view (SPEC 4.3): front and rear side by side, 20 px per U scaled with the font, items as
 * rounded rectangles in their status colour, U numbers on both sides, hover "+" on empty Us, and
 * drag up/down with a ghost that turns red where it would overlap.
 */
public final class RackPanel extends JComponent {
  /** What a drop asks for: the item and its new lowest U. */
  public record Drop(Item item, int newStart) {}

  private Location rack;
  private List<Item> items = List.of();
  private final boolean editable;
  private int uPx;
  private Consumer<Item> onOpen = i -> {};
  private Consumer<Drop> onDrop = d -> {};
  private BiConsumer<Integer, RackFace> onEmptyClick = (u, f) -> {};
  private BiConsumer<Item, MouseEvent> onMenu = (i, e) -> {};
  private EmptyMenu onEmptyMenu = (u, f, e) -> {};
  private Consumer<MouseEvent> onFrameMenu = e -> {};
  private Placer placer;
  // FIXES F-14: the ghost of items dragged in from the placing panel
  private Integer ghostU;
  private RackFace ghostFace;
  private List<Integer> ghostHeights = List.of();
  private int marked = -1;
  private RackFace markedFace;

  /** Right-click on an empty U (SPEC-MENUS 7.5). */
  @FunctionalInterface
  public interface EmptyMenu {
    void show(int u, RackFace face, MouseEvent e);
  }

  /** FIXES F-14: drops from the placing panel. */
  public interface Placer {
    /** The ids being dragged now (from the placing panel), or empty. */
    List<java.util.UUID> dragging();

    /** The height in U each would take. */
    int height(java.util.UUID id);

    /** Places the items stacked upward from {@code u}. */
    void place(List<java.util.UUID> ids, int u, RackFace face);
  }

  private Item dragging;
  private int dragStart;
  private int dragOffsetU;
  private Point hover;

  public RackPanel(boolean editable) {
    this.editable = editable;
    setName("rackPanel");
    uPx = Math.max(16, Math.round(20 * UIManager.getFont("Label.font").getSize2D() / 12f));
    setToolTipText("");
    MouseAdapter m =
        new MouseAdapter() {
          @Override
          public void mouseMoved(MouseEvent e) {
            hover = e.getPoint();
            repaint();
          }

          @Override
          public void mouseExited(MouseEvent e) {
            hover = null;
            repaint();
          }

          @Override
          public void mousePressed(MouseEvent e) {
            if (e.isPopupTrigger()) {
              menu(e);
              return;
            }
            Item it = itemAt(e.getPoint());
            if (it != null
                && editable
                && SwingUtilities.isLeftMouseButton(e)
                && e.getClickCount() == 1) {
              dragging = it;
              dragStart = it.rackUStart();
              Integer u = uAt(e.getPoint());
              dragOffsetU = u == null ? 0 : u - it.rackUStart();
            }
          }

          @Override
          public void mouseDragged(MouseEvent e) {
            if (dragging != null) {
              Integer u = uAt(e.getPoint());
              if (u != null) {
                dragStart = clamp(u - dragOffsetU, dragging.rackUHeight());
              }
              repaint();
            }
          }

          @Override
          public void mouseReleased(MouseEvent e) {
            if (e.isPopupTrigger()) {
              menu(e);
              return;
            }
            if (dragging != null) {
              Item d = dragging;
              int to = dragStart;
              dragging = null;
              repaint();
              if (to != d.rackUStart() && free(d, to)) {
                onDrop.accept(new Drop(d, to));
              }
            }
          }

          @Override
          public void mouseClicked(MouseEvent e) {
            Item it = itemAt(e.getPoint());
            if (e.getClickCount() == 2 && it != null) {
              onOpen.accept(it);
            } else if (e.getClickCount() == 1
                && it == null
                && editable
                && SwingUtilities.isLeftMouseButton(e)) {
              Integer u = uAt(e.getPoint());
              RackFace f = faceAt(e.getPoint());
              if (u != null && f != null) {
                onEmptyClick.accept(u, f);
              }
            }
          }
        };
    addMouseListener(m);
    addMouseMotionListener(m);
  }

  void menu(MouseEvent e) {
    Item it = itemAt(e.getPoint());
    if (it != null) {
      onMenu.accept(it, e);
      return;
    }
    Integer u = uAt(e.getPoint());
    RackFace f = faceAt(e.getPoint());
    if (u != null && f != null) {
      onEmptyMenu.show(u, f, e);
    } else {
      onFrameMenu.accept(e);
    }
  }

  public void onEmptyMenu(EmptyMenu c) {
    onEmptyMenu = c;
  }

  public void onFrameMenu(Consumer<MouseEvent> c) {
    onFrameMenu = c;
  }

  /** The U and face the placing panel targets: a light outline. -1 clears it. */
  public void mark(int u, RackFace face) {
    marked = u;
    markedFace = face;
    repaint();
  }

  /** FIXES F-14: accepts items dragged from the placing panel, with a green or red ghost. */
  public void setPlacer(Placer p) {
    placer = p;
    setTransferHandler(
        new javax.swing.TransferHandler() {
          private static final long serialVersionUID = 1L;

          @Override
          public boolean canImport(TransferSupport s) {
            if (placer == null || !s.isDrop() || placer.dragging().isEmpty()) {
              return false;
            }
            Point pt = s.getDropLocation().getDropPoint();
            Integer u = uAt(pt);
            RackFace f = faceAt(pt);
            if (u == null || f == null) {
              clearGhost();
              return false;
            }
            ghostU = u;
            ghostFace = f;
            ghostHeights = placer.dragging().stream().map(placer::height).toList();
            repaint();
            return ghostFits();
          }

          @Override
          public boolean importData(TransferSupport s) {
            if (!canImport(s)) {
              clearGhost();
              return false;
            }
            int u = ghostU;
            RackFace f = ghostFace;
            List<java.util.UUID> ids = placer.dragging();
            clearGhost();
            placer.place(ids, u, f);
            return true;
          }
        });
    try {
      getDropTarget()
          .addDropTargetListener(
              new java.awt.dnd.DropTargetAdapter() {
                @Override
                public void drop(java.awt.dnd.DropTargetDropEvent e) {}

                @Override
                public void dragExit(java.awt.dnd.DropTargetEvent e) {
                  clearGhost();
                }
              });
    } catch (java.util.TooManyListenersException | NullPointerException e) {
      // the ghost then clears on the next drop
    }
  }

  private void clearGhost() {
    ghostU = null;
    ghostFace = null;
    ghostHeights = List.of();
    repaint();
  }

  /** Whether the first dragged item fits at the ghost U (the rest stack while they fit). */
  boolean ghostFits() {
    if (ghostU == null || ghostHeights.isEmpty()) {
      return false;
    }
    return ItemService.rackFree(
        units(), items, null, new ItemService.RackPos(ghostU, ghostHeights.get(0), ghostFace));
  }

  /** How many Us are free from {@code u} upward on {@code face} (for "1U free here"). */
  public int freeFrom(int u, RackFace face) {
    int n = 0;
    while (u + n <= units()
        && ItemService.rackFree(units(), items, null, new ItemService.RackPos(u + n, 1, face))) {
      n++;
    }
    return n;
  }

  /** The centre of unit {@code u} on {@code face} (tests, keyboard placing). */
  public Point pointOf(int u, RackFace face) {
    return new Point(faceX(face) + FACE_W / 2, yOf(u) + uPx / 2);
  }

  public List<Item> occupants() {
    return items;
  }

  public Location rack() {
    return rack;
  }

  public void onOpen(Consumer<Item> c) {
    onOpen = c;
  }

  public void onDrop(Consumer<Drop> c) {
    onDrop = c;
  }

  public void onEmptyClick(BiConsumer<Integer, RackFace> c) {
    onEmptyClick = c;
  }

  public void onMenu(BiConsumer<Item, MouseEvent> c) {
    onMenu = c;
  }

  /**
   * FILTERS 7.2 "Highlight matching": items whose id is in the set are outlined, the others dimmed.
   * Null turns it off.
   */
  private java.util.Set<java.util.UUID> highlight;

  public void setHighlight(java.util.Set<java.util.UUID> ids) {
    highlight = ids == null ? null : java.util.Set.copyOf(ids);
    repaint();
  }

  public java.util.Set<java.util.UUID> highlight() {
    return highlight;
  }

  /** True when highlighting is on and {@code i} doesn't match (drawn dimmed). */
  public boolean dimmed(Item i) {
    return highlight != null && !highlight.contains(i.id());
  }

  public void set(Location rack, List<Item> items) {
    this.rack = rack;
    this.items = items.stream().filter(Item::racked).toList();
    revalidate();
    repaint();
  }

  int units() {
    return rack == null || rack.rackUnits() == null ? 42 : rack.rackUnits();
  }

  boolean topDown() {
    return rack != null && rack.rackNumbering() == RackNumbering.TOP_DOWN;
  }

  int clamp(int start, int height) {
    return Math.max(1, Math.min(units() - height + 1, start));
  }

  static final int NUM_W = 28;
  static final int FACE_W = 220;
  static final int GAP = 24;
  static final int TOP = 22;

  int faceX(RackFace f) {
    return f == RackFace.REAR ? NUM_W * 2 + FACE_W + GAP + NUM_W : NUM_W;
  }

  /** Top y of unit {@code u} (1-based). */
  int yOf(int u) {
    int row = topDown() ? u - 1 : units() - u;
    return TOP + row * uPx;
  }

  Integer uAt(Point p) {
    int row = (p.y - TOP) / uPx;
    if (p.y < TOP || row < 0 || row >= units()) {
      return null;
    }
    return topDown() ? row + 1 : units() - row;
  }

  RackFace faceAt(Point p) {
    if (p.x >= faceX(RackFace.FRONT) && p.x < faceX(RackFace.FRONT) + FACE_W) {
      return RackFace.FRONT;
    }
    if (p.x >= faceX(RackFace.REAR) && p.x < faceX(RackFace.REAR) + FACE_W) {
      return RackFace.REAR;
    }
    return null;
  }

  static boolean shows(Item i, RackFace f) {
    return i.rackFace() == RackFace.BOTH || i.rackFace() == f;
  }

  Rectangle rect(Item i, RackFace f, int start) {
    int top = yOf(start + i.rackUHeight() - 1);
    int bottom = yOf(start) + uPx;
    if (topDown()) {
      top = yOf(start);
      bottom = yOf(start + i.rackUHeight() - 1) + uPx;
    }
    return new Rectangle(faceX(f) + 2, top + 1, FACE_W - 4, bottom - top - 2);
  }

  Item itemAt(Point p) {
    RackFace f = faceAt(p);
    if (f == null) {
      return null;
    }
    for (Item i : items) {
      if (shows(i, f) && rect(i, f, i.rackUStart()).contains(p)) {
        return i;
      }
    }
    return null;
  }

  /** Same overlap rule as the service (SPEC 4.3): same face, any shared U; both blocks both. */
  boolean free(Item self, int start) {
    return ItemService.rackFree(
        units(),
        items,
        self.id(),
        new ItemService.RackPos(start, self.rackUHeight(), self.rackFace()));
  }

  @Override
  public Dimension getPreferredSize() {
    return new Dimension(NUM_W * 4 + FACE_W * 2 + GAP + 4, TOP + units() * uPx + 30);
  }

  @Override
  public String getToolTipText(MouseEvent e) {
    Item i = itemAt(e.getPoint());
    if (i == null) {
      return null;
    }
    String depth =
        i.rackFace() == RackFace.BOTH
            ? faceAt(e.getPoint()) == RackFace.REAR
                ? "Full depth, mounted from the front<br>"
                : "Full depth<br>"
            : "";
    return "<html>"
        + depth
        + "<b>"
        + esc(i.name())
        + "</b> "
        + i.assetTag()
        + "<br>"
        + (i.model() == null ? "" : esc(i.model()) + "<br>")
        + (i.serialNumber() == null ? "" : "S/N " + esc(i.serialNumber()) + "<br>")
        + dev.homelabinv.core.i18n.Labels.of(i.status())
        + (i.primaryIp() == null ? "" : " · " + i.primaryIp())
        + (i.powerDrawW() == null ? "" : " · " + i.powerDrawW() + " W")
        + "</html>";
  }

  static String esc(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;");
  }

  @Override
  protected void paintComponent(Graphics g0) {
    Graphics2D g = (Graphics2D) g0.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    paintRack(g);
    g.dispose();
  }

  void paintRack(Graphics2D g) {
    Color fg = UIManager.getColor("Label.foreground");
    if (fg == null) {
      fg = Color.BLACK;
    }
    Font small =
        getFont() == null ? new Font(Font.SANS_SERIF, Font.PLAIN, 10) : getFont().deriveFont(10f);
    g.setFont(small.deriveFont(Font.BOLD, 11f));
    for (RackFace f : List.of(RackFace.FRONT, RackFace.REAR)) {
      int x = faceX(f);
      g.setColor(fg);
      g.drawString(f == RackFace.FRONT ? "Front" : "Rear", x, TOP - 6);
      g.setColor(new Color(0x334155));
      g.fillRect(x - 3, TOP - 3, FACE_W + 6, units() * uPx + 6);
      g.setColor(dev.homelabinv.desktop.ui.Tokens.SURFACE.color());
      g.fillRect(x, TOP, FACE_W, units() * uPx);
      g.setFont(small);
      FontMetrics fm = g.getFontMetrics();
      for (int u = 1; u <= units(); u++) {
        int y = yOf(u);
        g.setColor(dev.homelabinv.desktop.ui.Tokens.BORDER.color());
        g.drawLine(x, y + uPx - 1, x + FACE_W, y + uPx - 1);
        g.setColor(fg);
        String n = String.valueOf(u);
        g.drawString(n, x - 6 - fm.stringWidth(n), y + uPx - 5);
        g.drawString(n, x + FACE_W + 6, y + uPx - 5);
      }
      for (Item i : items) {
        if (!shows(i, f) || i == dragging) {
          continue;
        }
        paintItem(g, i, f, i.rackUStart(), false, dimmed(i));
        if (f == RackFace.REAR && i.rackFace() == RackFace.BOTH) {
          hatch(g, rect(i, f, i.rackUStart())); // FIXES F-15: full depth, mounted from the front
        }
        if (highlight != null && highlight.contains(i.id())) {
          Rectangle r = rect(i, f, i.rackUStart());
          g.setColor(dev.homelabinv.desktop.ui.Tokens.ACCENT.color());
          g.setStroke(new BasicStroke(3f));
          g.drawRoundRect(r.x - 1, r.y - 1, r.width + 2, r.height + 2, 9, 9);
          g.setStroke(new BasicStroke(1f));
        }
      }
      if (marked > 0 && markedFace == f) {
        g.setColor(new Color(0x2563eb));
        g.setStroke(new BasicStroke(2f));
        g.drawRect(x + 1, yOf(marked) + 1, FACE_W - 3, uPx - 3);
        g.setStroke(new BasicStroke(1f));
      }
      if (ghostU != null && ghostFace == f) {
        boolean ok = ghostFits();
        int u0 = ghostU;
        for (int h : ghostHeights) {
          int top = topDown() ? yOf(u0) : yOf(u0 + h - 1);
          int bottom = topDown() ? yOf(u0 + h - 1) + uPx : yOf(u0) + uPx;
          Color c = ok ? new Color(22, 163, 74, 120) : new Color(220, 38, 38, 120);
          g.setColor(c);
          g.fillRoundRect(x + 2, top + 1, FACE_W - 4, bottom - top - 2, 8, 8);
          u0 += h;
          ok =
              ok
                  && u0 <= units()
                  && ItemService.rackFree(
                      units(), items, null, new ItemService.RackPos(u0, 1, ghostFace));
        }
      }
      if (dragging != null && shows(dragging, f)) {
        paintItem(g, dragging, f, dragging.rackUStart(), false, true);
        boolean ok = free(dragging, dragStart);
        Rectangle r = rect(dragging, f, dragStart);
        g.setColor(ok ? new Color(0x2563eb) : new Color(0xdc2626));
        g.setStroke(
            new BasicStroke(
                2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1f, new float[] {6f, 4f}, 0f));
        g.drawRoundRect(r.x, r.y, r.width, r.height, 8, 8);
        g.setStroke(new BasicStroke(1f));
      }
      if (hover != null
          && editable
          && dragging == null
          && faceAt(hover) == f
          && itemAt(hover) == null) {
        Integer u = uAt(hover);
        if (u != null) {
          g.setColor(new Color(0x94a3b8));
          g.setFont(small.deriveFont(Font.BOLD, 13f));
          g.drawString("+", x + FACE_W / 2 - 4, yOf(u) + uPx - 4);
          g.setFont(small);
        }
      }
    }
    int used = 0;
    int watts = 0;
    for (Item i : items) {
      used += i.rackUHeight();
      watts += i.powerDrawW() == null ? 0 : i.powerDrawW();
    }
    g.setColor(fg);
    g.setFont(small.deriveFont(12f));
    g.drawString(
        used + " / " + units() + " U used · " + (watts + extraWatts) + " W",
        NUM_W,
        TOP + units() * uPx + 22);
  }

  private int extraWatts;

  /** Watts of children (disks in servers) added to the footer. */
  public void extraWatts(int w) {
    extraWatts = w;
    repaint();
  }

  /** Light diagonal lines over a full-depth item on the rear face (FIXES F-15). */
  static void hatch(Graphics2D g, Rectangle r) {
    Graphics2D h = (Graphics2D) g.create();
    h.clip(new java.awt.geom.RoundRectangle2D.Float(r.x, r.y, r.width, r.height, 8, 8));
    h.setColor(new Color(255, 255, 255, 110));
    h.setStroke(new BasicStroke(1.5f));
    for (int k = -r.height; k < r.width; k += 8) {
      h.drawLine(r.x + k, r.y + r.height, r.x + k + r.height, r.y);
    }
    h.dispose();
  }

  void paintItem(Graphics2D g, Item i, RackFace f, int start, boolean ghost, boolean faded) {
    Rectangle r = rect(i, f, start);
    Color c = Color.decode(i.status().hex());
    if (faded) {
      c = new Color(c.getRed(), c.getGreen(), c.getBlue(), 90);
    }
    g.setColor(c);
    g.fillRoundRect(r.x, r.y, r.width, r.height, 8, 8);
    g.setColor(c.darker());
    g.drawRoundRect(r.x, r.y, r.width, r.height, 8, 8);
    g.setColor(Color.WHITE);
    Font base =
        getFont() == null ? new Font(Font.SANS_SERIF, Font.PLAIN, 11) : getFont().deriveFont(11f);
    g.setFont(base.deriveFont(Font.BOLD));
    FontMetrics fm = g.getFontMetrics();
    String line =
        i.name() + "  " + i.assetTag() + (i.hostname() == null ? "" : "  " + i.hostname());
    g.drawString(
        clip(line, fm, r.width - 10),
        r.x + 6,
        r.y + Math.min(r.height - 4, (r.height + fm.getAscent()) / 2 - 2));
  }

  static String clip(String s, FontMetrics fm, int w) {
    if (fm.stringWidth(s) <= w) {
      return s;
    }
    String e = "…";
    int n = s.length();
    while (n > 0 && fm.stringWidth(s.substring(0, n) + e) > w) {
      n--;
    }
    return s.substring(0, n) + e;
  }

  /** "Export PNG": the panel rendered to an image. */
  public BufferedImage toImage() {
    Dimension d = getPreferredSize();
    BufferedImage img = new BufferedImage(d.width, d.height, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics();
    g.setColor(Color.WHITE);
    g.fillRect(0, 0, d.width, d.height);
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    paintRack(g);
    g.dispose();
    return img;
  }

  /** Items placed in this rack but without a U (listed under the drawing). */
  public static List<Item> unracked(List<Item> inRack) {
    List<Item> out = new ArrayList<>();
    for (Item i : inRack) {
      if (!i.racked() && i.parentId() == null) {
        out.add(i);
      }
    }
    return out;
  }
}
