package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.HistoryEvent;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.repo.HistoryDao;
import dev.homelabinv.core.service.AttachmentService;
import dev.homelabinv.core.service.DashboardService;
import dev.homelabinv.core.service.HistoryText;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.RackPanel;
import dev.homelabinv.desktop.frame.Navigator;
import dev.homelabinv.desktop.frame.Screen;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Font;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Timer;
import net.miginfocom.swing.MigLayout;
import org.jfree.chart.ChartFactory;
import org.jfree.chart.ChartPanel;
import org.jfree.chart.JFreeChart;
import org.jfree.chart.entity.CategoryItemEntity;
import org.jfree.chart.plot.CategoryPlot;
import org.jfree.chart.plot.PlotOrientation;
import org.jfree.chart.renderer.category.BarRenderer;
import org.jfree.data.category.DefaultCategoryDataset;
import org.jfree.data.time.Month;
import org.jfree.data.time.TimeSeries;
import org.jfree.data.time.TimeSeriesCollection;

/** The dashboard (SPEC 10.5): a grid of cards, refreshed when opened and every 60 s. */
public final class DashboardScreen implements Screen {
  private final AppContext ctx;
  private final Navigator nav;
  private final Consumer<Item> openItem;
  private final JPanel grid =
      new WidthTracking(
          new MigLayout(
              "insets 10, wrap 3, gap 10",
              "[0:0,grow,fill,sg c][0:0,grow,fill,sg c][0:0,grow,fill,sg c]",
              "[top]"));

  /** Follows the viewport's width, so the cards wrap instead of scrolling sideways. */
  static final class WidthTracking extends JPanel implements javax.swing.Scrollable {
    private static final long serialVersionUID = 1L;

    WidthTracking(java.awt.LayoutManager lm) {
      super(lm);
    }

    @Override
    public java.awt.Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(java.awt.Rectangle r, int o, int d) {
      return 16;
    }

    @Override
    public int getScrollableBlockIncrement(java.awt.Rectangle r, int o, int d) {
      return r.height - 32;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
      return false;
    }
  }

  private final JScrollPane scroll = new JScrollPane(grid);
  private final Timer timer =
      new Timer(
          60_000,
          e -> {
            if (grid.isShowing()) { // a hidden window doesn't poll the database
              refresh();
            }
          });

  public DashboardScreen(AppContext ctx, Navigator nav, Consumer<Item> openItem) {
    this.ctx = ctx;
    this.nav = nav;
    this.openItem = openItem;
    grid.setName("dashboard");
    scroll.setBorder(null);
    scroll.getVerticalScrollBar().setUnitIncrement(16);
  }

