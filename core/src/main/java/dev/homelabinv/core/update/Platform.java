package dev.homelabinv.core.update;

import java.util.Locale;

/** os/arch normalisation for picking a manifest asset (SPEC-UPDATE 3.3 rule 3). */
public record Platform(String os, String arch) {
  public static Platform current() {
    return of(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
  }

  public static Platform of(String osName, String osArch) {
    return new Platform(os(osName), arch(osArch));
  }

  static String os(String name) {
    String n = name.toLowerCase(Locale.ROOT);
    if (n.startsWith("windows")) {
      return "windows";
    }
    if (n.startsWith("mac") || n.contains("darwin") || n.contains("os x")) {
      return "macos";
    }
    if (n.contains("linux")) {
      return "linux";
    }
    return n.replaceAll("\\s+", "");
  }

  static String arch(String a) {
    String n = a.toLowerCase(Locale.ROOT);
    return switch (n) {
      case "amd64", "x86_64", "x64", "x86-64" -> "x64";
      case "aarch64", "arm64" -> "aarch64";
      default -> n;
    };
  }

  /** {@code linux x64}, for the User-Agent. */
  @Override
  public String toString() {
    return os + " " + arch;
  }
}
