package dev.homelabinv.core.update;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Where the desktop app is installed and whether the updater may replace it (SPEC-UPDATE 4.2): a
 * managed layout is a writable base folder holding the app in {@code app} (Linux, Windows) or
 * {@code HomelabInv.app} (macOS). Anything else gets the manual route (4.5).
 */
public record InstallLayout(Kind kind, Path base, String appName, Path launcher) {
  public enum Kind {
    /** tar.gz / zip install in a folder the user can write: one-click updates. */
    MANAGED,
    /** .deb or .rpm in /opt: the package manager updates it. */
    DEB,
    /** MSI under Program Files (or anywhere else read-only on Windows). */
    MSI,
    /** .dmg copied into /Applications. */
    DMG,
    /** java -jar from a build or an IDE. */
    JAR
  }

  public static final String MAC_APP = "HomelabInv.app";

  public static InstallLayout detect() {
    return detect(System.getProperty("jpackage.app-path"), Platform.current().os());
  }

  /** {@code appPath} = jpackage's launcher path (null when not started by a jpackage launcher). */
  public static InstallLayout detect(String appPath, String os) {
    if (appPath == null || appPath.isBlank()) {
      return new InstallLayout(Kind.JAR, null, null, null);
    }
    Path launcher = Path.of(appPath).toAbsolutePath().normalize();
    String want = "macos".equals(os) ? MAC_APP : "app";
    Optional<Path> app = Optional.empty();
    for (Path p = launcher.getParent(); p != null; p = p.getParent()) {
      if (p.getFileName() != null && p.getFileName().toString().equals(want)) {
        app = Optional.of(p);
        break;
      }
    }
    Kind unmanaged =
        switch (os) {
          case "windows" -> Kind.MSI;
          case "macos" -> Kind.DMG;
          default -> Kind.DEB;
        };
    if (app.isEmpty() || app.get().getParent() == null) {
      return new InstallLayout(unmanaged, null, null, launcher);
    }
    Path base = app.get().getParent();
    if (!Files.isWritable(base) || !Files.isWritable(app.get())) {
      return new InstallLayout(unmanaged, base, want, launcher);
    }
    return new InstallLayout(Kind.MANAGED, base, want, launcher);
  }

  public boolean managed() {
    return kind == Kind.MANAGED;
  }

  public Path app() {
    return base.resolve(appName);
  }

  public Path appNew() {
    return base.resolve(appName + ".new");
  }

  public Path appOld() {
    return base.resolve(appName + ".old");
  }

  public Path updates() {
    return base.resolve("updates");
  }

  public Path log() {
    return base.resolve("update.log");
  }
}
