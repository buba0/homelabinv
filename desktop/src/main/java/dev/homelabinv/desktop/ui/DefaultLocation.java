package dev.homelabinv.desktop.ui;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.service.LocationService.Node;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The location new items start in on this computer ({@code items.default_location} in the config
 * file), so it isn't picked every time. A location given by the screen (the location you are
 * looking at, Duplicate) still wins.
 */
public final class DefaultLocation {
  public static final String KEY = "items.default_location";

  private DefaultLocation() {}

  public static UUID id(AppConfig cfg) {
    String v = cfg.get(KEY, "").trim();
    if (v.isEmpty()) {
      return null;
    }
    try {
      return UUID.fromString(v);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /** The default among {@code locations}, or null (none set, or it was deleted). */
  public static Location find(AppConfig cfg, List<Node> locations) {
    UUID id = id(cfg);
    if (id == null || locations == null) {
      return null;
    }
    for (Node n : locations) {
      if (n.location().id().equals(id)) {
        return n.location();
      }
    }
    return null;
  }

  /** Sets ({@code null} clears) the default; a no-op without a config file. */
  public static void set(AppConfig cfg, Location l) {
    if (!cfg.fileExists()) {
      return;
    }
    Map<String, String> m = new HashMap<>();
    m.put(KEY, l == null ? null : l.id().toString());
    cfg.save(m);
  }
}
