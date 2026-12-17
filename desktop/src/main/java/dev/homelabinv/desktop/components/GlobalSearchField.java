package dev.homelabinv.desktop.components;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.search.GlobalSearch;
import dev.homelabinv.core.search.GlobalSearch.NoteHit;
import dev.homelabinv.core.search.GlobalSearch.Results;
import dev.homelabinv.desktop.util.Background;
import java.awt.Component;
import java.awt.Point;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.Consumer;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

/**
 * Toolbar search (SPEC 10.1): results in a popup 200 ms after the last key, on a background thread;
 * a newer search cancels the older one. Grouped items / locations / notes, then "Show all in
 * Items". Arrow keys move, Enter opens, Esc closes.
 */
public final class GlobalSearchField extends JTextField {
  /** One popup row. */
  sealed interface Hit
      permits ItemHit, FormerRow, LabelRow, LocationHit, NoteRow, Header, ShowAll {}

  /** PENDING-LABELS 4.3: a label that isn't an item yet, in its own group below the items. */
  record LabelRow(GlobalSearch.LabelHit label) implements Hit {}

  record ItemHit(Item item) implements Hit {}

  /** LABEL-REASSIGN 6.5: "Formerly on Mouse A (until 2026-12-09)" under the current owner. */
  record FormerRow(GlobalSearch.Former former) implements Hit {}

  record LocationHit(Location location) implements Hit {}

  record NoteRow(NoteHit note) implements Hit {}

  record Header(String text) implements Hit {}

  record ShowAll(String query, int total) implements Hit {}

  private final GlobalSearch search;
  private final DefaultListModel<Hit> model = new DefaultListModel<>();
  private final JList<Hit> list = new dev.homelabinv.desktop.components.HList<>(model);
  private JWindow popup;
  private final Timer timer;
  private SwingWorker<Results, Void> running;
  private Consumer<Item> openItem = i -> {};
  private Consumer<Location> openLocation = l -> {};
  private Consumer<String> showAll = q -> {};

