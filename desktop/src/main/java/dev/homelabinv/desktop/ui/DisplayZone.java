package dev.homelabinv.desktop.ui;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.service.SettingsService;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The shared setting "Display time zone" for the desktop. Loaded after login and again whenever
 * Settings are saved, so a change shows at once (no restart).
 */
public final class DisplayZone {
  private static volatile ZoneId zone = ZoneId.systemDefault();
  private static final Map<String, DateTimeFormatter> CACHE = new ConcurrentHashMap<>();

  private DisplayZone() {}

  public static ZoneId zone() {
    return zone;
  }

  /** Reads display_timezone (falls back to this computer's zone). Safe off the EDT. */
  public static void load(Database db) {
    try {
      String id =
          db.jdbi().withHandle(h -> SettingsService.getString(h, "display_timezone", zone.getId()));
      set(ZoneId.of(id));
    } catch (RuntimeException e) {
      // keep the current zone
    }
  }

  public static void set(ZoneId z) {
    if (!z.equals(zone)) {
      zone = z;
      CACHE.clear();
    }
  }

  /** A formatter for {@code pattern} in the display zone. */
  public static DateTimeFormatter fmt(String pattern) {
    return CACHE.computeIfAbsent(pattern, p -> DateTimeFormatter.ofPattern(p).withZone(zone));
  }
}
