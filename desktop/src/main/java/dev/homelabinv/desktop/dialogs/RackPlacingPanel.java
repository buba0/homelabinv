package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.i18n.Labels;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.ItemService.PlaceScope;
import dev.homelabinv.core.service.ItemService.RackPos;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.actions.ItemUndo;
import dev.homelabinv.desktop.components.RackPanel;
import dev.homelabinv.desktop.ui.Icons;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import net.miginfocom.swing.MigLayout;

/**
 * FIXES F-14: the placing panel docked to the right of the rack view. Lists items that could go
 * into the rack (in this room, in stock, anywhere, or unracked in this rack) as cards with height,
 * depth and status; those that don't fit at the chosen U are grey with the reason. Drag cards onto
 * the drawing (several stack upward), or double-click to place at the U in the title. Stays open
 * until Done, so a whole rack can be filled in one go; every placement can be undone.
 */
public final class RackPlacingPanel extends JPanel {
  private static final long serialVersionUID = 1L;

  private final transient AppContext ctx;
  private final RackPanel rackView;
  private final Runnable afterPlace;
  private final JLabel title = new JLabel();
  private final JTextField search = new JTextField(14);
  private final JComboBox<Object> category = new JComboBox<>();
  private final DefaultListModel<Item> model = new DefaultListModel<>();
  private final JList<Item> list = new JList<>(model);
  private final JLabel status = Ui.secondaryLabel(" ");
  private PlaceScope scope = PlaceScope.ROOM;
  private int u = 1;
  private RackFace face = RackFace.FRONT;
  private transient List<UUID> dragging = List.of();
  private final transient Map<UUID, Integer> heights = new HashMap<>();
  private final Timer debounce;

