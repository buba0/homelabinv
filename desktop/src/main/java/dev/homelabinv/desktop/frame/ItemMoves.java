package dev.homelabinv.desktop.frame;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.actions.ItemUndo;
import dev.homelabinv.desktop.dialogs.MoveDialog;
import dev.homelabinv.desktop.transfer.ItemClipboard;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/**
 * SPEC-MENUS 6.3: paste and drops that move items. Every move goes through {@link ItemService} in
 * one transaction (all rules apply) and can be undone (6.4).
 */
public final class ItemMoves {
  private ItemMoves() {}

  private static AppContext ctx() {
    return MainFrame.instance().ctx();
  }

  private static void after() {
    MainFrame f = MainFrame.instance();
    ItemClipboard.clear();
    f.nav().refresh();
    f.reloadLocations();
  }

  /**
   * Moves the items into {@code target}. A rack opens the Move dialog to pick the U. {@code ask}:
   * after Copy (not Cut), "Move 3 items to HOME-LAB-RACKA?" first.
   */
  public static void moveTo(Component src, List<UUID> ids, Location target, boolean ask) {
    AppContext ctx = ctx();
    if (ids.isEmpty() || target == null || !ctx.can(Action.EDIT_ITEMS)) {
      return;
    }
    if (ask
        && JOptionPane.showConfirmDialog(
                src,
                "Move "
                    + ids.size()
                    + (ids.size() == 1 ? " item" : " items")
                    + " to "
                    + target.code()
                    + "?",
                "Paste",
                JOptionPane.YES_NO_OPTION)
            != JOptionPane.YES_OPTION) {
      return;
    }
    ItemService s = new ItemService(ctx.db());
    Background.run(
        () -> {
          List<Item> items = load(s, ids);
          var offers = new dev.homelabinv.core.service.LinkService(ctx.db()).offers(ids, true);
          return java.util.Map.entry(items, offers);
        },
        loaded -> {
          List<Item> before = new ArrayList<>(loaded.getKey());
          List<UUID> all = new ArrayList<>(ids);
          // FIXES F-04: linked items that move together are offered, ticked per link type
          if (!loaded.getValue().isEmpty() && !target.isRack()) {
            List<Object> msg = new ArrayList<>();
            msg.add("Also move:");
            java.util.Map<javax.swing.JCheckBox, Item> boxes = new java.util.LinkedHashMap<>();
            for (var o : loaded.getValue()) {
              javax.swing.JCheckBox b =
                  new javax.swing.JCheckBox(
                      o.link().other().assetTag()
                          + "  "
                          + o.link().other().name()
                          + "  ("
                          + o.link().label().toLowerCase(java.util.Locale.ROOT)
                          + ")",
                      o.ticked());
              b.setEnabled(!o.always());
              boxes.put(b, o.link().other());
              msg.add(b);
            }
            if (JOptionPane.showConfirmDialog(
                    src, msg.toArray(), "Move " + target.code(), JOptionPane.OK_CANCEL_OPTION)
                != JOptionPane.OK_OPTION) {
              return;
            }
            boxes.forEach(
                (b, it) -> {
                  if (b.isSelected()) {
                    all.add(it.id());
                    before.add(it);
                  }
                });
          }
          if (target.isRack()) {
            MoveDialog.open(
                SwingUtilities.getWindowAncestor(src), ctx, before, target, ItemMoves::after);
            return;
          }
          Background.run(
              () -> s.move(ctx.actor(), all, target.id(), null),
              moved -> {
                ItemUndo.moved(
                    ctx, "Move", before, () -> s.move(ctx.actor(), all, target.id(), null));
                after();
              },
              e -> ErrorDialog.show(src, e));
        },
        e -> ErrorDialog.show(src, e));
  }

  /** Put Into: the items become children of {@code parent}, with an optional slot prompt. */
  public static void putInto(Component src, List<UUID> ids, UUID parentId) {
    AppContext ctx = ctx();
    if (ids.isEmpty()
        || parentId == null
        || ids.contains(parentId)
        || !ctx.can(Action.EDIT_ITEMS)) {
      return;
    }
    ItemService s = new ItemService(ctx.db());
    Background.run(
        () -> {
          List<Item> all = new ArrayList<>(load(s, ids));
          all.add(s.get(parentId));
          return all;
        },
        all -> {
          Item parent = all.removeLast();
          String slot =
              JOptionPane.showInputDialog(
                  src,
                  "Put "
                      + all.size()
                      + (all.size() == 1 ? " item" : " items")
                      + " into "
                      + parent.assetTag()
                      + " "
                      + parent.name()
                      + ".\nSlot (optional):",
                  "Put Into",
                  JOptionPane.QUESTION_MESSAGE);
          if (slot == null) {
            return;
          }
          String sl = slot.isBlank() ? null : slot.strip();
          Background.run(
              () -> s.putInto(ctx.actor(), parentId, ids, sl),
              r -> {
                ItemUndo.moved(
                    ctx, "Put Into", all, () -> s.putInto(ctx.actor(), parentId, ids, sl));
                after();
              },
              e -> ErrorDialog.show(src, e));
        },
        e -> ErrorDialog.show(src, e));
  }

  /** Paste onto a location id (location tree, location screen). */
  public static void moveTo(Component src, List<UUID> ids, UUID locationId, boolean ask) {
    Background.run(
        () -> new LocationService(ctx().db()).get(locationId),
        l -> moveTo(src, ids, l, ask),
        e -> ErrorDialog.show(src, e));
  }

  private static List<Item> load(ItemService s, List<UUID> ids) {
    List<Item> out = new ArrayList<>();
    for (UUID id : ids) {
      out.add(s.get(id));
    }
    return out;
  }
}
