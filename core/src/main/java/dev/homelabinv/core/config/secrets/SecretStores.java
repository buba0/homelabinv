package dev.homelabinv.core.config.secrets;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Picks the password store for a config file: {@code secrets.store = "auto"} (default) uses the OS
 * keychain when its tool is installed and falls back to {@code secrets.properties} (mode 600) next
 * to the config file when it isn't or when a write fails; {@code "keychain"} never falls back;
 * {@code "file"} never touches the keychain (headless agents, tests).
 */
public final class SecretStores {
  private static final Logger log = LoggerFactory.getLogger(SecretStores.class);

  private SecretStores() {}

  /** The store for {@code configFile} (null = none: values must come from env or the file). */
  public static SecretStore forConfig(Path configFile, String mode) {
    return forConfig(
        configFile,
        mode,
        System.getProperty("os.name", ""),
        System.getenv("PATH"),
        CommandRunner.SYSTEM);
  }

  static SecretStore forConfig(
      Path configFile, String mode, String osName, String path, CommandRunner runner) {
    if (configFile == null) {
      return null;
    }
    Path abs = configFile.toAbsolutePath().normalize();
    FileSecretStore file = new FileSecretStore(abs.resolveSibling("secrets.properties"));
    String m = mode == null ? "auto" : mode.trim().toLowerCase(Locale.ROOT);
    if (m.equals("file")) {
      return file;
    }
    Optional<OsKeychain.Kind> kind = keychainKind(osName, path);
    if (kind.isEmpty()) {
      if (m.equals("keychain")) {
        throw new SecretStoreException("No OS keychain tool found on this system");
      }
      return file;
    }
    OsKeychain os = new OsKeychain(kind.get(), scope(abs), runner);
    return m.equals("keychain") ? os : new WithFallback(os, file);
  }

  /** Which keychain this OS has, if its command-line tool is on the PATH. */
  static Optional<OsKeychain.Kind> keychainKind(String osName, String path) {
    String os = osName.toLowerCase(Locale.ROOT);
    if (os.contains("win")) {
      return onPath(path, "powershell.exe")
          ? Optional.of(OsKeychain.Kind.WINDOWS)
          : Optional.empty();
    }
    if (os.contains("mac")) {
      return onPath(path, "security") || Files.isExecutable(Path.of("/usr/bin/security"))
          ? Optional.of(OsKeychain.Kind.MACOS)
          : Optional.empty();
    }
    return onPath(path, "secret-tool") ? Optional.of(OsKeychain.Kind.LINUX) : Optional.empty();
  }

  private static boolean onPath(String path, String exe) {
    if (path == null) {
      return false;
    }
    for (String dir : path.split(File.pathSeparator)) {
      if (!dir.isBlank() && Files.isExecutable(Path.of(dir, exe))) {
        return true;
      }
    }
    return false;
  }

  /** First 12 hex digits of SHA-256 of the config path. */
  static String scope(Path configFile) {
    try {
      byte[] d =
          MessageDigest.getInstance("SHA-256")
              .digest(configFile.toString().getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(d).substring(0, 12);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Keychain first; the file when the keychain can't store or doesn't have the value. */
  static final class WithFallback implements SecretStore {
    private final SecretStore primary;
    private final FileSecretStore fallback;
    private boolean usedFallback;

    WithFallback(SecretStore primary, FileSecretStore fallback) {
      this.primary = primary;
      this.fallback = fallback;
    }

    @Override
    public Optional<String> get(String key) {
      Optional<String> v;
      try {
        v = primary.get(key);
      } catch (SecretStoreException e) {
        log.warn("{}: {}", primary.describe(), e.getMessage());
        v = Optional.empty();
      }
      return v.isPresent() ? v : fallback.get(key);
    }

    @Override
    public void put(String key, String value) {
      try {
        primary.put(key, value);
        fallback.delete(key); // an older fallback copy must not linger
        usedFallback = false;
      } catch (SecretStoreException e) {
        log.warn(
            "{} unavailable ({}); using {}",
            primary.describe(),
            e.getMessage(),
            fallback.describe());
        fallback.put(key, value);
        usedFallback = true;
      }
    }

    @Override
    public void delete(String key) {
      try {
        primary.delete(key);
      } catch (SecretStoreException e) {
        log.warn("{}: {}", primary.describe(), e.getMessage());
      }
      fallback.delete(key);
    }

    @Override
    public String describe() {
      return usedFallback ? fallback.describe() : primary.describe();
    }
  }
}
