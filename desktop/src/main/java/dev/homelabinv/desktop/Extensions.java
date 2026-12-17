package dev.homelabinv.desktop;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Loan;
import dev.homelabinv.core.domain.RmaCase;
import dev.homelabinv.core.service.LoanService;
import dev.homelabinv.desktop.dialogs.StatusDialog;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.screens.ItemScreen;
import dev.homelabinv.desktop.screens.ItemsScreen;
import dev.homelabinv.desktop.screens.LoansScreen;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.util.List;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import net.miginfocom.swing.MigLayout;

/**
 * Wires the screens, tabs and actions of phases 4 and later into the frame's registries. Called
 * once from {@code App.main} before any window opens.
 */
public final class Extensions {
  private static boolean installed;

  private Extensions() {}

  public static synchronized void install() {
    if (installed) {
      return;
    }
    installed = true;
    // FIXES F-17: Settings pages and fields in the command palette
    dev.homelabinv.desktop.dialogs.SettingsWindow.registerPaletteSource();
    // ---- phase 4: status, loans, RMA ----
    ItemScreen.ACTIONS.add(
        new ItemScreen.HeaderAction() {
          @Override
          public String label() {
            return "Change status";
          }

          @Override
          public Action needs() {
            return Action.CHANGE_STATUS;
          }

          @Override
          public void run(ItemScreen screen, Item item) {
            StatusDialog.open(
                SwingUtilities.getWindowAncestor(screen.component()),
                screen.ctx(),
                List.of(item),
                screen::refresh);
          }
        });
    ItemsScreen.BULK.add(
        new ItemsScreen.BulkAction(
            dev.homelabinv.desktop.actions.Shortcuts.tip("Change status…", "item.status"),
            Action.CHANGE_STATUS,
            (s, items) ->
                StatusDialog.open(
                    SwingUtilities.getWindowAncestor(s.panel()), s.ctx(), items, s::refresh)));
    MainFrame.SCREENS.put("loans", f -> new LoansScreen(f.ctx(), f::openItem));
    ItemScreen.TABS.add(tab("Purchase & warranty", Extensions::rmaTab));
    ItemScreen.TABS.add(tab("Loans", Extensions::loansTab));
    // ---- phase 11: self-update (SPEC-UPDATE 4) ----
    MainFrame.STATUS.add(dev.homelabinv.desktop.update.UpdateBadge::create);
    // ---- phase 9: dashboard, reports, CSV, SMART, webhooks ----
    MainFrame.SCREENS.put(
        "dashboard",
        f -> new dev.homelabinv.desktop.screens.DashboardScreen(f.ctx(), f.nav(), f::openItem));
    MainFrame.SCREENS.put(
        "reports",
        f ->
            new dev.homelabinv.desktop.screens.ReportsScreen(
                f.ctx(), () -> f.itemsScreen().spec())); // FILTERS 7.2 "Limit to"
    ItemsScreen.BULK.add(
        new ItemsScreen.BulkAction(
            "Export CSV…",
            Action.EXPORT_CSV,
            (s, items) -> {
              if (s.allMatchingSelected()) {
                s.exportList(); // FILTERS 7.2: every matching row, as shown, in the list's sort
              } else {
                dev.homelabinv.desktop.dialogs.ExtrasDialogs.exportCsv(s.panel(), s.ctx(), items);
              }
            }));
    // ---- phase 8: notes, files, interfaces and cabling, rack view ----
    ItemScreen.TABS.add(0, tab("Interfaces", ItemTabs::interfaces));
    ItemScreen.TABS.add(tab("Notes", ItemTabs::notes));
    ItemScreen.TABS.add(tab("Files", ItemTabs::files));
    ItemScreen.TABS.add(tab("Links", ItemTabs::links)); // FIXES F-04
    ItemScreen.OVERVIEW.add(Extensions::pinnedNotes);
    dev.homelabinv.desktop.screens.LocationScreen.SECTIONS.add(0, Extensions::rackSection);
    // ---- phase 7: purchases, warranty, maintenance, stock, notifications ----
    MainFrame.SCREENS.put(
        "purchases", f -> new dev.homelabinv.desktop.screens.PurchasesScreen(f.ctx()));
    MainFrame.SCREENS.put(
        "maintenance", f -> new dev.homelabinv.desktop.screens.MaintenanceScreen(f.ctx()));
    MainFrame.SCREENS.put(
        "stock", f -> new dev.homelabinv.desktop.screens.StockScreen(f.ctx(), f::openItem));
    MainFrame.STATUS.add(dev.homelabinv.desktop.components.NotificationBell::create);
    PURCHASE_SECTIONS.add(Extensions::warrantySection);
    ItemScreen.TABS.add(tab("Maintenance", Extensions::maintenanceTab));
    // ---- phase 6: scanning and audits ----
    MainFrame.TOOLBAR.add(dev.homelabinv.desktop.scan.ScanBar::new);
    MainFrame.STATUS.add(dev.homelabinv.desktop.scan.ScanBar::statusBadge);
    dev.homelabinv.desktop.screens.LocationScreen.BUTTONS.add(
        new dev.homelabinv.desktop.screens.LocationScreen.Button() {
          @Override
          public String label() {
            return "Start audit";
          }

          @Override
          public Action needs() {
            return Action.RUN_AUDITS;
          }

          @Override
          public void run(
              dev.homelabinv.desktop.screens.LocationScreen screen,
              dev.homelabinv.core.domain.Location location) {
            if (SwingUtilities.getWindowAncestor(screen.component()) instanceof MainFrame f) {
              dev.homelabinv.desktop.scan.AuditDialog.start(f, location);
            }
          }
        });
    dev.homelabinv.desktop.screens.LocationScreen.SECTIONS.add(Extensions::auditsSection);
    // ---- phase 5: labels and printing ----
    MainFrame.SCREENS.put("labels", f -> new dev.homelabinv.desktop.screens.LabelsScreen(f.ctx()));
    // PENDING-LABELS 4.1, 4.3: the Pending Labels screen, its line on a location
    MainFrame.SCREENS.put(
        dev.homelabinv.desktop.labels.PendingLabelsScreen.ID,
        f -> new dev.homelabinv.desktop.labels.PendingLabelsScreen(f.ctx(), f));
    dev.homelabinv.desktop.screens.LocationScreen.SECTIONS.add(
        dev.homelabinv.desktop.labels.PendingLabelsScreen::taggedHere);
    ItemScreen.ACTIONS.add(
        new ItemScreen.HeaderAction() {
          @Override
          public String label() {
            return "Print label";
          }

          @Override
          public Action needs() {
            return Action.PRINT_LABELS;
          }

          @Override
          public void run(ItemScreen screen, Item item) {
            dev.homelabinv.desktop.dialogs.PrintDialog.forItems(
                SwingUtilities.getWindowAncestor(screen.component()), screen.ctx(), List.of(item));
          }
        });
    ItemsScreen.BULK.add(
        new ItemsScreen.BulkAction(
            dev.homelabinv.desktop.actions.Shortcuts.tip("Print labels…", "file.print"),
            Action.PRINT_LABELS,
            (s, items) ->
                dev.homelabinv.desktop.dialogs.PrintDialog.forItems(
                    SwingUtilities.getWindowAncestor(s.panel()), s.ctx(), items)));
    dev.homelabinv.desktop.screens.LocationScreen.BUTTONS.add(
        new dev.homelabinv.desktop.screens.LocationScreen.Button() {
          @Override
          public String label() {
            return "Print label";
          }

          @Override
          public Action needs() {
            return Action.PRINT_LABELS;
          }

          @Override
          public void run(
              dev.homelabinv.desktop.screens.LocationScreen screen,
              dev.homelabinv.core.domain.Location location) {
            dev.homelabinv.desktop.dialogs.PrintDialog.forLocation(
                SwingUtilities.getWindowAncestor(screen.component()), screen.ctx(), location);
          }
        });
  }

