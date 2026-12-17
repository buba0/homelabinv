package dev.homelabinv.core.service;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.error.PermissionDeniedException;
import java.util.Locale;

/** Role checks (SPEC 14.3). Every service method calls {@link #require} first. */
public final class Permissions {
  private Permissions() {}

  public static boolean allowed(Role role, Action action) {
    return role.ordinal() <= action.minimumRole().ordinal();
  }

  public static void require(Actor actor, Action action) {
    if (actor == null || !allowed(actor.role(), action)) {
      throw new PermissionDeniedException(
          "Your role ("
              + (actor == null ? "none" : actor.role().db())
              + ") can't do this: "
              + action.name().toLowerCase(Locale.ROOT).replace('_', ' ')
              + " needs "
              + action.minimumRole().db()
              + ".");
    }
  }
}
