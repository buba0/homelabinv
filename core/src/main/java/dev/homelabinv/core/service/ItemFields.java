package dev.homelabinv.core.service;

import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.util.IpAddresses;
import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Plain item columns that forms and {@code inv edit --set} may change, their aliases and checks
 * (SPEC 2.1). Status, location, parent, rack position and quantity have their own service methods.
 */
public final class ItemFields {
  /** Columns {@link ItemService#update} accepts. */
  public static final Set<String> EDITABLE =
      Set.of(
          "name",
          "category_id",
          "manufacturer_id",
          "model",
          "part_number",
          "serial_number",
          "item_condition",
          "slot",
          "rack_face",
          "unit",
          "min_quantity",
          "hostname",
          "primary_ip",
          "os",
          "firmware",
          "power_draw_w",
          "description",
          "external_url",
          "types");

  private static final Map<String, String> ALIASES =
      Map.ofEntries(
          Map.entry("serial", "serial_number"),
          Map.entry("sn", "serial_number"),
          Map.entry("condition", "item_condition"),
          Map.entry("cond", "item_condition"),
          Map.entry("ip", "primary_ip"),
          Map.entry("category", "category_id"),
          Map.entry("cat", "category_id"),
          Map.entry("manufacturer", "manufacturer_id"),
          Map.entry("mfr", "manufacturer_id"),
          Map.entry("pn", "part_number"),
          Map.entry("part", "part_number"),
          Map.entry("watts", "power_draw_w"),
          Map.entry("power", "power_draw_w"),
          Map.entry("url", "external_url"),
          Map.entry("face", "rack_face"),
          Map.entry("min", "min_quantity"),
          Map.entry("location", "location_id"),
          Map.entry("loc", "location_id"),
          Map.entry("parent", "parent_id"));

