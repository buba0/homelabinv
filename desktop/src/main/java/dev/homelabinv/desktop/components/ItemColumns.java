package dev.homelabinv.desktop.components;

import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.util.Bytes;
import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Columns the Items table can show (SPEC 10.3), including custom fields with show_in_list. */
public final class ItemColumns {
  /** A column: key (saved in views), title, SQL sort key or null, value. */
  public record Col(
      String key, String title, String sortKey, Class<?> type, Function<ItemRow, Object> value) {}

  public static final List<String> DEFAULT =
      List.of(
          "photo",
          "asset_tag",
          "name",
          "category",
          "status",
          "location",
          "serial_number",
          "updated_at");

  static DateTimeFormatter time() {
    return dev.homelabinv.desktop.ui.DisplayZone.fmt("yyyy-MM-dd HH:mm");
  }

  private ItemColumns() {}

  public static Map<String, Col> all(List<CustomFieldDef> listFields) {
    Map<String, Col> m = new LinkedHashMap<>();
    add(m, new Col("photo", "", null, String.class, r -> r.item().photoId() == null ? "" : "📷"));
    add(m, new Col("asset_tag", "Tag", "asset_tag", String.class, r -> r.item().assetTag()));
    add(m, new Col("name", "Name", "name", String.class, r -> r.item().name()));
    add(m, new Col("category", "Category", "category", String.class, ItemRow::categoryName));
    add(m, new Col("status", "Status", "status", Status.class, r -> r.item().status()));
    add(m, new Col("location", "Location", "location", String.class, ItemColumns::where));
    add(
        m,
        new Col(
            "serial_number",
            "Serial",
            "serial_number",
            String.class,
            r -> r.item().serialNumber()));
    add(
        m,
        new Col(
            "updated_at",
            "Updated",
            "updated_at",
            String.class,
            r -> r.item().updatedAt() == null ? "" : time().format(r.item().updatedAt())));
    add(
        m,
        new Col(
            "created_at",
            "Created",
            "created_at",
            String.class,
            r -> r.item().createdAt() == null ? "" : time().format(r.item().createdAt())));
    add(m, new Col("model", "Model", "model", String.class, r -> r.item().model()));
    add(m, new Col("types", "Type", null, String.class, ItemRow::types)); // FIXES F-02
    add(m, new Col("manufacturer", "Manufacturer", null, String.class, ItemRow::manufacturerName));
    add(m, new Col("hostname", "Hostname", "hostname", String.class, r -> r.item().hostname()));
    add(m, new Col("primary_ip", "IP", null, String.class, r -> r.item().primaryIp()));
    add(
        m,
        new Col(
            "condition",
            "Condition",
            null,
            String.class,
            r -> dev.homelabinv.core.i18n.Labels.of(r.item().condition())));
    add(m, new Col("quantity", "Qty", null, String.class, r -> qty(r.item())));
    add(m, new Col("power_draw_w", "W", null, Integer.class, r -> r.item().powerDrawW()));
    add(m, new Col("part_number", "Part no.", null, String.class, r -> r.item().partNumber()));
    // LABEL-REASSIGN 6.5: codes the item had before (optional column)
    add(m, new Col("previous_codes", "Previous codes", null, String.class, ItemRow::previousCodes));
    for (CustomFieldDef d : listFields) {
      String key = "custom." + d.key();
      if (!m.containsKey(key)) {
        add(
            m,
            new Col(
                key,
                d.label(),
                null,
                String.class,
                r -> custom(d, r.item().custom().get(d.key()))));
      }
    }
    return m;
  }

  private static void add(Map<String, Col> m, Col c) {
    m.put(c.key(), c);
  }

  static String where(ItemRow r) {
    Item i = r.item();
    StringBuilder sb = new StringBuilder(r.locationCode() == null ? "" : r.locationCode());
    if (i.racked()) {
      sb.append(" U").append(i.rackUStart());
    }
    if (r.parentTag() != null) {
      sb.append(" in ").append(r.parentTag());
    }
    return sb.toString();
  }

  static String qty(Item i) {
    return i.consumable() ? i.quantity().stripTrailingZeros().toPlainString() + " " + i.unit() : "";
  }

  public static String custom(CustomFieldDef d, Object v) {
    if (v == null) {
      return "";
    }
    if (d.type() == FieldType.BYTES && v instanceof Number n) {
      return Bytes.format(n.longValue());
    }
    if (v instanceof BigDecimal b) {
      return b.stripTrailingZeros().toPlainString();
    }
    if (v instanceof List<?> l) {
      return String.join(", ", l.stream().map(String::valueOf).toList());
    }
    if (v instanceof Boolean b) {
      return b ? "yes" : "no";
    }
    return v + (d.unit() == null || d.type() == FieldType.BYTES ? "" : " " + d.unit());
  }

  public static List<String> keys(List<Col> cols) {
    List<String> out = new ArrayList<>();
    cols.forEach(c -> out.add(c.key()));
    return out;
  }
}
