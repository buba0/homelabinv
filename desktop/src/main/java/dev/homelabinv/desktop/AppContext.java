package dev.homelabinv.desktop;

import dev.homelabinv.core.auth.AuthService;
import dev.homelabinv.core.auth.SessionService;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.Permissions;

/** Everything a screen needs after login. */
public record AppContext(
    AppConfig cfg,
    Database db,
    AuthService auth,
    SessionService sessions,
    AppUser user,
    SchemaState schema) {
  public Actor actor() {
    return Actor.of(user, Source.DESKTOP);
  }

  /** True when the role allows it and the schema isn't newer than the app (read-only mode). */
  public boolean can(Action action) {
    return Permissions.allowed(user.role(), action)
        && (action == Action.VIEW || action == Action.EXPORT_CSV || schema.writable());
  }
}
