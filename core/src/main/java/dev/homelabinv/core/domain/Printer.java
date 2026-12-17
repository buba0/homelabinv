package dev.homelabinv.core.domain;

import java.util.Map;
import java.util.UUID;

/** A printer row (SPEC 2.12, 6.3). {@code settings}: darkness, speed, offsets, head_dots. */
public record Printer(
    UUID id,
    String name,
    String driver,
    String connection,
    String model,
    String media,
    int dpi,
    String agentName,
    boolean isDefault,
    Map<String, Object> settings,
    int version) {
  /** The printer family whose templates fit it. */
  public String family() {
    return switch (driver) {
      case "dymo_lm" -> "dymo_d1";
      case "zpl" -> "zebra";
      case "pdf" -> "sheet";
      default -> media != null && media.startsWith("d1_") ? "dymo_d1" : "zebra";
    };
  }

  /** Whether a job must go through an agent (USB printer on another machine). */
  public boolean viaAgent() {
    return agentName != null && !agentName.isBlank();
  }

  public int setting(String key, int def) {
    Object v = settings == null ? null : settings.get(key);
    return v instanceof Number n ? n.intValue() : def;
  }

  public String settingText(String key, String def) {
    Object v = settings == null ? null : settings.get(key);
    return v == null ? def : v.toString();
  }

  /** Print head height in dots for a DYMO tape (SPEC 6.3), e.g. d1_12 → 64. */
  @SuppressWarnings("unchecked")
  public int headDots(String media) {
    Object hd = settings == null ? null : settings.get("head_dots");
    if (hd instanceof Map<?, ?> m && m.get(media) instanceof Number n) {
      return n.intValue();
    }
    return switch (media == null ? "" : media) {
      case "d1_9" -> 48;
      case "d1_6" -> 32;
      default -> 64;
    };
  }
}
