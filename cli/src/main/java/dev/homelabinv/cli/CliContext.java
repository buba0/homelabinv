package dev.homelabinv.cli;

import dev.homelabinv.core.auth.AuthService;
import dev.homelabinv.core.auth.SessionService;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.DbStatusService;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.service.Actor;

/**
 * An open database for one CLI run, after the schema check (SPEC 15.5: CLI exits 4 with "inv db
 * migrate" when the database is older).
 */
public final class CliContext implements AutoCloseable {
  public final AppConfig cfg;
  public final Database db;
  public final AuthService auth;
  public final SessionService sessions;

  private CliContext(AppConfig cfg, Database db) {
    this.cfg = cfg;
    this.db = db;
    this.auth = new AuthService(db, cfg);
    this.sessions = new SessionService(db, auth);
  }

  public static CliContext open(Inv root) {
    return open(root, PoolPurpose.CLI);
  }

  public static CliContext open(Inv root, PoolPurpose purpose) {
    AppConfig cfg = root.config();
    Database db = Database.open(cfg, purpose);
    try {
      new DbStatusService(db).requireCurrent();
      UpdateHint.maybePrint(root, db);
      return new CliContext(cfg, db);
    } catch (RuntimeException e) {
      db.close();
      throw e;
    }
  }

  /**
   * The logged-in CLI user (from session.token), re-checked against the logins table and app_users.
   */
  public AppUser user() {
    return sessions.resume(cfg.get("session.token", ""));
  }

  public Actor actor() {
    return Actor.of(user(), Source.CLI);
  }

  @Override
  public void close() {
    db.close();
  }
}