  public GlobalSearchField(GlobalSearch search) {
    super(22);
    this.search = search;
    setName("globalSearch");
    putClientProperty(
        "JTextField.placeholderText",
        dev.homelabinv.desktop.actions.Shortcuts.tip("Search", "edit.find"));
    setToolTipText(
        "Search tags, names, serials, hostnames, IPs, MACs, notes, locations ("
            + dev.homelabinv.desktop.actions.Shortcuts.text("edit.find")
            + " or /)");
    timer = new Timer(200, e -> run());
    timer.setRepeats(false);
    getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                timer.restart();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                timer.restart();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                timer.restart();
              }
            });
    list.setName("globalSearchResults");
    list.setCellRenderer(new Renderer());
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            choose();
          }
        });
    addKeyListener(
        new KeyAdapter() {
          @Override
          public void keyPressed(KeyEvent e) {
            switch (e.getKeyCode()) {
              case KeyEvent.VK_DOWN -> step(1);
              case KeyEvent.VK_UP -> step(-1);
              case KeyEvent.VK_ESCAPE -> hidePopup();
              case KeyEvent.VK_ENTER -> {
                if (popup != null && popup.isVisible()) {
                  if (list.getSelectedIndex() < 0 && !selectExact(getText().trim())) {
                    step(1);
                  }
                  choose();
                } else {
                  // FIXES F-05: a typed tag or location code + Enter opens it straight away
                  openExact = true;
                  timer.stop();
                  run();
                }
              }
              default -> {}
            }
          }
        });
    addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent e) {
            Timer t = new Timer(200, x -> hidePopup());
            t.setRepeats(false);
            t.start();
          }
        });
  }

  public void onOpenItem(Consumer<Item> c) {
    openItem = c;
  }

  public void onOpenLocation(Consumer<Location> c) {
    openLocation = c;
  }

  public void onShowAll(Consumer<String> c) {
    showAll = c;
  }

  private void run() {
    String q = getText().trim();
    if (running != null) {
      running.cancel(true);
    }
    if (q.isEmpty()) {
      hidePopup();
      return;
    }
    running =
        Background.run(
            () -> search.search(q),
            r -> {
              if (q.equals(getText().trim())) {
                show(q, r);
              }
            },
            e -> {});
  }

  private boolean openExact;

  /** Selects the row whose tag or location code is exactly {@code q}; false if none. */
  boolean selectExact(String q) {
    for (int i = 0; i < model.size(); i++) {
      Hit h = model.get(i);
      boolean match =
          (h instanceof ItemHit ih && ih.item().assetTag().equalsIgnoreCase(q))
              || (h instanceof LabelRow lr && lr.label().code().equalsIgnoreCase(q))
              || (h instanceof LocationHit lh && lh.location().code().equalsIgnoreCase(q));
      if (match) {
        list.setSelectedIndex(i);
        return true;
      }
    }
    return false;
  }

  private void show(String q, Results r) {
    boolean exactWanted = openExact;
    openExact = false;
    model.clear();
    if (!r.items().isEmpty() || !r.formerly().isEmpty()) {
      model.addElement(new Header("Items"));
      for (Item i : r.items()) {
        model.addElement(new ItemHit(i));
        // the code's earlier owners right after its current owner
        if (!r.formerly().isEmpty() && i.assetTag().equals(r.formerly().get(0).code())) {
          r.formerly().forEach(f -> model.addElement(new FormerRow(f)));
        }
      }
      boolean shown =
          r.items().stream()
              .anyMatch(
                  i -> !r.formerly().isEmpty() && i.assetTag().equals(r.formerly().get(0).code()));
      if (!shown) {
        r.formerly().forEach(f -> model.addElement(new FormerRow(f)));
      }
    }
    if (!r.labels().isEmpty()) {
      model.addElement(new Header("Pending labels"));
      r.labels().forEach(l -> model.addElement(new LabelRow(l)));
    }
    if (!r.locations().isEmpty()) {
      model.addElement(new Header("Locations"));
      r.locations().forEach(l -> model.addElement(new LocationHit(l)));
    }
    if (!r.notes().isEmpty()) {
      model.addElement(new Header("Notes"));
      r.notes().forEach(n -> model.addElement(new NoteRow(n)));
    }
    model.addElement(new ShowAll(q, r.totalItems()));
    if (popup == null) {
      popup = new JWindow(SwingUtilities.getWindowAncestor(this));
      popup.setFocusableWindowState(false);
      popup.add(new JScrollPane(list));
    }
    Point p = getLocationOnScreen();
    popup.setSize(Math.max(getWidth(), 460), Math.min(420, model.size() * 26 + 8));
    popup.setLocation(p.x + getWidth() - popup.getWidth(), p.y + getHeight());
    popup.setVisible(true);
    list.clearSelection();
    if (exactWanted && selectExact(q)) {
      choose();
    }
  }

  private void hidePopup() {
    if (popup != null) {
      popup.setVisible(false);
    }
  }

  private void step(int d) {
    if (popup == null || !popup.isVisible() || model.isEmpty()) {
      return;
    }
    int i = list.getSelectedIndex();
    do {
      i = Math.floorMod(i + d, model.size());
    } while (model.get(i) instanceof Header);
    list.setSelectedIndex(i);
    list.ensureIndexIsVisible(i);
  }

  private void choose() {
    Hit h = list.getSelectedValue();
    if (h == null) {
      return;
    }
    hidePopup();
    switch (h) {
      case ItemHit ih -> openItem.accept(ih.item());
      case FormerRow fr -> openItemById.accept(fr.former().itemId());
      case LabelRow lr -> openLabel.accept(lr.label().code());
      case LocationHit lh -> openLocation.accept(lh.location());
      case NoteRow nr -> {
        if (nr.note().itemId() != null) {
          openItemById.accept(nr.note().itemId());
        }
      }
      case ShowAll sa -> showAll.accept(sa.query());
      case Header x -> {}
    }
  }

  private Consumer<java.util.UUID> openItemById = id -> {};
  private Consumer<String> openLabel = c -> {};

  /** A pending label was picked (the Fill window, PENDING-LABELS 5.1). */
  public void onOpenLabel(Consumer<String> c) {
    openLabel = c;
  }

  public void onOpenItemById(Consumer<java.util.UUID> c) {
    openItemById = c;
  }

  /** Popup rows. */
  static final class Renderer extends DefaultListCellRenderer {
    @Override
    public Component getListCellRendererComponent(
        JList<?> l, Object v, int index, boolean sel, boolean focus) {
      JLabel c =
          (JLabel)
              super.getListCellRendererComponent(
                  l, "", index, sel && !(v instanceof Header), focus);
      switch ((Hit) v) {
        case Header h -> {
          c.setText(h.text().toUpperCase(java.util.Locale.ROOT));
          c.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
          c.setFont(c.getFont().deriveFont(java.awt.Font.BOLD, c.getFont().getSize2D() - 1f));
        }
        case ItemHit ih -> {
          Item i = ih.item();
          c.setText(
              "  "
                  + i.assetTag()
                  + "   "
                  + i.name()
                  + (i.archived() ? "   [archived]" : "")
                  + (i.serialNumber() == null ? "" : "   · " + i.serialNumber()));
          if (i.archived() && !sel) {
            c.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
          }
        }
        case FormerRow fr -> {
          GlobalSearch.Former f = fr.former();
          c.setText(
              "      " + f.text() + (f.itemCodeNow() == null ? "" : "   · now " + f.itemCodeNow()));
          if (!sel) {
            c.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
          }
        }
        case LabelRow lr -> {
          GlobalSearch.LabelHit h = lr.label();
          c.setText(
              "  "
                  + h.code()
                  + "   "
                  + h.state().label()
                  + (h.summary().isEmpty() ? "" : "   · " + h.summary())
                  + (h.draftLocationCode() == null ? "" : "   · at " + h.draftLocationCode()));
        }
        case LocationHit lh ->
            c.setText("  " + lh.location().code() + "   " + lh.location().name());
        case NoteRow n ->
            c.setText(
                "  "
                    + (n.note().itemTag() == null ? "" : n.note().itemTag() + ": ")
                    + n.note().snippet());
        case ShowAll s -> c.setText("Show all in Items →");
      }
      return c;
    }
  }
}
