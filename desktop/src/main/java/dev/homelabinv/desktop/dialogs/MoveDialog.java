package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.ItemService.RackPos;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Picker;
import dev.homelabinv.desktop.components.Pickers;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.util.List;
import java.util.UUID;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import net.miginfocom.swing.MigLayout;

/**
 * Move dialog (SPEC 12.4): a location picker (FIXES F-05: type, scan or browse the tree; racks show
 * their free U); rack U, height and face appear when the target is a rack (one item only), with a
 * live overlap check.
 */
public final class MoveDialog extends JDialog {
  private final AppContext ctx;
  private final List<Item> items;
  private final Picker<Location> picker;
  private final JSpinner u = new JSpinner(new SpinnerNumberModel(1, 1, 60, 1));
  private final JSpinner height = new JSpinner(new SpinnerNumberModel(1, 1, 60, 1));
  private final JComboBox<RackFace> face =
      dev.homelabinv.desktop.theme.Codes.combo(RackFace.values());
  private final JLabel rackCheck = new JLabel(" ");
  private final JPanel rackPanel = new JPanel(new MigLayout("insets 0", "[][60!]16[][60!]16[][]"));
  private final JButton move = new JButton("Move");
  private boolean moved;
  // FIXES F-04: linked items that move together ("Also move ☑ HL-000231 USB receiver")
  private final JPanel also = new JPanel(new MigLayout("insets 0, wrap 1, gap 0"));
  private final java.util.Map<javax.swing.JCheckBox, Item> alsoBoxes =
      new java.util.LinkedHashMap<>();

