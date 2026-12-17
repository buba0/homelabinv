package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.i18n.Labels;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.ItemService.RackPos;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.Picker;
import dev.homelabinv.desktop.components.Pickers;
import dev.homelabinv.desktop.components.RackPanel;
import dev.homelabinv.desktop.ui.Buttons;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import net.miginfocom.swing.MigLayout;

/**
 * Rack → Place item here (FIXES F-05; F-14's docked panel comes later): an item picker that offers
 * only unracked, non-consumable items whose height fits at the clicked U, instead of a typed tag. ↓
 * in the empty field lists the unracked items in this rack and in the room around it.
 */
public final class PlaceItemDialog extends JDialog {
  private static final long serialVersionUID = 1L;

  private final Picker<Item> picker;
  private final JLabel span = new JLabel(" ");
  private final JButton place = Buttons.primary("Place");
  private boolean placed;

  /** Height in U: the item's own, else its {@code rack_units} field, else 1 (FIXES F-14). */
  public static int height(Item i) {
    if (i.rackUHeight() != null && i.rackUHeight() >= 1) {
      return i.rackUHeight();
    }
    Object ru = i.custom() == null ? null : i.custom().get("rack_units");
    if (ru instanceof Number n && n.intValue() >= 1) {
      return n.intValue();
    }
    return 1;
  }

  /** What may be placed at {@code u}/{@code face} in a rack of {@code units} U. */
  public static Predicate<Item> placeable(int units, List<Item> occupants, int u, RackFace face) {
    return i ->
        !i.consumable()
            && !i.racked()
            && ItemService.rackFree(units, occupants, i.id(), new RackPos(u, height(i), face));
  }

  private PlaceItemDialog(
      Window owner,
      AppContext ctx,
      Location rack,
      int u,
      RackFace face,
      List<Item> occupants,
      List<Item> nearby) {
    super(
        owner,
        "Place at U" + u + ", " + Labels.of(face).toLowerCase(Locale.ROOT),
        ModalityType.APPLICATION_MODAL);
    setName("placeItem");
    Predicate<Item> ok = placeable(rack.rackUnits(), occupants, u, face);
    picker = Pickers.item(ctx, "placeItem", ok, "already racked, consumable, or no room at U" + u);
    picker.setEnterSubmits(true); // scan the item's tag + Enter places it
    // ↓ in the empty field: unracked items here and in the room (FIXES F-14 "In this room")
    picker.offerWhenEmpty(() -> nearby);
    JPanel p = new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1", "[grow,fill]"));
    p.add(new JLabel("Item to place in " + rack.code()));
    p.add(picker, "w 380:440");
    p.add(
        Ui.secondaryLabel(
            nearby.stream().anyMatch(ok)
                ? "↓ lists unracked items in this rack and its room"
                : "Type a tag or name, or scan"));
    span.setName("placeItemSpan");
    p.add(span);
    JButton cancel = new JButton("Cancel");
    place.setName("placeItemButton");
    place.setEnabled(false);
    p.add(Buttons.bar(getRootPane(), place, cancel));
    picker.onChange(
        i -> {
          place.setEnabled(i != null);
          if (i == null) {
            span.setText(" ");
          } else {
            int h = height(i);
            span.setText("U" + u + (h > 1 ? "–U" + (u + h - 1) : "") + " (" + h + "U) is free");
            span.setForeground(Tokens.SUCCESS.color());
          }
        });
    cancel.addActionListener(e -> dispose());
    place.addActionListener(
        e -> {
          if (!picker.resolveTyped() || picker.value() == null) {
            return;
          }
          Item it = picker.value();
          place.setEnabled(false);
          Background.run(
              () ->
                  new ItemService(ctx.db())
                      .move(
                          ctx.actor(),
                          List.of(it.id()),
                          rack.id(),
                          new RackPos(u, height(it), face)),
              r -> {
                dev.homelabinv.desktop.actions.ItemUndo.moved( // SPEC-MENUS 6.4
                    ctx,
                    "Place in Rack",
                    List.of(it),
                    () ->
                        new ItemService(ctx.db())
                            .move(
                                ctx.actor(),
                                List.of(it.id()),
                                rack.id(),
                                new RackPos(u, height(it), face)));
                placed = true;
                dispose();
              },
              ex -> {
                place.setEnabled(true);
                ErrorDialog.show(this, ex);
              });
        });
    addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowOpened(java.awt.event.WindowEvent e) {
            picker.field().requestFocusInWindow();
          }
        });
    setContentPane(p);
    pack();
    Ui.centre(this, owner);
  }

  public Picker<Item> picker() {
    return picker;
  }

  /**
   * Loads the rack's contents, then shows the dialog; {@code after} runs when an item was placed.
   */
  public static void open(
      Window owner, AppContext ctx, Location rack, int u, RackFace face, Runnable after) {
    ItemService is = new ItemService(ctx.db());
    Background.run(
        () -> {
          List<Item> occ = is.rackOccupants(rack.id());
          Map<UUID, Item> near = new LinkedHashMap<>();
          RackPanel.unracked(is.inLocation(rack.id(), false)).forEach(i -> near.put(i.id(), i));
          if (rack.parentId() != null) {
            for (Item i : is.inLocation(rack.parentId(), false)) {
              if (i.parentId() == null) {
                near.putIfAbsent(i.id(), i);
              }
            }
          }
          return new Object[] {occ, new ArrayList<>(near.values())};
        },
        r -> {
          @SuppressWarnings("unchecked")
          List<Item> occ = (List<Item>) r[0];
          @SuppressWarnings("unchecked")
          List<Item> near = (List<Item>) r[1];
          PlaceItemDialog d = new PlaceItemDialog(owner, ctx, rack, u, face, occ, near);
          d.setVisible(true);
          if (d.placed) {
            after.run();
          }
        },
        e -> ErrorDialog.show(owner, e));
  }
}
