package dev.homelabinv.core.label;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.repo.CategoryDao;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.repo.LocationDao;
import dev.homelabinv.core.repo.ManufacturerDao;
import dev.homelabinv.core.repo.PurchaseDao;
import dev.homelabinv.core.service.CategoryService;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jdbi.v3.core.Handle;

/** Builds the placeholder context for a label (SPEC 6.4 "Placeholders"). */
public final class LabelData {
  private LabelData() {}

  /** Item target. Only custom fields with show_on_label = true are exposed. */
  public static Map<String, Object> item(Handle h, Item i) {
    Map<String, Object> d = new HashMap<>();
    d.put("asset_tag", i.assetTag());
    d.put("qr", i.assetTag());
    put(d, "name", i.name());
    put(d, "model", i.model());
    put(d, "part_number", i.partNumber());
    put(d, "serial_number", i.serialNumber());
    put(d, "hostname", i.hostname());
    put(d, "primary_ip", i.primaryIp());
    d.put("status", i.status().db());
    if (i.condition() != null) {
      d.put("condition", i.condition().db());
    }
    put(d, "slot", i.slot());
    // FIXES F-02: {{ types }}
    List<String> types =
        h.attach(dev.homelabinv.core.repo.CategoryTypeDao.class).ofItem(i.id()).stream()
            .map(dev.homelabinv.core.domain.CategoryType::name)
            .toList();
    if (!types.isEmpty()) {
      d.put("types", String.join(", ", types));
    }
    Category cat = h.attach(CategoryDao.class).findById(i.categoryId()).orElse(null);
    if (cat != null) {
      d.put("category", Map.of("name", cat.name()));
      Map<String, Object> custom = new LinkedHashMap<>();
      List<CustomFieldDef> defs = CategoryService.fields(h, cat.id());
      for (CustomFieldDef f : defs) {
        Object v = i.custom() == null ? null : i.custom().get(f.key());
        if (f.showOnLabel() && v != null) {
          custom.put(f.key(), v);
        }
      }
      d.put("custom", custom);
    }
    if (i.manufacturerId() != null) {
      h.attach(ManufacturerDao.class)
          .findById(i.manufacturerId())
          .ifPresent(m -> d.put("manufacturer", Map.of("name", m.name())));
    }
    if (i.locationId() != null) {
      h.attach(LocationDao.class)
          .findById(i.locationId())
          .ifPresent(l -> d.put("location", Map.of("code", l.code(), "name", l.name())));
    }
    // FIXES F-04: {{ links.paired_with[0].asset_tag }}
    Map<String, List<Map<String, Object>>> links = new LinkedHashMap<>();
    for (var l : dev.homelabinv.core.service.LinkService.linksOf(h, i.id())) {
      links
          .computeIfAbsent(l.type().code(), k -> new java.util.ArrayList<>())
          .add(Map.of("asset_tag", l.other().assetTag(), "name", l.other().name()));
    }
    d.put("links", links);
    if (i.parentId() != null) {
      new ItemDao(h)
          .findById(i.parentId())
          .ifPresent(p -> d.put("parent", Map.of("asset_tag", p.assetTag())));
    }
    Map<String, Object> purchase = new HashMap<>();
    h.createQuery(
            "SELECT p.order_date, v.name FROM purchase_lines l JOIN purchases p ON p.id = l.purchase_id"
                + " LEFT JOIN vendors v ON v.id = p.vendor_id WHERE l.item_id = :i AND p.deleted_at IS NULL"
                + " ORDER BY p.order_date DESC LIMIT 1")
        .bind("i", i.id())
        .map(
            (rs, ctx) -> {
              java.sql.Date od = rs.getDate(1);
              if (od != null) {
                purchase.put("order_date", od.toLocalDate());
              }
              if (rs.getString(2) != null) {
                purchase.put("vendor", rs.getString(2));
              }
              return 1;
            })
        .findOne();
    if (!purchase.isEmpty()) {
      d.put("purchase", purchase);
    }
    LocalDate we = h.attach(PurchaseDao.class).warrantyEnd(i.id());
    if (we != null) {
      d.put("warranty_end", we);
    }
    return d;
  }

  /** Location target. */
  public static Map<String, Object> location(Handle h, Location l) {
    Map<String, Object> d = new HashMap<>();
    d.put("code", l.code());
    d.put("qr", l.code());
    d.put("name", l.name());
    d.put("type", l.type().db());
    d.put(
        "breadcrumb",
        String.join(
            " › ",
            dev.homelabinv.core.service.LocationService.breadcrumb(h, l).stream()
                .map(Location::name)
                .toList()));
    return d;
  }

  /** Blank pool tag. */
  public static Map<String, Object> blank(String assetTag) {
    Map<String, Object> d = new HashMap<>();
    d.put("asset_tag", assetTag);
    d.put("qr", assetTag);
    return d;
  }

  private static void put(Map<String, Object> d, String k, Object v) {
    if (v != null) {
      d.put(k, v);
    }
  }
}
