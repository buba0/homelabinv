package dev.homelabinv.desktop.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.service.Actor;
import java.util.UUID;

/**
 * The view that was open when a list's last state was saved (FILTERS 7.3: {@code "view"} in {@code
 * user_screen_prefs.last_state}), with its filter for "● Modified". Null when none was open, or it
 * was deleted or unshared since.
 */
public record LastView(ViewService.View view, FilterSpec spec) {
  private static final ObjectMapper JSON = new ObjectMapper();

  /** Reads the view id from a last-state JSON and loads the view. Call off the EDT. */
  public static LastView find(ViewService vs, Actor actor, String stateJson) {
    if (stateJson == null || stateJson.isBlank()) {
      return null;
    }
    try {
      var o = JSON.readTree(stateJson);
      if (!o.hasNonNull("view")) {
        return null;
      }
      UUID id = UUID.fromString(o.get("view").asText());
      return vs.find(actor, id).map(v -> new LastView(v, vs.spec(v))).orElse(null);
    } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
      return null;
    }
  }

  /** Records off the EDT that the user opened {@code v} (Manage Views "last used", 5.6). */
  public static void used(dev.homelabinv.desktop.AppContext ctx, ViewService.View v) {
    if (v == null) {
      return;
    }
    UUID id = v.id();
    dev.homelabinv.desktop.util.Background.run(
        () -> {
          new ViewService(ctx.db()).markUsed(ctx.actor(), id);
          return null;
        },
        x -> {},
        e -> {});
  }
}