  /** A tab from a builder function. */
  static ItemScreen.Tab tab(String title, TabBuilder b) {
    return new ItemScreen.Tab() {
      @Override
      public String title() {
        return title;
      }

      @Override
      public JComponent build(AppContext ctx, Item item, Runnable reload) {
        return b.build(ctx, item, reload);
      }
    };
  }

  /** Builds a tab body. */
  @FunctionalInterface
  public interface TabBuilder {
    JComponent build(AppContext ctx, Item item, Runnable reload);
  }

  /** Purchase &amp; warranty tab: RMA cases now; purchases and warranty join in phase 7. */
  static JComponent rmaTab(AppContext ctx, Item item, Runnable reload) {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow,fill]"));
    p.setName("purchaseTab");
    DefaultListModel<String> m = new DefaultListModel<>();
    p.add(new JLabel("RMA cases"));
    p.add(new JScrollPane(new dev.homelabinv.desktop.components.HList<>(m)), "grow");
    for (TabBuilder s : PURCHASE_SECTIONS) {
      p.add(s.build(ctx, item, reload), "grow");
    }
    if (item.soldDate() != null) {
      p.add(
          new JLabel(
              "Sold "
                  + item.soldDate()
                  + " for "
                  + item.soldPrice().toPlainString()
                  + " "
                  + item.soldCurrency()
                  + (item.soldTo() == null ? "" : " to " + item.soldTo())));
    }
    Background.run(
        () -> new LoanService(ctx.db()).rmaCases(item.id()),
        list -> {
          if (list.isEmpty()) {
            m.addElement("No RMA cases.");
          }
          for (RmaCase r : list) {
            m.addElement(
                r.caseNumber()
                    + " · "
                    + r.vendorName()
                    + " · sent "
                    + r.sentOn()
                    + (r.trackingOut() == null ? "" : " · tracking " + r.trackingOut())
                    + (r.outcome() == null
                        ? " · open"
                        : " · " + r.outcome() + " " + r.receivedBackOn())
                    + (r.replacementSerial() == null
                        ? ""
                        : " · new serial " + r.replacementSerial()));
          }
        },
        e -> ErrorDialog.show(p, e));
    return p;
  }

  /** Blocks added to the Purchase &amp; warranty tab by later phases. */
  public static final List<TabBuilder> PURCHASE_SECTIONS = new java.util.ArrayList<>();

  static JComponent loansTab(AppContext ctx, Item item, Runnable reload) {
    JPanel p = new JPanel(new MigLayout("insets 8, wrap 1", "[grow,fill]", "[grow,fill]"));
    DefaultListModel<String> m = new DefaultListModel<>();
    p.add(new JScrollPane(new dev.homelabinv.desktop.components.HList<>(m)), "grow");
    Background.run(
        () -> new LoanService(ctx.db()).forItem(item.id()),
        list -> {
          if (list.isEmpty()) {
            m.addElement("Never lent out.");
          }
          for (Loan l : list) {
            m.addElement(
                l.borrowerName()
                    + (l.borrowerContact() == null ? "" : " (" + l.borrowerContact() + ")")
                    + " · "
                    + l.loanedOn()
                    + (l.open()
                        ? (l.dueOn() == null ? " · open" : " · due " + l.dueOn())
                        : " → " + l.returnedOn())
                    + (l.conditionIn() == null ? "" : " · back " + l.conditionIn()));
          }
        },
        e -> ErrorDialog.show(p, e));
    return p;
  }

  /** Audits of a location, newest first; an open one can be reopened (SPEC 7.5 step 6–7). */
  static JComponent auditsSection(
      AppContext ctx, dev.homelabinv.core.domain.Location location, Runnable reload) {
    JPanel p = new JPanel(new MigLayout("insets 0, wrap 1, hidemode 3", "[grow,fill]"));
    p.setName("auditsSection");
    p.setVisible(false);
    Background.run(
        () -> new dev.homelabinv.core.scan.AuditService(ctx.db()).forLocation(location.id()),
        list -> {
          if (list.isEmpty()) {
            return;
          }
          p.setVisible(true);
          p.add(new JLabel("<html><b>Audits</b></html>"));
          java.time.format.DateTimeFormatter fmt =
              java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                  .withZone(dev.homelabinv.desktop.ui.DisplayZone.zone());
          for (dev.homelabinv.core.scan.AuditService.Session s :
              list.subList(0, Math.min(5, list.size()))) {
            String text =
                fmt.format(s.startedAt())
                    + " · "
                    + dev.homelabinv.core.i18n.Labels.of("audit_status", s.status())
                    + (s.startedBy() == null ? "" : " · " + s.startedBy());
            if (s.open()) {
              javax.swing.JButton b = new javax.swing.JButton("Reopen audit started " + text);
              b.addActionListener(
                  e -> {
                    if (SwingUtilities.getWindowAncestor(p) instanceof MainFrame f) {
                      dev.homelabinv.desktop.scan.AuditDialog.reopen(f, s);
                    }
                  });
              p.add(b, "growx 0");
            } else {
              p.add(new JLabel(text));
            }
          }
          p.revalidate();
        },
        e -> {});
    return p;
  }

  /** Warranty chip, purchase lines and total cost of ownership (SPEC 8.1, 8.2). */
  static JComponent warrantySection(AppContext ctx, Item item, Runnable reload) {
    JPanel p = new JPanel(new MigLayout("insets 0, wrap 1", "[grow,fill]"));
    p.setName("warrantySection");
    JLabel chip = new JLabel(" ");
    chip.setName("warrantyChip");
    chip.setOpaque(true);
    DefaultListModel<String> m = new DefaultListModel<>();
    JLabel tco = new JLabel(" ");
    tco.setName("tco");
    p.add(new JLabel("<html><b>Purchase & warranty</b></html>"));
    p.add(chip, "growx 0");
    p.add(new dev.homelabinv.desktop.components.HList<>(m));
    p.add(tco);
    dev.homelabinv.core.service.PurchaseService ps =
        new dev.homelabinv.core.service.PurchaseService(ctx.db());
    Background.run(
        () ->
            new Object[] {ps.chip(item.id()), ps.linesForItem(item.id()), ps.totalCost(item.id())},
        r -> {
          var c = (dev.homelabinv.core.service.PurchaseService.Chip) r[0];
          @SuppressWarnings("unchecked")
          List<dev.homelabinv.core.service.PurchaseService.Line> lines =
              (List<dev.homelabinv.core.service.PurchaseService.Line>) r[1];
          chip.setText(" " + c.text() + " ");
          chip.setBackground(
              switch (c.kind()) {
                case "green" -> new java.awt.Color(0xbbf7d0);
                case "amber" -> new java.awt.Color(0xfde68a);
                case "gray" -> new java.awt.Color(0xe5e7eb);
                default -> p.getBackground();
              });
          if (lines.isEmpty()) {
            m.addElement("Not on any purchase.");
          }
          for (var l : lines) {
            m.addElement(
                "Bought for "
                    + l.unitPrice().stripTrailingZeros().toPlainString()
                    + (l.warrantyEnd() == null
                        ? ""
                        : " · " + l.warrantyType() + " warranty to " + l.warrantyEnd())
                    + " · "
                    + l.condition());
          }
          java.math.BigDecimal t = (java.math.BigDecimal) r[2];
          tco.setText("Total cost of ownership: " + t.stripTrailingZeros().toPlainString());
        },
        e -> ErrorDialog.show(p, e));
    return p;
  }

  /** Item Maintenance tab: plans on this item and its category, the log, and Log done. */
  static JComponent maintenanceTab(AppContext ctx, Item item, Runnable reload) {
    JPanel p =
        new JPanel(
            new MigLayout("insets 8, wrap 1", "[grow,fill]", "[][grow 30,fill][][grow 70,fill][]"));
    p.setName("maintenanceTab");
    DefaultListModel<dev.homelabinv.core.service.MaintenanceService.Plan> plans =
        new DefaultListModel<>();
    JList<dev.homelabinv.core.service.MaintenanceService.Plan> pl =
        new dev.homelabinv.desktop.components.HList<>(plans);
    pl.setCellRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            if (v instanceof dev.homelabinv.core.service.MaintenanceService.Plan x) {
              setText(
                  x.title()
                      + " · every "
                      + x.intervalDays()
                      + " d"
                      + (x.itemId() == null ? " (category)" : " · next " + x.nextDue())
                      + (x.active() ? "" : " · off"));
            }
            return this;
          }
        });
    DefaultListModel<String> logs = new DefaultListModel<>();
    p.add(new JLabel("Plans"));
    p.add(new JScrollPane(pl));
    p.add(new JLabel("Log"));
    p.add(new JScrollPane(new dev.homelabinv.desktop.components.HList<>(logs)));
    javax.swing.JButton done = new javax.swing.JButton("Log done…");
    done.setEnabled(ctx.can(Action.EDIT_MAINTENANCE));
    done.addActionListener(
        e -> {
          var sel = pl.getSelectedValue();
          if (dev.homelabinv.desktop.dialogs.MaintenanceDialogs.logDone(
              SwingUtilities.getWindowAncestor(p),
              ctx,
              item.id(),
              sel == null ? null : sel.id(),
              sel == null ? null : sel.title())) {
            reload.run();
          }
        });
    p.add(done, "growx 0");
    dev.homelabinv.core.service.MaintenanceService ms =
        new dev.homelabinv.core.service.MaintenanceService(ctx.db());
    Background.run(
        () -> new Object[] {ms.plansFor(item.id()), ms.logs(item.id())},
        r -> {
          @SuppressWarnings("unchecked")
          List<dev.homelabinv.core.service.MaintenanceService.Plan> ps =
              (List<dev.homelabinv.core.service.MaintenanceService.Plan>) r[0];
          @SuppressWarnings("unchecked")
          List<dev.homelabinv.core.service.MaintenanceService.Log> ls =
              (List<dev.homelabinv.core.service.MaintenanceService.Log>) r[1];
          ps.forEach(plans::addElement);
          if (ls.isEmpty()) {
            logs.addElement("Nothing logged yet.");
          }
          for (var l : ls) {
            logs.addElement(
                l.performedOn()
                    + " · "
                    + l.action()
                    + " · "
                    + l.summary()
                    + (l.cost() == null
                        ? ""
                        : " · "
                            + l.cost().stripTrailingZeros().toPlainString()
                            + " "
                            + l.currency()));
          }
        },
        e -> ErrorDialog.show(p, e));
    return p;
  }

  /** Pinned notes at the top of the Overview tab (SPEC 9.1). */
  static void pinnedNotes(AppContext ctx, Item item, JPanel overview, Runnable reload) {
    JPanel box = new JPanel(new MigLayout("insets 0, wrap 1, hidemode 3", "[grow,fill]"));
    box.setVisible(false);
    overview.add(box, "span, growx");
    Background.run(
        () -> {
          var ns = new dev.homelabinv.core.service.NoteService(ctx.db());
          var pinned = ns.forItem(item.id()).stream().filter(n -> n.pinned()).toList();
          return java.util.Map.entry(
              pinned, ns.mentionsFor(pinned.stream().map(n -> n.id()).toList()));
        },
        loaded -> {
          var notes = loaded.getKey();
          for (var n : notes) {
            dev.homelabinv.desktop.components.MarkdownView v =
                new dev.homelabinv.desktop.components.MarkdownView(ItemTabs.opener(box, ctx));
            v.setMarkdown(
                n.body(),
                loaded
                    .getValue()
                    .getOrDefault(
                        n.id(), dev.homelabinv.core.service.NoteService.StoredMentions.EMPTY));
            v.setBorder(
                javax.swing.BorderFactory.createTitledBorder(
                    "Pinned "
                        + dev.homelabinv.core.i18n.Labels.of("note_kind", n.kind())
                            .toLowerCase(java.util.Locale.ROOT)));
            box.add(v);
          }
          box.setVisible(!notes.isEmpty());
          box.revalidate();
        },
        e -> {});
  }

  /** SPEC-MENUS 6.3 in the rack view: Cut or Copy one item ("HL-000123\tDell R730 #2"). */
  static void clip(Item it, boolean cut) {
    java.awt.Toolkit.getDefaultToolkit()
        .getSystemClipboard()
        .setContents(
            new dev.homelabinv.desktop.transfer.ItemSelection(
                new dev.homelabinv.desktop.transfer.TextAndHtml(
                    it.assetTag() + "\t" + it.name(), null),
                List.of(it.id())),
            null);
    dev.homelabinv.desktop.transfer.ItemClipboard.set(List.of(it.id()), cut);
  }

  /** RackPanel on a rack's location screen (SPEC 4.3): drag, place, export PNG, unracked list. */
  /** "Highlight matching" stays on while the app runs, from rack to rack (FILTERS 7.2). */
  static volatile boolean rackHighlight;

  /** The Items filter the rack highlights; tests replace it. */
  static java.util.function.Function<java.awt.Component, dev.homelabinv.core.filter.FilterSpec>
      itemsFilter =
          c ->
              SwingUtilities.getWindowAncestor(c) instanceof MainFrame f
                  ? f.itemsScreen().spec()
                  : dev.homelabinv.core.filter.FilterSpec.empty("items");

  /**
   * Updates the rack's highlight from the toggle: on → the occupants matching the current Items
   * filter (counted off the EDT), "3 of 12 match the Items filter"; off → normal drawing.
   */
  static void highlightMatching(
      AppContext ctx, JComponent owner, dev.homelabinv.desktop.components.RackPanel rp) {
    javax.swing.JCheckBox hl = (javax.swing.JCheckBox) rp.getClientProperty("highlightToggle");
    JLabel count = (JLabel) rp.getClientProperty("highlightCount");
    if (hl == null || count == null) {
      return;
    }
    if (!hl.isSelected()) {
      rp.setHighlight(null);
      count.setText(" ");
      return;
    }
    dev.homelabinv.core.filter.FilterSpec spec = itemsFilter.apply(owner);
    if (spec == null || spec.isEmpty()) {
      rp.setHighlight(null);
      count.setText("The Items list has no filter.");
      return;
    }
    List<Item> occ = rp.occupants();
    List<java.util.UUID> ids = occ.stream().map(Item::id).toList();
    Background.run(
        () -> new dev.homelabinv.core.search.SearchService(ctx.db()).matching(spec, ids),
        m -> {
          if (!hl.isSelected()) {
            return;
          }
          rp.setHighlight(m);
          count.setText(m.size() + " of " + occ.size() + " match the Items filter");
        },
        e -> ErrorDialog.show(owner, e));
  }

  static JComponent rackSection(
      AppContext ctx, dev.homelabinv.core.domain.Location l, Runnable reload) {
    JPanel p = new JPanel(new MigLayout("insets 0, wrap 1, hidemode 3", "[grow,fill]"));
    if (!l.isRack()) {
      p.setVisible(false);
      return p;
    }
    dev.homelabinv.core.service.ItemService is =
        new dev.homelabinv.core.service.ItemService(ctx.db());
    dev.homelabinv.desktop.components.RackPanel rp =
        new dev.homelabinv.desktop.components.RackPanel(ctx.can(Action.EDIT_ITEMS));
    DefaultListModel<String> unracked = new DefaultListModel<>();
    JLabel unrackedLabel = new JLabel("Unracked in this rack");
    JList<String> ul = new dev.homelabinv.desktop.components.HList<>(unracked);
    Runnable load =
        () ->
            Background.run(
                () -> {
                  List<Item> occ = is.rackOccupants(l.id());
                  List<Item> all = is.inLocation(l.id(), false);
                  int childWatts = 0;
                  for (Item i : all) {
                    if (i.parentId() != null && i.powerDrawW() != null) {
                      childWatts += i.powerDrawW();
                    }
                  }
                  return new Object[] {
                    occ, dev.homelabinv.desktop.components.RackPanel.unracked(all), childWatts
                  };
                },
                r -> {
                  @SuppressWarnings("unchecked")
                  List<Item> occ = (List<Item>) r[0];
                  @SuppressWarnings("unchecked")
                  List<Item> un = (List<Item>) r[1];
                  rp.set(l, occ);
                  rp.extraWatts((Integer) r[2]);
                  highlightMatching(ctx, p, rp);
                  unracked.clear();
                  un.forEach(i -> unracked.addElement(i.assetTag() + "  " + i.name()));
                  unrackedLabel.setVisible(!un.isEmpty());
                  ul.setVisible(!un.isEmpty());
                },
                e -> ErrorDialog.show(p, e));
    java.util.function.Consumer<Item> open =
        i -> {
          if (SwingUtilities.getWindowAncestor(p) instanceof MainFrame f) {
            f.openItem(i);
          }
        };
    rp.onOpen(open);
    rp.onDrop(
        d ->
            Background.run(
                () ->
                    is.setRackPosition(
                        ctx.actor(),
                        d.item().id(),
                        new dev.homelabinv.core.service.ItemService.RackPos(
                            d.newStart(), d.item().rackUHeight(), d.item().rackFace())),
                i -> reload.run(),
                e -> {
                  ErrorDialog.show(p, e);
                  load.run();
                }));
    java.awt.Window[] win = {null};
    java.util.function.Supplier<java.awt.Window> w =
        () -> win[0] != null ? win[0] : SwingUtilities.getWindowAncestor(p);
    // FIXES F-14: the placing panel docked on the right, opened by a click on an empty U
    dev.homelabinv.desktop.dialogs.RackPlacingPanel[] placing = {null};
    JPanel body = new JPanel(new MigLayout("insets 0, hidemode 3", "[][grow,fill]", "[grow,fill]"));
    Runnable closePlacing =
        () -> {
          if (placing[0] != null) {
            placing[0].setVisible(false);
            rp.mark(-1, null);
            body.revalidate();
          }
        };
    java.util.function.BiConsumer<Integer, dev.homelabinv.core.domain.RackFace> openPlacing =
        (u, face) -> {
          if (!ctx.can(Action.EDIT_ITEMS)) {
            return;
          }
          if (placing[0] == null) {
            placing[0] =
                new dev.homelabinv.desktop.dialogs.RackPlacingPanel(
                    ctx,
                    rp,
                    () -> {
                      load.run();
                      if (SwingUtilities.getWindowAncestor(p) instanceof MainFrame f) {
                        f.reloadLocations();
                      }
                    },
                    closePlacing);
            body.add(placing[0], "w 300!, growy");
          }
          placing[0].setVisible(true);
          placing[0].target(u, face);
          body.revalidate();
        };
    rp.onEmptyClick(openPlacing::accept);
    // SPEC-MENUS 7.5: an item
    rp.onMenu(
        (it, e) -> {
          javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
          m.setName("rackItemPopup");
          java.util.function.BiFunction<String, Runnable, javax.swing.JMenuItem> add =
              (text, r) -> {
                javax.swing.JMenuItem mi = new javax.swing.JMenuItem(text);
                mi.addActionListener(a -> r.run());
                m.add(mi);
                return mi;
              };
          boolean edit = ctx.can(Action.EDIT_ITEMS);
          add.apply("Open", () -> open.accept(it));
          add.apply(
                  "Move…",
                  () ->
                      dev.homelabinv.desktop.dialogs.MoveDialog.open(
                          w.get(), ctx, List.of(it), load))
              .setEnabled(edit);
          add.apply("Change Status…", () -> StatusDialog.open(w.get(), ctx, List.of(it), load))
              .setEnabled(ctx.can(Action.CHANGE_STATUS));
          add.apply(
                  "Remove from Rack",
                  () ->
                      Background.run(
                          () -> is.setRackPosition(ctx.actor(), it.id(), null),
                          x -> {
                            dev.homelabinv.desktop.actions.ItemUndo.moved(
                                ctx,
                                "Remove from Rack",
                                List.of(it),
                                () -> is.setRackPosition(ctx.actor(), it.id(), null));
                            load.run();
                          },
                          ex -> ErrorDialog.show(p, ex)))
              .setEnabled(edit);
          m.addSeparator();
          // FIXES F-15: depth
          for (dev.homelabinv.core.domain.RackFace f :
              dev.homelabinv.core.domain.RackFace.values()) {
            String label =
                switch (f) {
                  case FRONT -> "Mount at Front";
                  case REAR -> "Mount at Rear";
                  case BOTH -> "Full Depth";
                };
            javax.swing.JMenuItem mi =
                add.apply(
                    label,
                    () ->
                        Background.run(
                            () ->
                                is.setRackPosition(
                                    ctx.actor(),
                                    it.id(),
                                    new dev.homelabinv.core.service.ItemService.RackPos(
                                        it.rackUStart(), it.rackUHeight(), f)),
                            x -> {
                              dev.homelabinv.desktop.actions.ItemUndo.moved(
                                  ctx,
                                  label,
                                  List.of(it),
                                  () ->
                                      is.setRackPosition(
                                          ctx.actor(),
                                          it.id(),
                                          new dev.homelabinv.core.service.ItemService.RackPos(
                                              it.rackUStart(), it.rackUHeight(), f)));
                              load.run();
                            },
                            ex -> ErrorDialog.show(p, ex)));
            mi.setEnabled(edit && it.rackFace() != f);
          }
          m.addSeparator();
          add.apply("Cut", () -> clip(it, true)).setEnabled(edit);
          add.apply("Copy", () -> clip(it, false));
          add.apply(
              "Print Label…",
              () -> dev.homelabinv.desktop.dialogs.PrintDialog.forItems(w.get(), ctx, List.of(it)));
          m.show(rp, e.getX(), e.getY());
        });
    // SPEC-MENUS 7.5: an empty U
    rp.onEmptyMenu(
        (u, face, e) -> {
          javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
          m.setName("rackEmptyPopup");
          boolean edit = ctx.can(Action.EDIT_ITEMS);
          javax.swing.JMenuItem place = new javax.swing.JMenuItem("Place Item Here…");
          place.setEnabled(edit);
          place.addActionListener(a -> openPlacing.accept(u, face));
          javax.swing.JMenuItem neu = new javax.swing.JMenuItem("New Item Here…");
          neu.setEnabled(edit);
          neu.addActionListener(
              a ->
                  dev.homelabinv.desktop.dialogs.ItemFormDialog.openInRack(
                      w.get(), ctx, l, u, 1, face, i -> reload.run()));
          javax.swing.JMenuItem paste = new javax.swing.JMenuItem("Paste");
          List<java.util.UUID> cut = dev.homelabinv.desktop.transfer.ItemClipboard.ids();
          paste.setEnabled(edit && !cut.isEmpty());
          paste.addActionListener(
              a ->
                  Background.run(
                      () -> {
                        List<Item> before = new java.util.ArrayList<>();
                        int next = u;
                        for (java.util.UUID id : cut) {
                          Item it = is.get(id);
                          before.add(it);
                          int h = dev.homelabinv.desktop.dialogs.PlaceItemDialog.height(it);
                          is.move(
                              ctx.actor(),
                              List.of(id),
                              l.id(),
                              new dev.homelabinv.core.service.ItemService.RackPos(next, h, face));
                          next += h;
                        }
                        return before;
                      },
                      before -> {
                        dev.homelabinv.desktop.actions.ItemUndo.moved(
                            ctx, "Paste", before, () -> {});
                        dev.homelabinv.desktop.transfer.ItemClipboard.clear();
                        reload.run();
                      },
                      ex -> {
                        ErrorDialog.show(p, ex);
                        load.run();
                      }));
          m.add(place);
          m.add(neu);
          m.addSeparator();
          m.add(paste);
          m.show(rp, e.getX(), e.getY());
        });
    javax.swing.JButton png = new javax.swing.JButton("Export PNG…");
    png.setName("rackExportPng");
    Runnable exportPng =
        () -> {
          javax.swing.JFileChooser fc = new javax.swing.JFileChooser();
          fc.setSelectedFile(new java.io.File(l.code() + ".png"));
          if (fc.showSaveDialog(p) == javax.swing.JFileChooser.APPROVE_OPTION) {
            try {
              javax.imageio.ImageIO.write(rp.toImage(), "png", fc.getSelectedFile());
            } catch (java.io.IOException ex) {
              ErrorDialog.show(p, ex);
            }
          }
        };
    png.addActionListener(e -> exportPng.run());
    // SPEC-MENUS 7.5: the rack frame
    rp.onFrameMenu(
        e -> {
          javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
          m.setName("rackFramePopup");
          javax.swing.JMenuItem pl = new javax.swing.JMenuItem("Print Location Label…");
          pl.setEnabled(ctx.can(Action.PRINT_LABELS));
          pl.addActionListener(
              a -> dev.homelabinv.desktop.dialogs.PrintDialog.forLocation(w.get(), ctx, l));
          javax.swing.JMenuItem ex = new javax.swing.JMenuItem("Export PNG…");
          ex.addActionListener(a -> exportPng.run());
          javax.swing.JMenuItem au = new javax.swing.JMenuItem("Start Audit Here…");
          au.setEnabled(ctx.can(Action.RUN_AUDITS));
          au.addActionListener(
              a -> {
                if (SwingUtilities.getWindowAncestor(p) instanceof MainFrame f) {
                  dev.homelabinv.desktop.scan.AuditDialog.start(f, l);
                }
              });
          m.add(pl);
          m.add(ex);
          m.add(au);
          m.show(rp, e.getX(), e.getY());
        });
    // FIXES F-15: Copy Front to Rear… / Copy Rear to Front…
    javax.swing.JButton f2r = new javax.swing.JButton("Copy Front to Rear…");
    f2r.setName("copyFrontToRear");
    javax.swing.JButton r2f = new javax.swing.JButton("Copy Rear to Front…");
    r2f.setName("copyRearToFront");
    f2r.setEnabled(ctx.can(Action.EDIT_ITEMS));
    r2f.setEnabled(ctx.can(Action.EDIT_ITEMS));
    f2r.addActionListener(
        e ->
            dev.homelabinv.desktop.dialogs.CopySideDialog.open(
                w.get(),
                ctx,
                l,
                rp.occupants(),
                dev.homelabinv.core.domain.RackFace.FRONT,
                reload));
    r2f.addActionListener(
        e ->
            dev.homelabinv.desktop.dialogs.CopySideDialog.open(
                w.get(), ctx, l, rp.occupants(), dev.homelabinv.core.domain.RackFace.REAR, reload));
    JPanel bar = new JPanel(new MigLayout("insets 0"));
    bar.add(f2r);
    bar.add(r2f);
    bar.add(png);
    // FILTERS 7.2: items matching the Items filter highlighted, the others dimmed
    javax.swing.JCheckBox hl = new javax.swing.JCheckBox("Highlight matching", rackHighlight);
    hl.setName("rackHighlight");
    hl.setToolTipText("Highlight the items that match the Items list's filter; dim the others.");
    JLabel hlCount = new JLabel(" ");
    hlCount.setName("rackHighlightCount");
    rp.putClientProperty("highlightToggle", hl);
    rp.putClientProperty("highlightCount", hlCount);
    hl.addActionListener(
        e -> {
          rackHighlight = hl.isSelected();
          highlightMatching(ctx, p, rp);
        });
    bar.add(hl, "gapleft 12");
    bar.add(hlCount);
    javax.swing.JScrollPane rs = new javax.swing.JScrollPane(rp);
    rs.setBorder(null);
    rs.getVerticalScrollBar().setUnitIncrement(16);
    body.add(
        rs,
        "growx 0, w "
            + (rp.getPreferredSize().width + 20)
            + "!, h 160:"
            + (rp.getPreferredSize().height + 4)
            + ":"
            + Math.min(rp.getPreferredSize().height + 4, 460));
    p.add(bar, "growx 0");
    p.add(body);
    p.add(unrackedLabel);
    p.add(ul);
    load.run();
    return p;
  }
}
