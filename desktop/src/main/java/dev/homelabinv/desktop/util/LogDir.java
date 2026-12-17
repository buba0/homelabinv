package dev.homelabinv.desktop.util;

import dev.homelabinv.core.config.AppConfig;
import java.nio.file.Path;

/** The desktop app's log folder: {@code logs/} next to the config file (SPEC-MENUS 3.10). */
public final class LogDir {
  private LogDir() {}

  public static Path path() {
    return AppConfig.defaultPath().toAbsolutePath().getParent().resolve("logs");
  }

  /** Sets {@code hlinv.log.dir} for logback unless already set. Call before the first logger. */
  public static void init() {
    if (System.getProperty("hlinv.log.dir") == null) {
      System.setProperty("hlinv.log.dir", path().toString());
    }
  }
}
