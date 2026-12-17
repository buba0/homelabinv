package dev.homelabinv.core.domain;

import java.util.Locale;

/** HomelabInv roles (SPEC 14.3). Names match the MySQL ENUM values in lower case. */
public enum Role {
  ADMIN,
  EDITOR,
  VIEWER;

  /** Lower-case name, as stored and as shown in the UI. */
  @Override
  public String toString() {
    return db();
  }

  public String db() {
    return name().toLowerCase(Locale.ROOT);
  }

  public static Role fromDb(String s) {
    return valueOf(s.trim().toUpperCase(Locale.ROOT));
  }

  /** Parses user input such as "editor"; throws IllegalArgumentException with the valid names. */
  public static Role parse(String s) {
    try {
      return fromDb(s);
    } catch (IllegalArgumentException | NullPointerException e) {
      throw new IllegalArgumentException("Unknown role '" + s + "' (admin, editor, viewer)");
    }
  }
}
