package dev.homelabinv.desktop.views;

import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.filter.ViewService.Kind;
import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.filter.FilterHost;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * The Views ▾ popup of a filter bar (FILTERS.md 5.1): All items; My, Shared and Built-in views with
 * live counts ("…" while counting); a search box when there are more than 10; New View… and Manage
 * Views…; and Save / Save as New… / Revert when the open view was changed.
 */
final class ViewsMenu {
  private ViewsMenu() {}

  /** The menu built last (tests). */
  static volatile JPopupMenu last;

  record Loaded(List<View> views, FilterSpec openSpec) {}

  static void show(AppContext ctx, FilterHost host, Component anchor) {
    View open = host.openView();
    Background.run(
        () -> {
          ViewService vs = new ViewService(ctx.db());
          return new Loaded(
              vs.list(ctx.actor(), host.screen()), open == null ? null : vs.spec(open));
        },
        l -> {
          JPopupMenu m = build(ctx, host, anchor, l);
          last = m;
          m.show(anchor, 0, anchor.getHeight());
        },
        e -> ErrorDialog.show(anchor, e));
  }

  static JPopupMenu build(AppContext ctx, FilterHost host, Component anchor, Loaded l) {
    JPopupMenu m = new JPopupMenu();
    m.setName("viewsMenu");
    List<JMenuItem> viewItems = new ArrayList<>();
    if (l.views().size() > 10) {
      JTextField search = Ui.named(new JTextField(18), "viewsSearch");
      search.putClientProperty("JTextField.placeholderText", "Find a view…");
      search
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent e) {
                  filter(m, viewItems, search.getText());
                }

                @Override
                public void removeUpdate(DocumentEvent e) {
                  filter(m, viewItems, search.getText());
                }

                @Override
                public void changedUpdate(DocumentEvent e) {
                  filter(m, viewItems, search.getText());
                }
              });
      m.add(search);
      m.addSeparator();
    }
    JMenuItem all =
        Ui.named(
            new JMenuItem(
                dev.homelabinv.core.filter.Screens.list(host.screen())
                    .map(x -> "All " + x.noun())
                    .orElse("All items")),
            "viewsAll");
    all.addActionListener(e -> host.openView(null));
    m.add(all);
    ViewCounts counts = ViewCounts.shared(ctx);
    List<View> shown = new ArrayList<>();
    java.util.Map<java.util.UUID, JMenuItem> byId = new java.util.HashMap<>();
    for (Kind k : Kind.values()) {
      List<View> of = l.views().stream().filter(v -> v.kind() == k).toList();
      if (of.isEmpty()) {
        continue;
      }
      m.addSeparator();
      JMenuItem head =
          new JMenuItem(
              switch (k) {
                case MINE -> "My views";
                case SHARED -> "Shared views";
                case BUILTIN -> "Built-in views";
              });
      head.setEnabled(false);
      m.add(head);
      for (View v : of) {
        JMenuItem it =
            Ui.named(new JMenuItem(label(v, counts.get(v.id()))), "viewItem." + v.name());
        it.putClientProperty("view.name", v.name());
        if (v.colour() != null && ViewsUi.colour(v.colour()) != null) {
          it.setIcon(new SaveViewDialog.Dot(ViewsUi.colour(v.colour())));
        }
        it.addActionListener(e -> host.openView(v));
        m.add(it);
        viewItems.add(it);
        shown.add(v);
        byId.put(v.id(), it);
      }
    }
    // slow counts ("…", 8.6) are not counted again by themselves: this button asks for them and
    // keeps the menu open (a button in a popup doesn't close it, unlike a menu item)
    javax.swing.JButton refresh =
        Ui.named(new javax.swing.JButton("↻ Refresh Slow Counts"), "viewsRefreshCounts");
    refresh.setToolTipText("Count the views marked … again (they took over half a second)");
    refresh.setVisible(false);
    java.util.function.BiConsumer<View, ViewCounts.Count> shownCount =
        (v, c) -> {
          byId.get(v.id()).setText(label(v, c));
          refresh.setVisible(
              shown.stream().anyMatch(x -> counts.slow(x.id()) && !asked(counts, x)));
          if (m.isVisible()) {
            m.pack();
          }
        };
    refresh.addActionListener(
        e -> {
          List<View> slow = shown.stream().filter(x -> counts.slow(x.id())).toList();
          slow.forEach(x -> byId.get(x.id()).setText(label(x, null)));
          counts.refresh(slow, true, shownCount);
        });
    counts.refresh(shown, false, shownCount);
    refresh.setVisible(shown.stream().anyMatch(x -> counts.slow(x.id()) && !asked(counts, x)));
    m.add(refresh);
    m.addSeparator();
    JMenuItem newView = Ui.named(new JMenuItem("New View…"), "viewsNew");
    newView.addActionListener(e -> ViewsUi.save(ctx, host, anchor, true));
    m.add(newView);
    JMenuItem manage = Ui.named(new JMenuItem("Manage Views…"), "viewsManage");
    manage.addActionListener(e -> ViewsUi.manage(ctx, anchor));
    m.add(manage);
    View open = host.openView();
    if (open != null && ViewsUi.modified(host, l.openSpec())) {
      m.addSeparator();
      JMenuItem mod = Ui.named(new JMenuItem("● " + open.name() + " – Modified"), "viewsModified");
      mod.setEnabled(false);
      m.add(mod);
      if (open.editableBy(ctx.actor())) {
        JMenuItem save = Ui.named(new JMenuItem("Save"), "viewsSave");
        save.addActionListener(e -> ViewsUi.save(ctx, host, anchor, false));
        m.add(save);
      }
      JMenuItem saveNew = Ui.named(new JMenuItem("Save as New…"), "viewsSaveNew");
      saveNew.addActionListener(e -> ViewsUi.save(ctx, host, anchor, true));
      m.add(saveNew);
      JMenuItem revert = Ui.named(new JMenuItem("Revert"), "viewsRevert");
      revert.addActionListener(e -> ViewsUi.revert(host));
      m.add(revert);
    }
    return m;
  }

  private static boolean asked(ViewCounts counts, View v) {
    ViewCounts.Count c = counts.get(v.id());
    return c != null && c.asked();
  }

  /** "Overdue (3)", "Overdue (…)" while counting; no count for screens that can't count. */
  static String label(View v, ViewCounts.Count c) {
    if (!ViewCounts.countable(v)) {
      return v.name();
    }
    return v.name() + "  (" + (c == null ? "…" : c.text()) + ")";
  }

  private static void filter(JPopupMenu m, List<JMenuItem> items, String text) {
    String t = text.trim().toLowerCase(Locale.ROOT);
    for (JMenuItem it : items) {
      String n = String.valueOf(it.getClientProperty("view.name")).toLowerCase(Locale.ROOT);
      it.setVisible(t.isEmpty() || n.contains(t));
    }
    m.pack();
  }
}
