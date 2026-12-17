package dev.homelabinv.desktop.screens;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.filter.Cmp;
import dev.homelabinv.core.filter.Field;
import dev.homelabinv.core.filter.Field.Type;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.search.ItemRow;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Filter from the table (FILTERS.md 2.3): which filter field a column is, and the condition "Show
 * only X" / "Hide X" for a cell. Locations and categories use the row's ids, not the cell text;
 * status and condition their stable keys; an empty cell means "is empty".
 */
final class ItemCellFilters {
  private ItemCellFilters() {}

  /** The filter field for a column key, if it has one. */
  static Optional<Field> field(FieldRegistry reg, String column) {
    String key =
        switch (column) {
          case "photo" -> "has_photo";
          case "previous_codes" -> "had_code";
          case "quantity" -> "quantity";
          default -> column.startsWith("custom.") ? "cf:" + column.substring(7) : column;
        };
    return reg.byKey(key);
  }

  /** "Show only" the cell's value (negate for "Hide"); empty when the column can't do it. */
  static Optional<Cond> showOnly(FieldRegistry reg, String column, ItemRow r) {
    Optional<Field> of = field(reg, column);
    if (of.isEmpty()) {
      return Optional.empty();
    }
    Field f = of.get();
    Item i = r.item();
    Object v =
        switch (column) {
          case "category" -> i.categoryId() == null ? null : i.categoryId().toString();
          case "location" -> i.locationId() == null ? null : i.locationId().toString();
          case "status" -> i.status() == null ? null : i.status().db();
          case "condition" -> i.condition() == null ? null : i.condition().db();
          case "asset_tag" -> i.assetTag();
          case "name" -> i.name();
          case "model" -> i.model();
          case "serial_number" -> i.serialNumber();
          case "manufacturer" -> r.manufacturerName();
          case "hostname" -> i.hostname();
          case "primary_ip" -> i.primaryIp();
          case "part_number" -> i.partNumber();
          case "power_draw_w" -> i.powerDrawW();
          case "quantity" -> i.quantity() == null ? null : i.quantity().stripTrailingZeros();
          case "created_at" -> day(i.createdAt());
          case "updated_at" -> day(i.updatedAt());
          case "photo" -> i.photoId() == null ? Boolean.FALSE : Boolean.TRUE;
          default -> customValue(column, i);
        };
    if (f.type() == Type.EXISTS) {
      return Optional.of(Cond.of(f.key(), Boolean.TRUE.equals(v) ? Cmp.HAS : Cmp.HAS_NOT, null));
    }
    if (column.equals("previous_codes")) {
      if (r.previousCodes() == null || r.previousCodes().isBlank()) {
        return Optional.empty();
      }
      v = r.previousCodes().split("[,\\s]+")[0];
    }
    if (v == null || v.toString().isBlank()) {
      return f.accepts(Cmp.EMPTY)
          ? Optional.of(Cond.of(f.key(), Cmp.EMPTY, null))
          : Optional.empty();
    }
    String s = v instanceof BigDecimal b ? b.toPlainString() : v.toString();
    Cond c =
        switch (f.type()) {
          case REF ->
              new Cond(f.key(), Cmp.IS, s, Map.of("inside", false), false); // exactly this one
          case CHOICE -> Cond.of(f.key(), Cmp.ANY_OF, List.of(s));
          case TAGS -> Cond.of(f.key(), Cmp.ANY_OF, List.of(s));
          case NUMBER, MONEY, COUNT -> Cond.of(f.key(), Cmp.EQ, s);
          case DATE -> Cond.of(f.key(), Cmp.IS, s);
          case YESNO -> Cond.of(f.key(), Boolean.parseBoolean(s) ? Cmp.YES : Cmp.NO, null);
          default -> Cond.of(f.key(), Cmp.IS, s);
        };
    return f.accepts(c.cmp()) ? Optional.of(c) : Optional.empty();
  }

  /** "Hide X": the opposite operator where there is one, else NOT. */
  static Cond hide(Cond c) {
    Cmp op =
        switch (c.cmp()) {
          case IS -> Cmp.IS_NOT;
          case ANY_OF -> Cmp.NONE_OF;
          case EQ -> Cmp.NE;
          case EMPTY -> Cmp.NOT_EMPTY;
          case HAS -> Cmp.HAS_NOT;
          case HAS_NOT -> Cmp.HAS;
          case YES -> Cmp.NO;
          case NO -> Cmp.YES;
          default -> null;
        };
    return op == null ? c.negate() : new Cond(c.field(), op, c.value(), c.opts(), false);
  }

  private static String day(java.time.Instant t) {
    return t == null
        ? null
        : t.atZone(dev.homelabinv.desktop.ui.DisplayZone.zone()).toLocalDate().toString();
  }

  private static Object customValue(String column, Item i) {
    if (!column.startsWith("custom.") || i.custom() == null) {
      return null;
    }
    Object v = i.custom().get(column.substring(7));
    if (v instanceof List<?> l) {
      return l.isEmpty() ? null : String.valueOf(l.get(0));
    }
    return v;
  }
}
