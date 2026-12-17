package dev.homelabinv.core.domain;

import java.util.Locale;

/** How a category treats a built-in item field (FIXES F-01). */
public enum FieldMode {
  SHOWN,
  REQUIRED,
  HIDDEN;

  public String db() {
    return name().toLowerCase(Locale.ROOT);
  }

  /** Null for null, blank or unknown text (treated as "inherit"). */
  public static FieldMode fromDb(String s) {
    if (s == null || s.isBlank()) {
      return null;
    }
    try {
      return valueOf(s.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      return null;
    }
  }
}
