package dev.homelabinv.desktop.views;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.scan.AuditService;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Component;
import java.util.List;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import net.miginfocom.swing.MigLayout;

/**
 * A filter used elsewhere (FILTERS 7.2): Print → Labels For…, New Audit from Filter…. Each asks
 * which items (the current Items filter or a saved view) and shows how many before going on.
 */
public final class FilterUses {
  private FilterUses() {}

  /** "Print 23 Labels…" for a count; while counting just "Print Labels…". */
  static String printText(int n) {
    return n < 0 ? "Print Labels…" : "Print " + n + (n == 1 ? " Label…" : " Labels…");
  }

  /** File → Print Labels For…: the current Items filter or a view, then the print dialog. */
  public static void printLabelsFor(MainFrame f) {
    FilterPick.open(
        f,
        f.ctx(),
        "Print Labels For…",
        f.itemsScreen().spec(),
        f.itemsScreen().filterLabel(),
        FilterUses::printText,
        null,
        c -> printAll(f, f.ctx(), c.spec()));
  }

  /**
   * Prints every item of a filter in one job (LABEL-REASSIGN 2.3 "Print labels for all", FILTERS
   * 7.2), in asset-tag order. Nothing to print: says so.
   */
  public static void printAll(Component owner, AppContext ctx, FilterSpec spec) {
    Background.run(
        () ->
            new SearchService(ctx.db())
                .all(spec, Sort.parse("asset_tag")).stream().map(ItemRow::item).toList(),
        (List<Item> list) -> {
          if (list.isEmpty()) {
            JOptionPane.showMessageDialog(owner, "Nothing to print in this list.");
            return;
          }
          dev.homelabinv.desktop.dialogs.PrintDialog.forItems(
              owner instanceof java.awt.Window w ? w : SwingUtilities.getWindowAncestor(owner),
              ctx,
              list);
        },
        e -> ErrorDialog.show(owner, e));
  }

  /** "Start Audit of 23 Items" for a count. */
  static String auditText(int n) {
    return n < 0 ? "Start Audit" : "Start Audit of " + n + (n == 1 ? " Item" : " Items");
  }

  /**
   * Scan → New Audit from Filter…: the expected items are the filter's result (a snapshot), not a
   * location's contents. The audit is named after the view or "Items filter"; it has no location,
   * so misplaced items are only reported.
   */
  public static void auditFromFilter(MainFrame f) {
    AppContext ctx = f.ctx();
    // an open filter audit has no location to be reopened from: offer it here first
    Background.run(
        () ->
            new AuditService(ctx.db())
                .openFor(ctx.actor()).stream().filter(AuditService.Session::fromFilter).toList(),
        open -> {
          if (open.isEmpty()) {
            newAuditFromFilter(f);
            return;
          }
          javax.swing.JComboBox<AuditService.Session> box =
              new javax.swing.JComboBox<>(open.toArray(new AuditService.Session[0]));
          box.setName("openFilterAudits");
          box.setRenderer(
              new javax.swing.DefaultListCellRenderer() {
                private static final long serialVersionUID = 1L;

                @Override
                public Component getListCellRendererComponent(
                    javax.swing.JList<?> l, Object v, int i, boolean s, boolean fo) {
                  super.getListCellRendererComponent(l, v, i, s, fo);
                  if (v instanceof AuditService.Session se) {
                    setText(
                        se.title()
                            + " · started "
                            + java.time.LocalDate.ofInstant(
                                se.startedAt(), dev.homelabinv.desktop.ui.DisplayZone.zone()));
                  }
                  return this;
                }
              });
          JPanel p = new JPanel(new MigLayout("insets 0, wrap 1", "[grow,fill]"));
          p.add(new JLabel("You have an open audit from a filter:"));
          p.add(box);
          Object[] opts = {"Reopen", "New Audit…", "Cancel"};
          int c =
              JOptionPane.showOptionDialog(
                  f,
                  p,
                  "New Audit from Filter",
                  JOptionPane.DEFAULT_OPTION,
                  JOptionPane.QUESTION_MESSAGE,
                  null,
                  opts,
                  opts[0]);
          if (c == 0 && box.getSelectedItem() instanceof AuditService.Session se) {
            dev.homelabinv.desktop.scan.AuditDialog.reopen(f, se);
          } else if (c == 1) {
            newAuditFromFilter(f);
          }
        },
        e -> ErrorDialog.show(f, e));
  }

  /** The "which items?" dialog, then the audit window. */
  static void newAuditFromFilter(MainFrame f) {
    AppContext ctx = f.ctx();
    JTextField name = new JTextField(f.itemsScreen().filterLabel(), 24);
    name.setName("auditName");
    JPanel extra = new JPanel(new MigLayout("insets 0", "[][grow,fill]"));
    extra.add(new JLabel("Audit name:"));
    extra.add(name);
    FilterPick.create(
            f,
            ctx,
            "New Audit from Filter",
            f.itemsScreen().spec(),
            f.itemsScreen().filterLabel(),
            FilterUses::auditText,
            extra)
        .onViewPicked(v -> name.setText(v.name()))
        .showFor(
            c ->
                Background.run(
                    () ->
                        new AuditService(ctx.db())
                            .startFromFilter(
                                ctx.actor(),
                                name.getText().isBlank() ? c.label() : name.getText(),
                                c.spec(),
                                null),
                    s -> dev.homelabinv.desktop.scan.AuditDialog.reopen(f, s),
                    e -> ErrorDialog.show(f, e)));
  }
}