  private static final Pattern HOSTNAME =
      Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9.-]{0,61}[A-Za-z0-9])?$");

  private ItemFields() {}

  /** Column name for a user-typed key ("serial" → serial_number). */
  public static String column(String key) {
    String k = key.trim().toLowerCase(Locale.ROOT).replace('-', '_');
    return ALIASES.getOrDefault(k, k);
  }

  /**
   * Checks and converts one value. Strings are trimmed and blank becomes null. Reference columns
   * (category, manufacturer, location, parent) are returned as given: UUID or text for the service
   * to resolve.
   */
  public static Object normalise(String column, Object raw) {
    Object v = raw instanceof String s ? (s.isBlank() ? null : s.trim()) : raw;
    try {
      return switch (column) {
        case "name" -> {
          String s = text(v, 120, column);
          if (s == null) {
            throw new ValidationException("name_required", "name", "Name is required.");
          }
          yield s;
        }
        case "model", "firmware" -> text(v, 120, column);
        case "part_number", "serial_number", "os" -> text(v, column.equals("os") ? 80 : 80, column);
        case "slot" -> text(v, 40, column);
        case "unit" -> {
          String s = text(v, 10, column);
          yield s == null ? "pcs" : s;
        }
        case "hostname" -> {
          String s = text(v, 63, column);
          if (s != null && !HOSTNAME.matcher(s).matches()) {
            throw new ValidationException(
                "hostname_invalid", column, "Hostname: letters, digits, '-' and '.' only.");
          }
          yield s;
        }
        case "primary_ip" -> {
          String s = text(v, 45, column);
          if (s != null && !IpAddresses.valid(s)) {
            throw new ValidationException(
                "ip_invalid", column, "Not an IPv4 or IPv6 address: " + s);
          }
          yield s;
        }
        case "external_url" -> {
          String s = text(v, 500, column);
          if (s != null) {
            URI u = URI.create(s);
            if (u.getScheme() == null
                || !u.getScheme().toLowerCase(Locale.ROOT).startsWith("http")) {
              throw new ValidationException(
                  "url_invalid", column, "Use an http:// or https:// link.");
            }
          }
          yield s;
        }
        case "description" -> text(v, 50_000, column);
        case "power_draw_w" -> {
          Integer i = integer(v);
          if (i != null && (i < 0 || i > 65535)) {
            throw new ValidationException("power_invalid", column, "Watts: 0–65535.");
          }
          yield i;
        }
        case "rack_u_start", "rack_u_height" -> {
          Integer i = integer(v);
          if (i != null && (i < 1 || i > 60)) {
            throw new ValidationException("rack_u_invalid", column, "Rack U: 1–60.");
          }
          yield i;
        }
        case "min_quantity", "quantity" -> {
          BigDecimal d = decimal(v);
          if (d != null && d.signum() < 0) {
            throw new ValidationException("quantity_negative", column, "Must not be negative.");
          }
          yield d;
        }
        // FIXES F-03: the code a typed condition stands for; the service checks it exists
        case "item_condition" ->
            v == null ? null : v instanceof Condition c ? c : Condition.parse(v.toString());
        case "rack_face" ->
            v == null ? RackFace.FRONT : v instanceof RackFace f ? f : RackFace.parse(v.toString());
        case "status" ->
            v == null ? null : v instanceof Status st ? st : Status.parse(v.toString());
        case "is_consumable" -> v == null ? null : v instanceof Boolean b ? b : bool(v.toString());
        case "asset_tag" -> text(v, 20, column);
        case "types" -> typeNames(v);
        case "category_id", "manufacturer_id", "location_id", "parent_id" -> v;
        case "sold_date" ->
            v == null ? null : v instanceof LocalDate d ? d : LocalDate.parse(v.toString());
        default ->
            throw new ValidationException(
                "field_unknown", column, "Unknown field '" + column + "'. Fields: " + known());
      };
    } catch (IllegalArgumentException | java.time.DateTimeException e) {
      throw new ValidationException(column + "_invalid", column, e.getMessage());
    }
  }

  /** Normalises a whole map, resolving aliases. */
  public static Map<String, Object> normaliseAll(Map<String, ?> raw) {
    Map<String, Object> out = new LinkedHashMap<>();
    raw.forEach(
        (k, v) -> {
          String c = column(k);
          out.put(c, normalise(c, v));
        });
    return out;
  }

  public static String known() {
    return String.join(", ", List.copyOf(new java.util.TreeSet<>(EDITABLE)));
  }

  private static String text(Object v, int max, String column) {
    if (v == null) {
      return null;
    }
    String s = v.toString().trim();
    if (s.isEmpty()) {
      return null;
    }
    if (s.length() > max) {
      throw new ValidationException(
          column + "_too_long", column, column + ": max " + max + " characters.");
    }
    return s;
  }

  private static Integer integer(Object v) {
    if (v == null) {
      return null;
    }
    if (v instanceof Number n) {
      return n.intValue();
    }
    try {
      return Integer.valueOf(v.toString().trim());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Not a whole number: " + v, e);
    }
  }

  private static BigDecimal decimal(Object v) {
    if (v == null) {
      return null;
    }
    if (v instanceof BigDecimal d) {
      return d;
    }
    if (v instanceof Number n) {
      return new BigDecimal(n.toString());
    }
    try {
      return new BigDecimal(v.toString().trim().replace(',', '.'));
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("Not a number: " + v, e);
    }
  }

  private static boolean bool(String s) {
    return switch (s.trim().toLowerCase(Locale.ROOT)) {
      case "true", "yes", "1", "y" -> true;
      case "false", "no", "0", "n" -> false;
      default -> throw new IllegalArgumentException("use yes or no");
    };
  }

  /** UUID from a value that may already be one. */
  static UUID uuidOrNull(Object v) {
    if (v instanceof UUID u) {
      return u;
    }
    if (v instanceof String s) {
      try {
        return UUID.fromString(s);
      } catch (IllegalArgumentException e) {
        return null;
      }
    }
    return null;
  }

  /** FIXES F-02: type names from a list or "Label;Laser" / "Label, Laser" text. */
  static List<String> typeNames(Object v) {
    List<String> out = new java.util.ArrayList<>();
    if (v == null) {
      return out;
    }
    Iterable<?> parts =
        v instanceof Iterable<?> it ? it : java.util.Arrays.asList(v.toString().split("[;,]"));
    for (Object p : parts) {
      String s = p == null ? "" : p.toString().trim();
      if (!s.isEmpty() && out.stream().noneMatch(x -> x.equalsIgnoreCase(s))) {
        out.add(s);
      }
    }
    return out;
  }
}
