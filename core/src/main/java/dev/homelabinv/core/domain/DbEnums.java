package dev.homelabinv.core.domain;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/** Helpers for enums mirrored from MySQL ENUM columns (lower-case names, SPEC 2). */
public final class DbEnums {
  private DbEnums() {}

  public static String db(Enum<?> e) {
    return e == null ? null : e.name().toLowerCase(Locale.ROOT);
  }

  public static <E extends Enum<E>> E fromDb(Class<E> type, String s) {
    return s == null ? null : Enum.valueOf(type, s.trim().toUpperCase(Locale.ROOT));
  }

  /** Parses user input; throws IllegalArgumentException listing the valid values. */
  public static <E extends Enum<E>> E parse(Class<E> type, String s, String what) {
    try {
      return fromDb(type, s.trim().replace('-', '_').replace(' ', '_'));
    } catch (IllegalArgumentException | NullPointerException e) {
      // FIXES F-16: the readable name works too ("In use" = deployed)
      E byName = s == null ? null : dev.homelabinv.core.i18n.Labels.parse(type, s);
      if (byName != null) {
        return byName;
      }
      throw new IllegalArgumentException("Unknown " + what + " '" + s + "' (" + names(type) + ")");
    }
  }

  public static <E extends Enum<E>> String names(Class<E> type) {
    return Arrays.stream(type.getEnumConstants())
        .map(DbEnums::db)
        .collect(Collectors.joining(", "));
  }
}
