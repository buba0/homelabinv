package dev.homelabinv.core.service;

import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.util.Bytes;
import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * Validates and converts custom field values against the category's definitions (SPEC 2.3). Input
 * values may be strings (CLI, forms) or already typed; output is JSON-ready: text → String, int and
 * bytes → Long, decimal → BigDecimal, bool → Boolean, date → ISO String, multi_select →
 * List&lt;String&gt;, item_ref → item id String.
 */
public final class CustomFields {
  private CustomFields() {}

  /**
   * Applies {@code changes} on top of {@code current}. A null or blank value removes the key.
   *
   * @param requireAll check required fields (create, or category change)
   * @param itemRef turns user input (asset tag, id) into an item id
   */
  public static Map<String, Object> apply(
      Collection<CustomFieldDef> defs,
      Map<String, Object> current,
      Map<String, ?> changes,
      boolean requireAll,
      Function<String, Optional<UUID>> itemRef) {
    Map<String, CustomFieldDef> byKey = new LinkedHashMap<>();
    defs.forEach(d -> byKey.put(d.key(), d));
    Map<String, Object> out = new LinkedHashMap<>(current == null ? Map.of() : current);
    if (changes != null) {
      for (Map.Entry<String, ?> e : changes.entrySet()) {
        if (EXTRA.equals(e.getKey())) {
          List<Map<String, Object>> extra = extra(e.getValue(), itemRef);
          if (extra.isEmpty()) {
            out.remove(EXTRA);
          } else {
            out.put(EXTRA, extra);
          }
          continue;
        }
        CustomFieldDef d = byKey.get(e.getKey());
        if (d == null) {
          throw new ValidationException(
              "custom_field_unknown",
              "custom." + e.getKey(),
              "Unknown field '"
                  + e.getKey()
                  + "' for this category"
                  + (byKey.isEmpty()
                      ? ""
                      : " (fields: " + String.join(", ", byKey.keySet()) + ")"));
        }
        Object v = e.getValue();
        if (v == null || (v instanceof String s && s.isBlank())) {
          out.remove(d.key());
        } else {
          Object nv = convert(d, v, itemRef);
          Object cur = out.get(d.key());
          boolean sameNumber =
              cur instanceof Number a
                  && nv instanceof Number b
                  && new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
          if (!sameNumber) {
            out.put(d.key(), nv);
          }
        }
      }
    }
    if (requireAll) {
      List<String> missing = new ArrayList<>();
      for (CustomFieldDef d : defs) {
        if (d.required() && !out.containsKey(d.key())) {
          missing.add(d.label());
        }
      }
      if (!missing.isEmpty()) {
        throw new ValidationException(
            "custom_field_required", "custom", "Required: " + String.join(", ", missing));
      }
    }
    return out;
  }

  /**
   * Key in {@code items.custom} for fields on one item only (FIXES B-04): a list of {@code
   * {"label": "Firmware date", "type": "date", "value": "2026-03-01"}}.
   */
  public static final String EXTRA = "_extra";

  /** Types a one-off field may have (no options, no item references). */
  static final java.util.Set<FieldType> EXTRA_TYPES =
      java.util.EnumSet.of(
          FieldType.TEXT,
          FieldType.LONG_TEXT,
          FieldType.INT,
          FieldType.DECIMAL,
          FieldType.BOOL,
          FieldType.DATE,
          FieldType.URL,
          FieldType.BYTES);

  /** Validates and normalises the one-off fields; empty values are dropped. */
  @SuppressWarnings("unchecked")
  static List<Map<String, Object>> extra(Object v, Function<String, Optional<UUID>> itemRef) {
    List<Map<String, Object>> out = new ArrayList<>();
    if (v == null) {
      return out;
    }
    if (!(v instanceof List<?> list)) {
      throw new ValidationException(
          "custom_field_invalid", "custom." + EXTRA, "Item fields must be a list");
    }
    java.util.Set<String> labels = new java.util.HashSet<>();
    for (Object o : list) {
      if (!(o instanceof Map<?, ?> m)) {
        throw new ValidationException(
            "custom_field_invalid", "custom." + EXTRA, "Each item field needs a label and a type");
      }
      String label = m.get("label") == null ? "" : m.get("label").toString().trim();
      if (label.isEmpty() || label.length() > 80) {
        throw new ValidationException(
            "custom_field_invalid",
            "custom." + EXTRA,
            "An item field needs a label (1–80 characters)");
      }
      if (!labels.add(label.toLowerCase(java.util.Locale.ROOT))) {
        throw new ValidationException(
            "custom_field_invalid", "custom." + EXTRA, "Two item fields are called " + label);
      }
      FieldType type;
      try {
        type = FieldType.valueOf(String.valueOf(m.get("type")).toUpperCase(java.util.Locale.ROOT));
      } catch (IllegalArgumentException e) {
        type = null;
      }
      if (type == null || !EXTRA_TYPES.contains(type)) {
        throw new ValidationException(
            "custom_field_invalid",
            "custom." + EXTRA,
            label + ": this field type can't be used here");
      }
      Object value = m.get("value");
      if (value == null || (value instanceof String s && s.isBlank())) {
        continue;
      }
      CustomFieldDef synthetic =
          new CustomFieldDef(
              null, null, "_extra", label, type, null, List.of(), false, false, false, 0, 0);
      Map<String, Object> f = new LinkedHashMap<>();
      f.put("label", label);
      f.put("type", type.db());
      f.put("value", convert(synthetic, value, itemRef));
      out.add(f);
    }
    return out;
  }

