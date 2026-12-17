package dev.homelabinv.core.domain;

import java.util.List;
import java.util.Locale;

/**
 * An item condition, by its code (FIXES F-03: conditions are a table users can extend, so this is
 * no longer an enum). The six seeded ones keep constants; labels, colours and "counts as faulty"
 * come from {@link ConditionDef} rows, cached in {@link ConditionDef#catalog()}.
 */
public record Condition(String code) {
  public static final Condition NEW = new Condition("new");
  public static final Condition LIKE_NEW = new Condition("like_new");
  public static final Condition GOOD = new Condition("good");
  public static final Condition WORN = new Condition("worn");
  public static final Condition FAULTY = new Condition("faulty");
  public static final Condition FOR_PARTS = new Condition("for_parts");

  /** The seeded conditions, which back the older {@code item_condition} column. */
  public static final List<Condition> SEEDED =
      List.of(NEW, LIKE_NEW, GOOD, WORN, FAULTY, FOR_PARTS);

  public Condition {
    if (code == null || code.isBlank()) {
      throw new IllegalArgumentException("Empty condition");
    }
  }

  public String db() {
    return code;
  }

  @Override
  public String toString() {
    return code;
  }

  public static Condition fromDb(String s) {
    return s == null || s.isBlank() ? null : new Condition(s);
  }

  /**
   * The code a typed condition stands for: "Like new" and "like-new" give like_new. Whether it
   * exists is checked by the service against the table.
   */
  public static Condition parse(String s) {
    if (s == null || s.isBlank()) {
      throw new IllegalArgumentException("Empty condition");
    }
    return new Condition(slug(s));
  }

  /** "Cosmetic damage" → cosmetic_damage. */
  public static String slug(String s) {
    return s.trim()
        .toLowerCase(Locale.ROOT)
        .replaceAll("[^\\p{L}\\p{N}]+", "_")
        .replaceAll("^_+|_+$", "");
  }
}
