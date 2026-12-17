package dev.homelabinv.core.util;

import java.util.Locale;
import java.util.Optional;

/** MAC address normalisation to {@code aa:bb:cc:dd:ee:ff} (SPEC 2.5). */
public final class Macs {
  private Macs() {}

  /** Accepts colons, dashes, Cisco dots or bare hex. Empty if it isn't a MAC. */
  public static Optional<String> normalise(String raw) {
    if (raw == null) {
      return Optional.empty();
    }
    String t = raw.trim();
    String hex = t.replaceAll("[:\\-.\\s]", "").toLowerCase(Locale.ROOT);
    if (hex.length() != 12 || !hex.matches("[0-9a-f]{12}")) {
      return Optional.empty();
    }
    // a separator, if any, must split the hex evenly (aa:bb:.., aa-bb-.., aabb.ccdd.eeff)
    if (!t.matches(
        "(?i)[0-9a-f]{12}|([0-9a-f]{2}[:-]){5}[0-9a-f]{2}|([0-9a-f]{4}\\.){2}[0-9a-f]{4}")) {
      return Optional.empty();
    }
    StringBuilder sb = new StringBuilder(17);
    for (int i = 0; i < 12; i += 2) {
      if (i > 0) {
        sb.append(':');
      }
      sb.append(hex, i, i + 2);
    }
    return Optional.of(sb.toString());
  }
}
