package dev.homelabinv.desktop.actions;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import java.util.List;

/**
 * What the user has selected on the current screen (SPEC-MENUS 8.1): items in a table, tree or
 * rack, and the location that is selected or open.
 *
 * @param items selected or open items (empty when none)
 * @param location selected or open location, or {@code null}
 * @param open true when {@code items} is the one item open in the item screen
 */
public record Selection(List<Item> items, Location location, boolean open) {
  public static final Selection NONE = new Selection(List.of(), null, false);

  public Selection {
    items = List.copyOf(items);
  }

  public static Selection items(List<Item> items) {
    return new Selection(items, null, false);
  }

  public static Selection openItem(Item item) {
    return new Selection(item == null ? List.of() : List.of(item), null, item != null);
  }

  public static Selection location(Location l, List<Item> items) {
    return new Selection(items, l, false);
  }

  /** The one item, or {@code null} when none or several. */
  public Item one() {
    return items.size() == 1 ? items.get(0) : null;
  }
}
