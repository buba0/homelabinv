package dev.homelabinv.core.update;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.db.BackupService;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.Migrator;
import dev.homelabinv.core.notify.NotificationService;
import java.nio.file.Path;
import java.time.LocalDate;
import org.jdbi.v3.core.Handle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Migration during an update (SPEC-UPDATE 6.3): one program at a time ({@code GET_LOCK}), a full
 * backup first, then Flyway with the migrate account, then a notification.
 */
public final class MigrationRunner {
  private static final Logger LOG = LoggerFactory.getLogger(MigrationRunner.class);
  static final String LOCK = "homelabinv_migrate";

  /** What happened. {@code backup} is the dump file (null if none was written). */
  public record Outcome(
      boolean migrated, boolean busy, Path backup, int from, int to, String error) {}

  private MigrationRunner() {}

  /**
   * Backs up and migrates. Returns {@code busy} when another program holds the lock; never throws
   * for a failed backup or migration (it notifies and reports instead).
   */
  public static Outcome run(
      AppConfig cfg, Database db, Path backupDir, int from, int to, String version) {
    if (cfg.migrateUser().isEmpty()) {
      return new Outcome(
          false, false, null, from, to, "No migrate account configured (db.migrate_user)");
    }
    Handle lock = db.jdbi().open();
    try {
      Integer got =
          lock.createQuery("SELECT GET_LOCK(:n, 0)").bind("n", LOCK).mapTo(Integer.class).one();
      if (got == null || got != 1) {
        return new Outcome(false, true, null, from, to, null);
      }
      Path backup;
      try {
        backup =
            new BackupService(cfg, db)
                .backup(backupDir, true, false, "pre-migrate-" + from + "-to-" + to)
                .file();
      } catch (Exception e) {
        notify(
            db,
            "update_migration_failed",
            "upd-mig-fail:" + to + ":" + LocalDate.now(),
            "Database upgrade for " + version + " not started",
            "The backup before migrating failed, so the migration did not run: " + e.getMessage());
        return new Outcome(false, false, null, from, to, "Backup failed: " + e.getMessage());
      }
      try {
        Migrator.Result r = Migrator.migrate(cfg);
        LOG.info("migrated schema {} -> {} ({})", from, to, r);
      } catch (RuntimeException e) {
        notify(
            db,
            "update_migration_failed",
            "upd-mig-fail:" + to + ":" + LocalDate.now(),
            "Database upgrade for " + version + " failed",
            "Flyway stopped: "
                + e.getMessage()
                + "\nThe schema may be half-changed. Restore the backup "
                + backup
                + " (SPEC 15.4) and fix the migration.");
        return new Outcome(false, false, backup, from, to, e.getMessage());
      }
      notify(
          db,
          "update_migrated",
          "upd-mig:" + to,
          "Database upgraded to schema " + to + " for " + version,
          "Backup taken first: " + backup);
      return new Outcome(true, false, backup, from, to, null);
    } finally {
      try {
        lock.createQuery("SELECT RELEASE_LOCK(:n)").bind("n", LOCK).mapTo(Integer.class).findOne();
      } catch (RuntimeException e) {
        LOG.debug("release lock", e);
      }
      lock.close();
    }
  }

  static void notify(Database db, String kind, String key, String title, String body) {
    try {
      db.useTransaction(h -> NotificationService.create(h, kind, key, title, body, null, null));
    } catch (RuntimeException e) {
      LOG.warn("couldn't store notification {}: {}", kind, e.getMessage());
    }
  }
}