  public RackPlacingPanel(AppContext ctx, RackPanel rackView, Runnable afterPlace, Runnable done) {
    super(new BorderLayout(0, 6));
    this.ctx = ctx;
    this.rackView = rackView;
    this.afterPlace = afterPlace;
    setName("placingPanel");
    setBorder(
        BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 1, 0, 0, Tokens.BORDER.color()),
            BorderFactory.createEmptyBorder(0, 10, 0, 0)));
    title.setFont(Ui.heading());
    title.setName("placingTitle");
    search.setName("placingSearch");
    search.setToolTipText("Search name, tag or model");
    category.setName("placingCategory");
    category.addItem("All categories");
    JPanel chips = new JPanel(new MigLayout("insets 0, gap 4"));
    ButtonGroup g = new ButtonGroup();
    for (Object[] c :
        new Object[][] {
          {"In this room", PlaceScope.ROOM},
          {"In stock", PlaceScope.STOCK},
          {"Any location", PlaceScope.ANY}
        }) {
      JToggleButton b = new JToggleButton((String) c[0], c[1] == PlaceScope.ROOM);
      b.setName("scope." + ((PlaceScope) c[1]).name().toLowerCase(Locale.ROOT));
      b.addActionListener(
          e -> {
            scope = (PlaceScope) c[1];
            reload();
          });
      g.add(b);
      chips.add(b);
    }
    JPanel top = new JPanel(new MigLayout("insets 0, wrap 1, fillx", "[grow,fill]"));
    top.add(title);
    top.add(search);
    top.add(chips);
    top.add(category);
    add(top, BorderLayout.NORTH);
    list.setName("placingList");
    list.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
    list.setCellRenderer(new Card());
    list.setDragEnabled(true);
    list.setTransferHandler(
        new TransferHandler() {
          private static final long serialVersionUID = 1L;

          @Override
          public int getSourceActions(JComponent c) {
            return MOVE;
          }

          @Override
          protected Transferable createTransferable(JComponent c) {
            dragging = list.getSelectedValuesList().stream().map(Item::id).toList();
            return dragging.isEmpty()
                ? null
                : new StringSelection(
                    String.join(
                        "\n",
                        list.getSelectedValuesList().stream()
                            .map(i -> i.assetTag() + "\t" + i.name())
                            .toList()));
          }

          @Override
          protected void exportDone(JComponent source, Transferable data, int action) {
            dragging = List.of();
          }
        });
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent e) {
            if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
              List<UUID> ids = list.getSelectedValuesList().stream().map(Item::id).toList();
              place(ids, u, face);
            }
          }
        });
    add(new JScrollPane(list), BorderLayout.CENTER);
    JToggleButton unracked = new JToggleButton("Unracked in this rack");
    unracked.setName("scope.unracked");
    g.add(unracked);
    unracked.addActionListener(
        e -> {
          scope = PlaceScope.UNRACKED;
          reload();
        });
    JButton newHere = new JButton("New item here…");
    newHere.setName("placingNewItem");
    newHere.setEnabled(ctx.can(dev.homelabinv.core.domain.Action.EDIT_ITEMS));
    newHere.addActionListener(
        e ->
            ItemFormDialog.openInRack(
                SwingUtilities.getWindowAncestor(this),
                ctx,
                rackView.rack(),
                u,
                1,
                face,
                i -> {
                  afterPlace.run();
                  reload();
                }));
    JButton doneB = new JButton("Done");
    doneB.setName("placingDone");
    doneB.addActionListener(e -> done.run());
    JPanel bottom = new JPanel(new MigLayout("insets 0, wrap 1, fillx", "[grow,fill]"));
    bottom.add(status);
    bottom.add(unracked);
    bottom.add(newHere, "split 2");
    bottom.add(doneB, "growx 0");
    add(bottom, BorderLayout.SOUTH);
    debounce = new Timer(200, e -> reload());
    debounce.setRepeats(false);
    search
        .getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              @Override
              public void insertUpdate(javax.swing.event.DocumentEvent e) {
                debounce.restart();
              }

              @Override
              public void removeUpdate(javax.swing.event.DocumentEvent e) {
                debounce.restart();
              }

              @Override
              public void changedUpdate(javax.swing.event.DocumentEvent e) {
                debounce.restart();
              }
            });
    category.addActionListener(e -> reload());
    rackView.setPlacer(
        new RackPanel.Placer() {
          @Override
          public List<UUID> dragging() {
            return dragging;
          }

          @Override
          public int height(UUID id) {
            return heights.getOrDefault(id, 1);
          }

          @Override
          public void place(List<UUID> ids, int at, RackFace f) {
            RackPlacingPanel.this.place(ids, at, f);
          }
        });
    Background.run(
        () -> new CategoryService(ctx.db()).list(),
        cats -> {
          for (Category c : cats) {
            category.addItem(c);
          }
        },
        e -> {});
  }

  /** Targets {@code u}/{@code face} (the U last clicked) and refreshes the list. */
  public void target(int u, RackFace face) {
    this.u = u;
    this.face = face;
    title.setText("Place at U" + u + ", " + Labels.of(face).toLowerCase(Locale.ROOT));
    rackView.mark(u, face);
    reload();
  }

  public int targetU() {
    return u;
  }

  /** Items shown now (tests). */
  public List<Item> shown() {
    List<Item> out = new ArrayList<>();
    for (int i = 0; i < model.size(); i++) {
      out.add(model.get(i));
    }
    return out;
  }

  public void reload() {
    Location rack = rackView.rack();
    if (rack == null) {
      return;
    }
    PlaceScope sc = scope;
    String q = search.getText();
    UUID cat = category.getSelectedItem() instanceof Category c ? c.id() : null;
    Background.run(
        () -> new ItemService(ctx.db()).rackCandidates(rack.id(), sc, q, cat, 200),
        items -> {
          List<UUID> sel = list.getSelectedValuesList().stream().map(Item::id).toList();
          model.clear();
          heights.clear();
          for (Item i : items) {
            heights.put(i.id(), PlaceItemDialog.height(i));
            model.addElement(i);
          }
          for (int k = 0; k < model.size(); k++) {
            if (sel.contains(model.get(k).id())) {
              list.addSelectionInterval(k, k);
            }
          }
          status.setText(items.isEmpty() ? "Nothing to place here" : items.size() + " items");
        },
        e -> status.setText(e.getMessage()));
  }

  /** Why {@code i} can't go at the target U, or null when it fits. */
  String whyNot(Item i) {
    int h = heights.getOrDefault(i.id(), 1);
    if (rackView.rack() == null) {
      return null;
    }
    if (ItemService.rackFree(
        rackView.rack().rackUnits() == null ? 42 : rackView.rack().rackUnits(),
        rackView.occupants(),
        i.id(),
        new RackPos(u, h, face))) {
      return null;
    }
    int free = rackView.freeFrom(u, face);
    return "Needs " + h + "U, " + free + "U free here";
  }

  /**
   * Places {@code ids} stacked upward from {@code at}, as far as they fit. Those that don't stay in
   * the list with the reason.
   */
  void place(List<UUID> ids, int at, RackFace f) {
    if (ids.isEmpty() || rackView.rack() == null) {
      return;
    }
    Location rack = rackView.rack();
    ItemService s = new ItemService(ctx.db());
    Background.run(
        () -> {
          List<Item> placed = new ArrayList<>();
          List<String> refused = new ArrayList<>();
          int next = at;
          for (UUID id : ids) {
            Item it = s.get(id);
            int h = PlaceItemDialog.height(it);
            List<Item> occ = s.rackOccupants(rack.id());
            int units = rack.rackUnits() == null ? 42 : rack.rackUnits();
            if (!ItemService.rackFree(units, occ, id, new RackPos(next, h, f))) {
              refused.add(it.assetTag() + ": needs " + h + "U at U" + next);
              continue;
            }
            s.move(ctx.actor(), List.of(id), rack.id(), new RackPos(next, h, f));
            placed.add(it);
            next += h;
          }
          return Map.entry(placed, refused);
        },
        r -> {
          List<Item> placed = r.getKey();
          if (!placed.isEmpty()) {
            ItemUndo.moved(
                ctx,
                placed.size() == 1 ? "Place in Rack" : "Place " + placed.size() + " Items",
                placed,
                () -> {
                  int next = at;
                  for (Item it : placed) {
                    int h = PlaceItemDialog.height(it);
                    s.move(ctx.actor(), List.of(it.id()), rack.id(), new RackPos(next, h, f));
                    next += h;
                  }
                });
          }
          status.setText(
              r.getValue().isEmpty()
                  ? placed.size() + " placed"
                  : placed.size() + " placed · not placed: " + String.join("; ", r.getValue()));
          afterPlace.run();
          reload();
        },
        e -> ErrorDialog.show(this, e));
  }

  private final class Card extends JPanel implements ListCellRenderer<Item> {
    private static final long serialVersionUID = 1L;
    private final JLabel icon = new JLabel();
    private final JLabel name = new JLabel();
    private final JLabel line = new JLabel();

    Card() {
      super(new MigLayout("insets 4 6 4 6, fillx", "[24!][grow]", "[]0[]"));
      add(icon, "spany 2, top");
      add(name, "growx, wrap");
      add(line, "growx");
      line.setFont(Ui.secondary());
    }

    @Override
    public Component getListCellRendererComponent(
        JList<? extends Item> l, Item i, int index, boolean sel, boolean focus) {
      String why = whyNot(i);
      int h = heights.getOrDefault(i.id(), 1);
      String depth =
          ItemFormDialog.depthLabel(i.rackFace() == null ? RackFace.FRONT : i.rackFace());
      icon.setIcon(Icons.get("item", 20, sel ? l.getSelectionForeground() : l.getForeground()));
      name.setText(i.name());
      line.setText(
          i.assetTag()
              + " · "
              + h
              + "U · "
              + depth
              + " · "
              + Labels.of(i.status())
              + (why == null ? "" : " — " + why));
      setOpaque(true);
      setBackground(sel ? l.getSelectionBackground() : l.getBackground());
      java.awt.Color fg = sel ? l.getSelectionForeground() : l.getForeground();
      java.awt.Color muted = sel ? fg : Tokens.MUTED_TEXT.color();
      name.setForeground(why == null ? fg : muted);
      line.setForeground(muted);
      setToolTipText(why);
      return this;
    }
  }
}
