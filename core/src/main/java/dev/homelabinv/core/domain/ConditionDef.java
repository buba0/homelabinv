package dev.homelabinv.core.domain;

import java.util.List;
import java.util.UUID;

/** A row of the conditions table (FIXES F-03). */
public record ConditionDef(
    UUID id,
    String code,
    String label,
    String color,
    int sortOrder,
    boolean faulty,
    boolean isDefault,
    boolean active,
    String legacyCode) {

  public Condition condition() {
    return new Condition(code);
  }

  public boolean seeded() {
    return Condition.SEEDED.contains(condition());
  }

  private static volatile List<ConditionDef> catalog = List.of();

  /** The last list loaded in this process, for labels and colours where no database is at hand. */
  public static List<ConditionDef> catalog() {
    return catalog;
  }

  public static void catalog(List<ConditionDef> all) {
    catalog = List.copyOf(all);
  }

  /** The cached row for {@code c}, or null. */
  public static ConditionDef of(Condition c) {
    if (c == null) {
      return null;
    }
    for (ConditionDef d : catalog) {
      if (d.code().equals(c.code())) {
        return d;
      }
    }
    return null;
  }
}