  /** The one-off fields stored on an item (empty when none). */
  @SuppressWarnings("unchecked")
  public static List<Map<String, Object>> extraOf(Map<String, Object> custom) {
    Object v = custom == null ? null : custom.get(EXTRA);
    return v instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
  }

  static Object convert(CustomFieldDef d, Object v, Function<String, Optional<UUID>> itemRef) {
    String field = "custom." + d.key();
    String s = v instanceof String str ? str.trim() : null;
    try {
      return switch (d.type()) {
        case TEXT -> text(d, v, 500);
        case LONG_TEXT -> text(d, v, 50_000);
        case INT ->
            v instanceof Number n && !(v instanceof BigDecimal)
                ? n.longValue()
                : Long.valueOf(s(v));
        case DECIMAL -> new BigDecimal(s(v).replace(',', '.'));
        case BOOL -> bool(v);
        case DATE -> LocalDate.parse(s(v)).toString();
        case BYTES -> v instanceof Number n ? n.longValue() : Bytes.parse(s);
        case URL -> url(s(v));
        case SELECT -> option(d, s(v));
        case MULTI_SELECT -> multi(d, v);
        case ITEM_REF ->
            itemRef
                .apply(s(v))
                .map(UUID::toString)
                .orElseThrow(
                    () ->
                        new ValidationException(
                            "custom_field_invalid", field, d.label() + ": no item " + v));
      };
    } catch (NumberFormatException | DateTimeParseException e) {
      throw new ValidationException(
          "custom_field_invalid",
          field,
          d.label() + ": '" + v + "' is not a valid " + hint(d.type()));
    } catch (IllegalArgumentException e) {
      throw new ValidationException(
          "custom_field_invalid", field, d.label() + ": " + e.getMessage());
    }
  }

  private static String s(Object v) {
    return String.valueOf(v).trim();
  }

  private static String text(CustomFieldDef d, Object v, int max) {
    String t = s(v);
    if (t.length() > max) {
      throw new IllegalArgumentException("max " + max + " characters");
    }
    return t;
  }

  private static Boolean bool(Object v) {
    if (v instanceof Boolean b) {
      return b;
    }
    return switch (s(v).toLowerCase(Locale.ROOT)) {
      case "true", "yes", "y", "1", "on" -> true;
      case "false", "no", "n", "0", "off" -> false;
      default -> throw new IllegalArgumentException("use yes or no");
    };
  }

  private static String url(String s) {
    URI u = URI.create(s);
    if (u.getScheme() == null
        || !(u.getScheme().equalsIgnoreCase("http") || u.getScheme().equalsIgnoreCase("https"))) {
      throw new IllegalArgumentException("needs an http:// or https:// link");
    }
    return s;
  }

  private static String option(CustomFieldDef d, String s) {
    for (String o : d.options()) {
      if (o.equalsIgnoreCase(s)) {
        return o;
      }
    }
    throw new IllegalArgumentException(
        "'" + s + "' is not one of: " + String.join(", ", d.options()));
  }

  private static List<String> multi(CustomFieldDef d, Object v) {
    List<String> raw = new ArrayList<>();
    if (v instanceof Collection<?> c) {
      c.forEach(o -> raw.add(String.valueOf(o)));
    } else {
      for (String p : s(v).split(",")) {
        if (!p.isBlank()) {
          raw.add(p.trim());
        }
      }
    }
    List<String> out = new ArrayList<>();
    for (String r : raw) {
      String o = option(d, r);
      if (!out.contains(o)) {
        out.add(o);
      }
    }
    return out;
  }

  private static String hint(FieldType t) {
    return switch (t) {
      case INT -> "whole number";
      case DECIMAL -> "number";
      case DATE -> "date (YYYY-MM-DD)";
      default -> t.db();
    };
  }
}