  private MoveDialog(
      Window owner, AppContext ctx, List<Item> items, List<LocationService.Node> nodes) {
    super(
        owner,
        items.size() == 1 ? "Move " + items.get(0).assetTag() : "Move " + items.size() + " items",
        ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    this.items = items;
    picker = Pickers.location(ctx, "moveTo", nodes, l -> true, null);
    picker.setEnterSubmits(true); // a scanned location code + Enter moves at once (FIXES B-02)
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 1", "[grow,fill]"));
    p.add(
        new JLabel(
            items.size() == 1
                ? items.get(0).assetTag() + "  " + items.get(0).name()
                : items.size() + " items selected"));
    p.add(new JLabel("Move to"), "split 2");
    p.add(picker, "growx, w 380:440");
    rackPanel.add(new JLabel("Lowest U"));
    rackPanel.add(u);
    rackPanel.add(new JLabel("Height"));
    rackPanel.add(height);
    rackPanel.add(new JLabel("Face"));
    rackPanel.add(face);
    rackPanel.setVisible(false);
    p.add(rackPanel, "hidemode 3");
    p.add(rackCheck, "hidemode 3");
    also.setName("alsoMove");
    also.setVisible(false);
    p.add(also, "hidemode 3");
    List<java.util.UUID> ids = items.stream().map(Item::id).toList();
    Background.run(
        () -> new dev.homelabinv.core.service.LinkService(ctx.db()).offers(ids, true),
        offers -> {
          if (offers.isEmpty()) {
            return;
          }
          also.add(new JLabel("Also move"));
          for (var o : offers) {
            javax.swing.JCheckBox b =
                new javax.swing.JCheckBox(
                    o.link().other().assetTag()
                        + "  "
                        + o.link().other().name()
                        + "  ("
                        + o.link().label().toLowerCase(java.util.Locale.ROOT)
                        + ")",
                    o.ticked());
            b.setName("alsoMove." + o.link().other().assetTag());
            b.setEnabled(!o.always());
            alsoBoxes.put(b, o.link().other());
            also.add(b);
          }
          also.setVisible(true);
          pack();
        },
        e -> {});
    JButton cancel = new JButton("Cancel");
    p.add(move, "split 2, tag ok, growx 0");
    p.add(cancel, "tag cancel, growx 0");
    move.setEnabled(false);
    move.setName("moveButton");
    getRootPane().setDefaultButton(move);
    cancel.addActionListener(a -> dispose());
    move.addActionListener(a -> save());
    picker.onChange(this::selected);
    u.addChangeListener(e -> check());
    height.addChangeListener(e -> check());
    face.addActionListener(e -> check());
    Item first = items.get(0);
    if (items.size() == 1 && first.racked()) {
      u.setValue(first.rackUStart());
      height.setValue(first.rackUHeight());
      face.setSelectedItem(first.rackFace());
    } else if (items.size() == 1) {
      Object ru = first.custom().get("rack_units");
      if (ru instanceof Number n && n.intValue() >= 1 && n.intValue() <= 60) {
        height.setValue(n.intValue());
      }
    }
    getRootPane()
        .registerKeyboardAction(
            e -> dispose(),
            javax.swing.KeyStroke.getKeyStroke("ESCAPE"),
            JPanel.WHEN_IN_FOCUSED_WINDOW);
    setContentPane(p);
    pack();
    setLocationRelativeTo(owner);
  }

  /** Loads the tree, then shows the dialog; returns true when something moved. */
  public static void open(Window owner, AppContext ctx, List<Item> items, Runnable afterMove) {
    open(owner, ctx, items, null, afterMove);
  }

  /** With {@code preset} as the target (a paste onto a rack picks the U here). */
  public static void open(
      Window owner, AppContext ctx, List<Item> items, Location preset, Runnable afterMove) {
    if (items.isEmpty()) {
      return;
    }
    Background.run(
        () -> new LocationService(ctx.db()).tree(),
        nodes -> {
          MoveDialog d = new MoveDialog(owner, ctx, items, nodes);
          if (preset != null) {
            d.picker.setValue(preset);
          } else if (items.size() == 1 && items.get(0).locationId() != null) {
            nodes.stream()
                .map(LocationService.Node::location)
                .filter(l -> l.id().equals(items.get(0).locationId()))
                .findFirst()
                .ifPresent(d.picker::setValue);
          }
          // FIXES B-02: focus once the modal dialog is showing, not before
          d.addWindowListener(
              new java.awt.event.WindowAdapter() {
                @Override
                public void windowOpened(java.awt.event.WindowEvent e) {
                  d.picker.field().requestFocusInWindow();
                  d.picker.field().selectAll();
                }
              });
          d.setVisible(true);
          if (d.moved) {
            afterMove.run();
          }
        },
        e -> ErrorDialog.show(owner, e));
  }

  private void selected(Location l) {
    move.setEnabled(l != null);
    boolean rack = l != null && l.isRack() && items.size() == 1;
    rackPanel.setVisible(rack);
    rackCheck.setVisible(rack);
    if (rack) {
      ((SpinnerNumberModel) u.getModel()).setMaximum(l.rackUnits());
      check();
    }
    pack();
  }

  private boolean placing() {
    Location l = picker.value();
    return l != null && l.isRack() && items.size() == 1;
  }

  private RackPos pos() {
    return new RackPos(
        (Integer) u.getValue(), (Integer) height.getValue(), (RackFace) face.getSelectedItem());
  }

  private void check() {
    if (!placing()) {
      return;
    }
    Location l = picker.value();
    RackPos p = pos();
    UUID self = items.get(0).id();
    rackCheck.setText("Checking…");
    rackCheck.setForeground(dev.homelabinv.desktop.ui.Tokens.MUTED_TEXT.color());
    Background.run(
        () -> new ItemService(ctx.db()).rackFree(l.id(), self, p),
        free -> {
          rackCheck.setText(
              free
                  ? "U"
                      + p.uStart()
                      + (p.uHeight() > 1 ? "–U" + (p.uStart() + p.uHeight() - 1) : "")
                      + " is free"
                  : "That position overlaps another item or doesn't fit");
          rackCheck.setForeground(
              free
                  ? dev.homelabinv.desktop.ui.Tokens.SUCCESS.color()
                  : dev.homelabinv.desktop.ui.Tokens.DANGER.color());
        },
        e -> rackCheck.setText(e.getMessage()));
  }

  private void save() {
    if (!picker.resolveTyped()) {
      return;
    }
    Location to = picker.value();
    if (to == null) {
      return;
    }
    RackPos p = placing() ? pos() : null;
    move.setEnabled(false);
    List<java.util.UUID> ids = items.stream().map(Item::id).toList();
    List<Item> extra = new java.util.ArrayList<>();
    alsoBoxes.forEach(
        (b, it) -> {
          if (b.isSelected()) {
            extra.add(it);
          }
        });
    List<java.util.UUID> extraIds = extra.stream().map(Item::id).toList();
    ItemService s = new ItemService(ctx.db());
    Background.run(
        () -> {
          List<Item> r = s.move(ctx.actor(), ids, to.id(), p);
          if (!extraIds.isEmpty()) {
            s.move(ctx.actor(), extraIds, to.id(), null); // linked items: same place, no U
          }
          return r;
        },
        r -> {
          List<Item> all = new java.util.ArrayList<>(items);
          all.addAll(extra);
          dev.homelabinv.desktop.actions.ItemUndo.moved( // SPEC-MENUS 6.4
              ctx,
              "Move",
              all,
              () -> {
                s.move(ctx.actor(), ids, to.id(), p);
                if (!extraIds.isEmpty()) {
                  s.move(ctx.actor(), extraIds, to.id(), null);
                }
              });
          moved = true;
          dispose();
        },
        e -> {
          move.setEnabled(true);
          if (e instanceof ValidationException
              || e instanceof dev.homelabinv.core.error.ConflictException) {
            rackCheck.setVisible(true);
            rackCheck.setText(e.getMessage());
            rackCheck.setForeground(dev.homelabinv.desktop.ui.Tokens.DANGER.color());
          } else {
            ErrorDialog.show(this, e);
          }
        });
  }
}
