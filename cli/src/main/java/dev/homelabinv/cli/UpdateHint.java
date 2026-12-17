package dev.homelabinv.cli;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.update.UpdateChecker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;

/**
 * Once a day at most, one stderr line when the shared cache knows a newer version (SPEC-UPDATE
 * 5.2). Checks GitHub itself only if the shared result is older than 24 h. Never with --json or
 * --quiet, and never fails the command.
 */
final class UpdateHint {
  private UpdateHint() {}

  static void maybePrint(Inv root, Database db) {
    if (root.json() || root.quiet()) {
      return;
    }
    try {
      Path cfgPath = root.config().path();
      Path stamp =
          (cfgPath == null ? Path.of(System.getProperty("user.home")) : cfgPath.getParent())
              .resolve(".update-hint");
      if (Files.exists(stamp)
          && Files.getLastModifiedTime(stamp)
              .toInstant()
              .isAfter(Instant.now().minus(Duration.ofHours(24)))) {
        return;
      }
      UpdateChecker uc = UpdateChecker.standard(db, UpdateChecker.Program.CLI);
      if (uc.running().isDev()) {
        return;
      }
      UpdateChecker.Cache c = uc.cache();
      if (c.checkedAt() == null
          || c.checkedAt().isBefore(Instant.now().minus(Duration.ofHours(24)))) {
        c = uc.check(false, null);
      }
      UpdateChecker.Offer o = uc.offer(c, Set.of());
      Files.createDirectories(stamp.getParent());
      Files.writeString(stamp, Instant.now().toString());
      if (o.available()) {
        root.spec
            .commandLine()
            .getErr()
            .println(
                "HomelabInv "
                    + o.manifest().version()
                    + " is available (you have "
                    + uc.running().version()
                    + "). Run: inv update apply");
      }
    } catch (Exception e) {
      // a hint must never break a command
    }
  }
}
