package dev.homelabinv.core.domain;

import java.util.Locale;
import java.util.UUID;

/**
 * FIXES F-04: a kind of link between two items. A symmetric type reads the same from either item; a
 * one-way type has a name for each side ("Accessory of" / "Accessories").
 */
public record LinkType(
    UUID id,
    String code,
    String nameForward,
    String nameReverse,
    boolean symmetric,
    Together moveTogether,
    Together statusTogether,
    boolean printTogether,
    int sortOrder,
    int version) {

  /** What happens to linked items when one moves or changes status. */
  public enum Together {
    NEVER,
    /** Offered with the checkbox ticked. */
    ASK_ON,
    /** Offered, not ticked. */
    ASK_OFF,
    /** Done without asking, listed in the result. */
    ALWAYS;

    public String db() {
      return name().toLowerCase(Locale.ROOT);
    }

    public static Together parse(String s) {
      return valueOf(s.trim().toUpperCase(Locale.ROOT));
    }

    public boolean offered() {
      return this != NEVER;
    }

    public boolean ticked() {
      return this == ASK_ON || this == ALWAYS;
    }
  }

  /** The name as seen from the A side ({@code fromA}) or the B side. */
  public String nameFrom(boolean fromA) {
    return symmetric || fromA ? nameForward : nameReverse;
  }
}
