package dev.homelabinv.desktop.actions;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.ItemService.RackPos;
import dev.homelabinv.desktop.AppContext;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * SPEC-MENUS 6.4: pushes undo entries for item moves, Put Into / Take Out, edits and deletes onto
 * {@link AppUndoStack#SESSION}. Every undo goes through the services (roles, history, version
 * checks), like any other change.
 */
public final class ItemUndo {
  /** Where an item was: location and rack position, or parent and slot. */
  public record Pos(UUID id, UUID locationId, RackPos rack, UUID parentId, String slot) {
    public static Pos of(Item i) {
      return new Pos(
          i.id(),
          i.locationId(),
          i.racked() ? new RackPos(i.rackUStart(), i.rackUHeight(), i.rackFace()) : null,
          i.parentId(),
          i.slot());
    }
  }

  private ItemUndo() {}

  /** After a move-like change: undo puts every item back; redo runs {@code redo} again. */
  public static void moved(AppContext ctx, String name, List<Item> before, AppUndoStack.Step redo) {
    List<Pos> was = before.stream().map(Pos::of).toList();
    AppUndoStack.SESSION.push(new AppUndoStack.Entry(name, true, () -> restore(ctx, was), redo));
  }

  /** Puts items back where {@code was} says, one by one (a parent first, then a location). */
  public static void restore(AppContext ctx, List<Pos> was) {
    ItemService s = new ItemService(ctx.db());
    for (Pos p : was) {
      if (p.parentId() != null) {
        s.putInto(ctx.actor(), p.parentId(), List.of(p.id()), p.slot());
      } else if (p.locationId() != null) {
        s.move(ctx.actor(), List.of(p.id()), p.locationId(), p.rack());
      }
    }
  }

  /** After an edit saved {@code after}: undo puts back {@code before}'s values. */
  public static void edited(AppContext ctx, Item before, Item after) {
    ItemService s = new ItemService(ctx.db());
    Item[] latest = {after};
    AppUndoStack.SESSION.push(
        new AppUndoStack.Entry(
            "Edit",
            true,
            () -> latest[0] = s.revert(ctx.actor(), before, latest[0].version()),
            () -> latest[0] = s.revert(ctx.actor(), after, latest[0].version())));
  }

  /** After soft-deleting {@code items}: undo restores them, redo deletes them again. */
  public static void deleted(AppContext ctx, List<Item> items) {
    ItemService s = new ItemService(ctx.db());
    List<UUID> ids = new ArrayList<>(items.stream().map(Item::id).toList());
    AppUndoStack.SESSION.push(
        new AppUndoStack.Entry(
            "Delete",
            true,
            () -> {
              for (UUID id : ids) {
                s.restore(ctx.actor(), id);
              }
            },
            () -> {
              for (UUID id : ids) {
                Item i = s.get(id);
                s.delete(ctx.actor(), id, i.version());
              }
            }));
  }
}
