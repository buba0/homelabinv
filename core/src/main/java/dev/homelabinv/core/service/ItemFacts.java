package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.i18n.Labels;
import dev.homelabinv.core.repo.ItemDao;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * FIXES F-13: every field of an item as label, display value and raw value, in a fixed order, for
 * the Copy ▸ submenu ("All fields as text", "All fields as JSON", one field for several rows).
 */
public final class ItemFacts {
  /**
   * One field. {@code display} is what the screen shows (readable status, formatted values); {@code
   * raw} is the stored value or code (JSON). Empty display = empty field.
   */
  public record Fact(String key, String label, String display, Object raw) {
    public boolean empty() {
      return display == null || display.isEmpty();
    }
  }

  /** One interface's MAC address. */
  public record Mac(String iface, String mac) {}

  /** All facts of one item plus its MACs. */
  public record Facts(Item item, List<Fact> facts, List<Mac> macs) {
    public Fact get(String key) {
      return facts.stream().filter(f -> f.key().equals(key)).findFirst().orElse(null);
    }

    /** "Field: value" lines for every filled field. */
    public String asText() {
      StringBuilder sb = new StringBuilder();
      for (Fact f : facts) {
        if (!f.empty()) {
          sb.append(f.label()).append(": ").append(f.display()).append('\n');
        }
      }
      for (Mac m : macs) {
        sb.append("MAC ").append(m.iface()).append(": ").append(m.mac()).append('\n');
      }
      return sb.toString().stripTrailing();
    }

    /** Raw values as a JSON object (codes, not labels). */
    public String asJson() {
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("id", item.id().toString());
      for (Fact f : facts) {
        if (f.raw() != null && !"".equals(f.raw())) {
          out.put(f.key(), f.raw());
        }
      }
      if (!macs.isEmpty()) {
        Map<String, String> m = new LinkedHashMap<>();
        macs.forEach(x -> m.put(x.iface(), x.mac()));
        out.put("macs", m);
      }
      return dev.homelabinv.core.util.Json.write(out);
    }
  }

  private final Database db;

  public ItemFacts(Database db) {
    this.db = db;
  }

  public Facts of(UUID itemId) {
    return db.jdbi().withHandle(h -> of(h, new ItemDao(h).findById(itemId).orElseThrow()));
  }

  public List<Facts> of(List<UUID> ids) {
    return db.jdbi()
        .withHandle(
            h -> {
              List<Facts> out = new ArrayList<>();
              for (UUID id : ids) {
                new ItemDao(h).findById(id).ifPresent(i -> out.add(of(h, i)));
              }
              return out;
            });
  }

  static Facts of(Handle h, Item i) {
    Map<String, String> v = CsvService.values(h, i);
    List<Fact> f = new ArrayList<>();
    f.add(new Fact("asset_tag", "Asset tag", i.assetTag(), i.assetTag()));
    f.add(text("name", "Name", i.name()));
    f.add(text("serial_number", "Serial number", i.serialNumber()));
    f.add(text("model", "Model", i.model()));
    f.add(text("manufacturer", "Manufacturer", v.get("manufacturer")));
    f.add(text("part_number", "Part number", i.partNumber()));
    f.add(text("hostname", "Hostname", i.hostname()));
    f.add(text("primary_ip", "IP", i.primaryIp()));
    f.add(text("location_code", "Location code", v.get("location_code")));
    String path = "";
    if (i.locationId() != null) {
      List<String> names = new ArrayList<>();
      for (Location l :
          LocationService.breadcrumb(
              h,
              h.attach(dev.homelabinv.core.repo.LocationDao.class)
                  .findAnyById(i.locationId())
                  .orElseThrow())) {
        names.add(l.name());
      }
      path = String.join(" › ", names);
    }
    f.add(text("location_path", "Location path", path));
    f.add(new Fact("status", "Status", Labels.of(i.status()), i.status().db()));
    f.add(
        new Fact(
            "condition",
            "Condition",
            i.condition() == null ? "" : Labels.of(i.condition()),
            i.condition() == null ? null : i.condition().db()));
    String cat = v.get("category");
    String types = v.get("types").replace(";", ", ");
    f.add(
        new Fact(
            "category",
            "Category and type",
            types.isEmpty() ? cat : cat + " · " + types,
            types.isEmpty() ? cat : cat + " · " + types));
    f.add(text("purchase_date", "Purchase date", v.get("purchase_date")));
    String price = v.get("price");
    f.add(
        new Fact(
            "price",
            "Price",
            price.isEmpty()
                ? ""
                : price + (v.get("currency").isEmpty() ? "" : " " + v.get("currency")),
            price.isEmpty() ? null : new java.math.BigDecimal(price)));
    String warranty = "";
    if (!v.get("purchase_date").isEmpty() && !v.get("warranty_months").isEmpty()) {
      warranty =
          LocalDate.parse(v.get("purchase_date"))
              .plusMonths(Integer.parseInt(v.get("warranty_months")))
              .toString();
    }
    f.add(text("warranty_end", "Warranty end", warranty));
    f.add(text("tags", "Tags", v.get("tags").replace(";", ", ")));
    if (i.custom() != null && !i.custom().isEmpty()) {
      Map<String, String> labels = new LinkedHashMap<>();
      for (CustomFieldDef d : CategoryService.fields(h, i.categoryId())) {
        labels.put(
            d.key(),
            d.label() + (d.unit() == null || d.unit().isBlank() ? "" : " (" + d.unit() + ")"));
      }
      for (String k : labels.keySet()) {
        if (i.custom().containsKey(k)) {
          Object val = i.custom().get(k);
          f.add(new Fact("custom." + k, labels.get(k), CsvService.cell(val), val));
        }
      }
      for (var e : i.custom().entrySet()) {
        if (!labels.containsKey(e.getKey()) && !e.getKey().startsWith("_")) {
          f.add(
              new Fact(
                  "custom." + e.getKey(),
                  Labels.humanize(e.getKey()),
                  CsvService.cell(e.getValue()),
                  e.getValue()));
        }
      }
    }
    List<Mac> macs =
        h.createQuery(
                "SELECT name, mac FROM interfaces WHERE item_id = :i AND mac IS NOT NULL ORDER BY name")
            .bind("i", i.id())
            .map((rs, c) -> new Mac(rs.getString(1), rs.getString(2)))
            .list();
    return new Facts(i, List.copyOf(f), macs);
  }

  private static Fact text(String key, String label, String value) {
    String s = value == null ? "" : value;
    return new Fact(key, label, s, s.isEmpty() ? null : s);
  }
}
