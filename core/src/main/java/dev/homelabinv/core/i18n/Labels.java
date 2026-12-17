package dev.homelabinv.core.i18n;

import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.domain.RackNumbering;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.domain.VendorKind;
import dev.homelabinv.core.scan.ScanProcessor;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.ResourceBundle;

/**
 * Readable names for stored codes (FIXES F-16): {@code in_stock} → "In stock". Backed by {@code
 * messages.properties}; a {@code messages_pl.properties} can add Polish without code changes. No
 * code is shown to the user; {@code --json} output keeps the codes.
 */
public final class Labels {
  /** The enums whose values users see, by message kind. Every value needs an entry (tested). */
  public static final Map<String, Class<? extends Enum<?>>> ENUMS = new LinkedHashMap<>();

  static {
    ENUMS.put("status", Status.class);
    ENUMS.put("location_type", LocationType.class);
    ENUMS.put("rack_numbering", RackNumbering.class);
    ENUMS.put("rack_face", RackFace.class);
    ENUMS.put("role", Role.class);
    ENUMS.put("field_type", FieldType.class);
    ENUMS.put("vendor_kind", VendorKind.class);
    ENUMS.put("source", Source.class);
    ENUMS.put("scan_mode", ScanProcessor.Mode.class);
  }

  private static final Map<Class<?>, String> KIND_OF = new LinkedHashMap<>();

  static {
    ENUMS.forEach((k, c) -> KIND_OF.put(c, k));
  }

  private static volatile ResourceBundle bundle = load(Locale.getDefault());

  private Labels() {}

  static ResourceBundle load(Locale l) {
    try {
      return ResourceBundle.getBundle("messages", l);
    } catch (MissingResourceException e) {
      return ResourceBundle.getBundle("messages", Locale.ROOT);
    }
  }

  /** Tests and the CLI's --lang (later): switch the language. */
  public static void locale(Locale l) {
    bundle = load(l);
  }

  /** The readable name of an enum value; {@code null} gives "". */
  public static String of(Enum<?> e) {
    if (e == null) {
      return "";
    }
    String kind = KIND_OF.get(e.getDeclaringClass());
    String code = e.name().toLowerCase(Locale.ROOT);
    return kind == null ? humanize(code) : of(kind, code);
  }

  /** FIXES F-03: a condition's label from the conditions table (cached), else the bundle. */
  public static String of(Condition c) {
    return c == null ? "" : of("condition", c.code());
  }

  /** The readable name of a string code of {@code kind} ("history_action", "status_change"). */
  public static String of(String kind, String code) {
    if (code == null || code.isBlank()) {
      return "";
    }
    if (kind.equals("condition")) {
      var d = dev.homelabinv.core.domain.ConditionDef.of(new Condition(code.trim()));
      if (d != null) {
        return d.label();
      }
    }
    String key = kind + "." + code.trim().toLowerCase(Locale.ROOT);
    if (bundle.containsKey(key)) {
      return bundle.getString(key);
    }
    return humanize(code);
  }

  /** True when {@code kind.code} has an entry (the F-16 test). */
  public static boolean has(String kind, String code) {
    return bundle.containsKey(kind + "." + code);
  }

  /** Fallback for a code without an entry: "power_on" → "Power on", never an underscore. */
  public static String humanize(String code) {
    String s = code.trim().replace('_', ' ').replace('-', ' ');
    return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  /**
   * Parses user input for an enum: the code ({@code in_stock}) or the readable name ("in stock",
   * "In use"), case-insensitive. Returns {@code null} when nothing matches.
   */
  public static <E extends Enum<E>> E parse(Class<E> type, String input) {
    if (input == null || input.isBlank()) {
      return null;
    }
    String in = input.trim().replace('"', ' ').trim();
    String norm = in.toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
    for (E e : type.getEnumConstants()) {
      if (e.name().toLowerCase(Locale.ROOT).equals(norm) || of(e).equalsIgnoreCase(in)) {
        return e;
      }
    }
    return null;
  }

  /** All values of {@code type} with their names, in declaration order (for pickers and docs). */
  public static <E extends Enum<E>> List<String> names(Class<E> type) {
    return java.util.Arrays.stream(type.getEnumConstants()).map(Labels::of).toList();
  }
}