  static JPanel card(String title) {
    JPanel p = new JPanel(new MigLayout("insets 10, wrap 1", "[grow,fill]"));
    p.setBorder(
        BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(dev.homelabinv.desktop.ui.Tokens.BORDER.color()),
            BorderFactory.createEmptyBorder()));
    JLabel t = new JLabel(title);
    t.setFont(t.getFont().deriveFont(Font.BOLD, t.getFont().getSize2D() + 1f));
    p.add(t);
    return p;
  }

  JLabel link(String text, Runnable r) {
    JLabel l = new JLabel("<html><u>" + text + "</u></html>");
    l.setForeground(dev.homelabinv.desktop.ui.Tokens.ACCENT.color());
    l.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    l.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            r.run();
          }
        });
    return l;
  }

  record Extra(
      List<HistoryEvent> events,
      Map<UUID, String> names,
      Map<UUID, ImageIcon> thumbs,
      List<Object[]> racks,
      dev.homelabinv.core.service.LabelPoolService.Counts labels,
      List<DashboardService.ViewCard> viewCards) {}

  @Override
  public void refresh() {
    Background.run(
        () -> {
          DashboardService.Data d = new DashboardService(ctx.db()).load();
          List<HistoryEvent> ev =
              ctx.db().jdbi().withExtension(HistoryDao.class, x -> x.recent(10));
          Map<UUID, String> names = new java.util.HashMap<>();
          var lookup = new dev.homelabinv.core.service.ItemService(ctx.db());
          for (HistoryEvent e : ev) {
            if ("item".equals(e.entityType()) && !names.containsKey(e.entityId())) {
              try {
                var it = lookup.get(e.entityId());
                names.put(e.entityId(), it.assetTag() + " " + it.name());
              } catch (RuntimeException gone) {
                names.put(e.entityId(), "");
              }
            } else if ("location".equals(e.entityType()) && !names.containsKey(e.entityId())) {
              // FIXES F-18b: location events showed "editor created it" with no subject
              try {
                var l = new dev.homelabinv.core.service.LocationService(ctx.db()).get(e.entityId());
                names.put(e.entityId(), "Location " + l.name());
              } catch (RuntimeException gone) {
                names.put(e.entityId(), "A location");
              }
            }
          }
          Map<UUID, ImageIcon> thumbs = new java.util.HashMap<>();
          AttachmentService as = new AttachmentService(ctx.db());
          for (var r : d.recent()) {
            if (r.photoId() != null) {
              byte[] t = as.thumb(r.photoId(), 256);
              if (t != null) {
                var img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(t));
                if (img != null) {
                  double k = Math.min(64.0 / img.getWidth(), 48.0 / img.getHeight());
                  thumbs.put(
                      r.photoId(),
                      new ImageIcon(
                          img.getScaledInstance(
                              (int) (img.getWidth() * k),
                              (int) (img.getHeight() * k),
                              java.awt.Image.SCALE_SMOOTH)));
                }
              }
            }
          }
          List<Object[]> racks = new ArrayList<>();
          LocationService ls = new LocationService(ctx.db());
          ItemService is = new ItemService(ctx.db());
          for (UUID id : d.racks()) {
            Location l = ls.get(id);
            racks.add(new Object[] {l, is.rackOccupants(id)});
          }
          dev.homelabinv.core.service.LabelPoolService.Counts labels;
          try {
            labels = new dev.homelabinv.core.service.LabelPoolService(ctx.db()).counts();
          } catch (RuntimeException e) {
            labels = null; // an older schema: no card
          }
          List<DashboardService.ViewCard> viewCards;
          try {
            viewCards = new DashboardService(ctx.db()).viewCards(ctx.actor());
          } catch (RuntimeException e) {
            viewCards = List.of(); // no views table yet (older schema)
          }
          return new Object[] {d, new Extra(ev, names, thumbs, racks, labels, viewCards)};
        },
        r -> build((DashboardService.Data) r[0], (Extra) r[1]),
        e -> ErrorDialog.show(grid, e));
  }

  void build(DashboardService.Data d, Extra x) {
    grid.removeAll();
    JPanel totals = card("Totals");
    totals.add(big(d.owned() + " items owned"));
    // FIXES F-18b pass 2: HTML labels wrap in a narrow card instead of running into the next one
    totals.add(
        new JLabel(
            "<html>"
                + esc(
                    d.value().stripTrailingZeros().toPlainString()
                        + " "
                        + d.currency()
                        + " purchase value")
                + "</html>"));
    totals.add(
        new JLabel("<html>" + esc(d.deployedWatts() + " W drawn by deployed items") + "</html>"));
    grid.add(totals);

    JPanel att = card("Needs attention");
    var a = d.attention();
    att.add(
        link(a.maintenanceOverdue() + " overdue maintenance", () -> nav.go("maintenance", null)));
    att.add(link(a.loansOverdue() + " overdue loans", () -> nav.go("loans", null)));
    att.add(
        link(
            a.warrantyEnding() + " warranties ending ≤ 30 days",
            () -> nav.go("items", "warranty:<30d")));
    att.add(link(a.lowStock() + " low stock", () -> nav.go("stock", null)));
    att.add(link(a.rmaStale() + " in RMA > 30 days", () -> nav.go("items", "status:rma")));
    att.add(link(a.agentsOffline() + " offline print agents", () -> nav.go("labels", null)));
    att.add(link(a.printFailed() + " failed print jobs", () -> nav.go("labels", null)));
    att.add(link(a.faulty() + " faulty", () -> nav.go("items", "cond:faulty"))); // FIXES F-03
    grid.add(att);

    if (x.labels() != null) {
      grid.add(pendingLabelsCard(x.labels()));
    }

    // FILTERS 5.3, 7.2: cards made from saved views, then "Add card from view…"
    for (DashboardService.ViewCard vc : x.viewCards()) {
      grid.add(viewCard(vc));
    }
    grid.add(addViewCardCard());

    JPanel audits = card("Last audit");
    if (d.audits().isEmpty()) {
      audits.add(new JLabel("No sites yet."));
    }
    for (var s : d.audits()) {
      audits.add(
          new JLabel(
              s.site()
                  + ": "
                  + (s.lastFinished() == null
                      ? "never"
                      : java.time.LocalDate.ofInstant(
                              s.lastFinished(), dev.homelabinv.desktop.ui.DisplayZone.zone())
                          + " ("
                          + Duration.between(s.lastFinished(), Instant.now()).toDays()
                          + " days ago)")));
    }
    grid.add(audits);

    JPanel status = card("By status");
    DefaultCategoryDataset ds = new DefaultCategoryDataset();
    List<Status> shown = new ArrayList<>();
    for (var e : d.byStatus().entrySet()) {
      if (e.getValue() > 0) {
        ds.addValue(e.getValue(), "items", dev.homelabinv.core.i18n.Labels.of(e.getKey()));
        shown.add(e.getKey());
      }
    }
    JFreeChart bar =
        ChartFactory.createBarChart(
            null, null, null, ds, PlotOrientation.HORIZONTAL, false, true, false);
    CategoryPlot plot = bar.getCategoryPlot();
    themed(bar);
    BarRenderer br =
        new BarRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public java.awt.Paint getItemPaint(int row, int col) {
            return col < shown.size() ? Color.decode(shown.get(col).hex()) : Color.GRAY;
          }
        };
    br.setShadowVisible(false);
    br.setBarPainter(new org.jfree.chart.renderer.category.StandardBarPainter());
    plot.setRenderer(br);
    bar.setBackgroundPaint(null);
    ChartPanel cp = new ChartPanel(bar);
    cp.setName("statusChart");
    cp.setPreferredSize(new java.awt.Dimension(300, 220));
    cp.addChartMouseListener(
        new org.jfree.chart.ChartMouseListener() {
          @Override
          public void chartMouseClicked(org.jfree.chart.ChartMouseEvent e) {
            if (e.getEntity() instanceof CategoryItemEntity c) {
              nav.go("items", "status:" + c.getColumnKey());
            }
          }

          @Override
          public void chartMouseMoved(org.jfree.chart.ChartMouseEvent e) {}
        });
    status.add(cp, "grow, " + Ui.minH(220));
    grid.add(status);

    JPanel activity = card("Recent activity");
    for (HistoryEvent e : x.events()) {
      String who = x.names().getOrDefault(e.entityId(), "");
      JLabel l =
          new JLabel(
              "<html>"
                  + (who.isEmpty() ? "" : "<b>" + esc(who) + "</b>: ")
                  + esc(HistoryText.sentence(e))
                  + "</html>");
      l.setFont(l.getFont().deriveFont(l.getFont().getSize2D() - 1f));
      activity.add(l);
    }
    grid.add(activity, "span 2");

    JPanel recent = card("Recently added");
    for (var r : d.recent()) {
      JLabel l =
          link(
              r.assetTag() + "  " + esc(r.name()),
              () ->
                  Background.run(
                      () -> new ItemService(ctx.db()).get(r.id()),
                      openItem,
                      e -> ErrorDialog.show(grid, e)));
      ImageIcon ic = r.photoId() == null ? null : x.thumbs().get(r.photoId());
      if (ic != null) {
        l.setIcon(ic);
      }
      recent.add(l);
    }
    grid.add(recent);

    JPanel spend = card("Spending, last 24 months");
    TimeSeries ts = new TimeSeries("spend");
    for (Map.Entry<YearMonth, java.math.BigDecimal> e : d.spending().entrySet()) {
      ts.add(new Month(e.getKey().getMonthValue(), e.getKey().getYear()), e.getValue());
    }
    JFreeChart line =
        ChartFactory.createTimeSeriesChart(
            null, null, d.currency(), new TimeSeriesCollection(ts), false, true, false);
    themed(line);
    if (line.getXYPlot().getRangeAxis() instanceof org.jfree.chart.axis.NumberAxis na) {
      na.setAutoRangeIncludesZero(true);
      na.setAutoRangeMinimumSize(100); // no 1E-9 ticks when nothing was bought
    }
    line.setBackgroundPaint(null);
    ChartPanel lp = new ChartPanel(line);
    lp.setPreferredSize(Ui.size(300, 220));
    spend.add(lp, "grow, " + Ui.minH(220));
    grid.add(spend, "span 2");

    JPanel racks = card("Racks");
    if (x.racks().isEmpty()) {
      racks.add(new JLabel("No racks."));
    }
    for (Object[] r : x.racks()) {
      Location l = (Location) r[0];
      @SuppressWarnings("unchecked")
      List<Item> occ = (List<Item>) r[1];
      RackPanel rp = new RackPanel(false);
      rp.set(l, occ);
      rp.onOpen(openItem);
      racks.add(link(l.code(), () -> nav.go("location", l.id())));
      JScrollPane sp = new JScrollPane(rp);
      sp.setBorder(null);
      racks.add(sp, Ui.h(200));
    }
    grid.add(racks, "span 3");
    grid.revalidate();
    grid.repaint();
  }

  /**
   * PENDING-LABELS 4.3: "37 labels waiting · oldest 21 days · 4 not printed" (they are not items);
   * amber when a label waited longer than labels.stale_days (7.8).
   */
  JPanel pendingLabelsCard(dev.homelabinv.core.service.LabelPoolService.Counts c) {
    JPanel p = card("Pending labels");
    p.setName("pendingLabelsCard");
    String text =
        c.waiting()
            + (c.waiting() == 1 ? " label waiting" : " labels waiting")
            + (c.waiting() > 0
                ? " · oldest " + c.oldestDays() + (c.oldestDays() == 1 ? " day" : " days")
                : "")
            + (c.notPrinted() > 0 ? " · " + c.notPrinted() + " not printed" : "");
    JLabel l = link(text, () -> nav.go("pendingLabels", null));
    l.setName("pendingLabelsText");
    p.add(l);
    if (c.stale() > 0) {
      p.setBackground(dev.homelabinv.desktop.ui.Tokens.WARNING_TINT.color());
      p.setBorder(BorderFactory.createLineBorder(dev.homelabinv.desktop.ui.Tokens.WARNING.color()));
      JLabel s =
          new JLabel(
              c.stale() + (c.stale() == 1 ? " label has" : " labels have") + " waited too long");
      s.setName("pendingLabelsStale");
      s.setForeground(dev.homelabinv.desktop.ui.Tokens.WARNING.color());
      p.add(s);
    }
    return p;
  }

  /**
   * A view's card: its count (a link that opens Items with the view), amber when the view warns
   * when not empty and has items; Remove takes the card off this user's dashboard.
   */
  JPanel viewCard(DashboardService.ViewCard c) {
    JPanel p = card(c.title());
    p.setName("viewCard");
    p.putClientProperty("viewId", c.viewId());
    if (c.view() == null) {
      JLabel gone = new JLabel("The view was deleted or is no longer shared with you.");
      gone.setName("viewCardGone");
      p.add(gone);
    } else if (c.count() == null) {
      p.add(new JLabel("Can't count: " + esc(c.problem())));
    } else {
      int n = c.count();
      JLabel count = link(n + (n == 1 ? " item" : " items"), () -> nav.go("items", c.view()));
      count.setName("viewCardCount");
      count.setFont(count.getFont().deriveFont(Font.BOLD, count.getFont().getSize2D() + 6f));
      p.add(count);
    }
    if (c.warns()) {
      p.setBackground(dev.homelabinv.desktop.ui.Tokens.WARNING_TINT.color());
      p.setBorder(BorderFactory.createLineBorder(dev.homelabinv.desktop.ui.Tokens.WARNING.color()));
      p.putClientProperty("warns", Boolean.TRUE);
    }
    JLabel remove = link("Remove card", () -> removeCard(c.viewId()));
    remove.setName("viewCardRemove");
    remove.setFont(remove.getFont().deriveFont(remove.getFont().getSize2D() - 1f));
    p.add(remove);
    return p;
  }

  JPanel addViewCardCard() {
    JPanel p = card("Views");
    p.setName("addViewCard");
    JLabel add = link("+ Add card from view…", this::addCardFromView);
    add.setName("addViewCardLink");
    p.add(add);
    JLabel hint =
        new JLabel("<html>A card shows a saved view's count and opens Items with it.</html>");
    hint.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
    p.add(hint);
    return p;
  }

  /** Asks for a view (own, shared or built-in, warn-when-not-empty ones first) and adds it. */
  void addCardFromView() {
    dev.homelabinv.core.filter.ViewService vs =
        new dev.homelabinv.core.filter.ViewService(ctx.db());
    Background.run(
        () -> {
          List<UUID> have = vs.dashboardCards(ctx.actor());
          return vs.list(ctx.actor(), "items").stream()
              .filter(v -> !have.contains(v.id()))
              .sorted(
                  java.util.Comparator.comparing(
                      (dev.homelabinv.core.filter.ViewService.View v) -> !v.warnWhenNotEmpty()))
              .toList();
        },
        views -> {
          if (views.isEmpty()) {
            javax.swing.JOptionPane.showMessageDialog(
                grid, "Every view you can open is on the dashboard already.");
            return;
          }
          javax.swing.JComboBox<dev.homelabinv.core.filter.ViewService.View> box =
              new javax.swing.JComboBox<>(
                  views.toArray(new dev.homelabinv.core.filter.ViewService.View[0]));
          box.setName("addViewCardCombo");
          box.setRenderer(
              new javax.swing.DefaultListCellRenderer() {
                private static final long serialVersionUID = 1L;

                @Override
                public java.awt.Component getListCellRendererComponent(
                    javax.swing.JList<?> l, Object v, int i, boolean sel, boolean f) {
                  super.getListCellRendererComponent(l, v, i, sel, f);
                  if (v instanceof dev.homelabinv.core.filter.ViewService.View vw) {
                    setText((vw.warnWhenNotEmpty() ? "⚠ " : "") + vw.name());
                  }
                  return this;
                }
              });
          if (javax.swing.JOptionPane.showConfirmDialog(
                  grid,
                  box,
                  "Add Card from View",
                  javax.swing.JOptionPane.OK_CANCEL_OPTION,
                  javax.swing.JOptionPane.PLAIN_MESSAGE)
              == javax.swing.JOptionPane.OK_OPTION) {
            addCard((dev.homelabinv.core.filter.ViewService.View) box.getSelectedItem());
          }
        },
        e -> ErrorDialog.show(grid, e));
  }

  void addCard(dev.homelabinv.core.filter.ViewService.View v) {
    if (v == null) {
      return;
    }
    Background.run(
        () -> {
          new dev.homelabinv.core.filter.ViewService(ctx.db())
              .addDashboardCard(ctx.actor(), v.id());
          return null;
        },
        x -> refresh(),
        e -> ErrorDialog.show(grid, e));
  }

  void removeCard(UUID viewId) {
    Background.run(
        () -> {
          new dev.homelabinv.core.filter.ViewService(ctx.db())
              .removeDashboardCard(ctx.actor(), viewId);
          return null;
        },
        x -> refresh(),
        e -> ErrorDialog.show(grid, e));
  }

  static JLabel big(String s) {
    JLabel l = new JLabel(s);
    l.setFont(l.getFont().deriveFont(Font.BOLD, l.getFont().getSize2D() + 6f));
    return l;
  }

  static String esc(String s) {
    return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;");
  }

  @Override
  public String id() {
    return "dashboard";
  }

  @Override
  public String title() {
    return "Dashboard";
  }

  @Override
  public JComponent component() {
    return scroll;
  }

  @Override
  public void open(Object arg) {
    refresh();
    timer.start();
  }

  /** FIXES F-18b: chart colours from the theme tokens (the plots were white in dark mode). */
  static void themed(JFreeChart c) {
    Color text = dev.homelabinv.desktop.ui.Tokens.TEXT.color();
    Color muted = dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color();
    Color grid = dev.homelabinv.desktop.ui.Tokens.BORDER.color();
    c.setBackgroundPaint(null);
    org.jfree.chart.plot.Plot p = c.getPlot();
    p.setBackgroundPaint(dev.homelabinv.desktop.ui.Tokens.SURFACE.color());
    p.setOutlinePaint(grid);
    java.util.List<org.jfree.chart.axis.Axis> axes = new java.util.ArrayList<>();
    if (p instanceof CategoryPlot cp) {
      axes.add(cp.getDomainAxis());
      axes.add(cp.getRangeAxis());
      cp.setRangeGridlinePaint(grid);
    } else if (p instanceof org.jfree.chart.plot.XYPlot xp) {
      axes.add(xp.getDomainAxis());
      axes.add(xp.getRangeAxis());
      xp.setRangeGridlinePaint(grid);
      xp.setDomainGridlinePaint(grid);
    }
    for (org.jfree.chart.axis.Axis a : axes) {
      if (a != null) {
        a.setTickLabelPaint(muted);
        a.setLabelPaint(text);
        a.setAxisLinePaint(grid);
        a.setTickMarkPaint(grid);
        // FIXES F-18b pass 2: chart text follows the text size (JFreeChart's 10 / 12 pt at 13)
        a.setTickLabelFont(Ui.body().deriveFont(java.awt.Font.PLAIN, (float) Ui.px(10)));
        a.setLabelFont(Ui.body().deriveFont(java.awt.Font.PLAIN, (float) Ui.px(12)));
      }
    }
    // room on the right for the last date label ("Dec-2026" was cut to "Dec-202")
    c.setPadding(new org.jfree.chart.ui.RectangleInsets(0, 0, 0, Ui.S16));
  }
}
