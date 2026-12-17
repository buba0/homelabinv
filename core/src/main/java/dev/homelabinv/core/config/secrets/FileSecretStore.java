package dev.homelabinv.core.config.secrets;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The fallback when no keychain works (DECISIONS 2026-12-17): {@code secrets.properties} next to
 * {@code config.toml}, created with mode 600 on Linux and macOS. On Windows it lives in the user's
 * own {@code %APPDATA%}. Not encrypted: whoever can read your home folder can read it.
 */
public final class FileSecretStore implements SecretStore {
  private static final Logger log = LoggerFactory.getLogger(FileSecretStore.class);
  private final Path file;

  public FileSecretStore(Path file) {
    this.file = file;
  }

  public Path file() {
    return file;
  }

  @Override
  public Optional<String> get(String key) {
    String v = read().getProperty(key);
    return v == null || v.isEmpty() ? Optional.empty() : Optional.of(v);
  }

  @Override
  public synchronized void put(String key, String value) {
    Properties p = read();
    p.setProperty(key, value);
    write(p);
  }

  @Override
  public synchronized void delete(String key) {
    if (Files.isRegularFile(file)) {
      Properties p = read();
      if (p.remove(key) != null) {
        write(p);
      }
    }
  }

  @Override
  public String describe() {
    return "file " + file + " (mode 600)";
  }

  private Properties read() {
    Properties p = new Properties();
    if (Files.isRegularFile(file)) {
      try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
        p.load(r);
      } catch (IOException e) {
        throw new SecretStoreException("Cannot read " + file + ": " + e.getMessage(), e);
      }
    }
    return p;
  }

  private void write(Properties p) {
    try {
      Files.createDirectories(file.toAbsolutePath().getParent());
      if (!Files.exists(file)) {
        Files.createFile(file);
      }
      try {
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
      } catch (UnsupportedOperationException ignored) {
        // Windows: %APPDATA% is private to the user already.
      }
      try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
        p.store(w, "HomelabInv passwords (no OS keychain available). Keep this file private.");
      }
      log.warn("Passwords are stored in {} because no OS keychain is available", file);
    } catch (IOException e) {
      throw new SecretStoreException("Cannot write " + file + ": " + e.getMessage(), e);
    }
  }
}
