package dev.homelabinv.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.search.ItemRow;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import picocli.CommandLine;

/** Output helpers: aligned tables, status colours, JSON with database column names (SPEC 11.1). */
public final class Out {
  public static final ObjectMapper JSON =
      new ObjectMapper()
          .findAndRegisterModules()
          .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

  public static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

  private Out() {}

  public static String json(Object o) {
    try {
      return JSON.writeValueAsString(o);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  /** ANSI colour for a status chip in the terminal. */
  public static String status(CommandLine.Help.Ansi ansi, Status s) {
    String c =
        switch (s.colourName()) {
          case "green" -> "green";
          case "blue", "sky" -> "blue";
          case "teal" -> "cyan";
          case "amber", "orange", "yellow" -> "yellow";
          case "red" -> "red";
          case "pink", "violet" -> "magenta";
          default -> "white";
        };
    return ansi.string(
        "@|fg(" + c + ") " + dev.homelabinv.core.i18n.Labels.of(s) + "|@"); // FIXES F-16
  }

  /** Prints rows as left-aligned columns; ANSI codes don't count towards width. */
  public static void table(PrintWriter out, List<String> headers, List<List<String>> rows) {
    int[] w = new int[headers.size()];
    for (int i = 0; i < headers.size(); i++) {
      w[i] = headers.get(i).length();
    }
    for (List<String> r : rows) {
      for (int i = 0; i < r.size(); i++) {
        w[i] = Math.max(w[i], visible(r.get(i)));
      }
    }
    out.println(line(headers, w));
    for (List<String> r : rows) {
      out.println(line(r, w));
    }
  }

  private static String line(List<String> cells, int[] w) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < cells.size(); i++) {
      String c = cells.get(i) == null ? "" : cells.get(i);
      sb.append(c);
      if (i < cells.size() - 1) {
        sb.append(" ".repeat(w[i] - visible(c) + 2));
      }
    }
    return sb.toString().stripTrailing();
  }

  static int visible(String s) {
    return s == null ? 0 : s.replaceAll("\u001B\\[[;\\d]*m", "").length();
  }

  public static String nz(Object o) {
    return o == null
        ? ""
        : o instanceof BigDecimal d ? d.stripTrailingZeros().toPlainString() : o.toString();
  }

  /** Item as JSON-ready map with database column names. */
  public static Map<String, Object> item(Item i) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", i.id().toString());
    m.put("asset_tag", i.assetTag());
    m.put("name", i.name());
    m.put("category_id", str(i.categoryId()));
    m.put("manufacturer_id", str(i.manufacturerId()));
    m.put("model", i.model());
    m.put("part_number", i.partNumber());
    m.put("serial_number", i.serialNumber());
    m.put("status", i.status().db());
    m.put("item_condition", i.condition().db());
    m.put("location_id", str(i.locationId()));
    m.put("rack_u_start", i.rackUStart());
    m.put("rack_u_height", i.rackUHeight());
    m.put("rack_face", i.rackFace().db());
    m.put("parent_id", str(i.parentId()));
    m.put("slot", i.slot());
    m.put("quantity", i.quantity());
    m.put("unit", i.unit());
    m.put("is_consumable", i.consumable());
    m.put("min_quantity", i.minQuantity());
    m.put("hostname", i.hostname());
    m.put("primary_ip", i.primaryIp());
    m.put("os", i.os());
    m.put("firmware", i.firmware());
    m.put("power_draw_w", i.powerDrawW());
    m.put("custom", i.custom());
    m.put("description", i.description());
    m.put("external_url", i.externalUrl());
    m.put("archived", i.archived());
    m.put("created_at", i.createdAt() == null ? null : i.createdAt().toString());
    m.put("updated_at", i.updatedAt() == null ? null : i.updatedAt().toString());
    m.put("version", i.version());
    return m;
  }

  public static Map<String, Object> row(ItemRow r) {
    Map<String, Object> m = item(r.item());
    m.put("category", r.categoryName());
    m.put("location_code", r.locationCode());
    m.put("manufacturer", r.manufacturerName());
    m.put("parent_tag", r.parentTag());
    return m;
  }

  public static List<String> itemCells(CommandLine.Help.Ansi ansi, ItemRow r) {
    Item i = r.item();
    List<String> c = new ArrayList<>();
    c.add(i.assetTag());
    c.add(i.name());
    c.add(nz(r.categoryName()));
    c.add(status(ansi, i.status()));
    c.add(
        nz(r.locationCode())
            + (i.racked() ? " U" + i.rackUStart() : "")
            + (r.parentTag() != null ? " in " + r.parentTag() : ""));
    c.add(nz(i.serialNumber()));
    return c;
  }

  private static String str(Object o) {
    return o == null ? null : o.toString();
  }
}
