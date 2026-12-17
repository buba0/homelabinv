package dev.homelabinv.core.update;

import dev.homelabinv.core.config.AppConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * This computer's update source from config.toml (RELEASE-PREP 4.2): {@code update.enabled}, {@code
 * update.repo} and {@code update.public_key} (a PEM file path, or the PEM text itself). Set once at
 * start-up by the desktop, the CLI and the agent; values left out fall back to the shared settings
 * ({@code update.enabled}, {@code update.repo}), then to {@link Upstream#REPO} and the key bundled
 * with the build.
 */
public final class UpdateSource {
  private static final Pattern REPO = Pattern.compile("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+");

  /** The config.toml part. Empty = not set here. */
  public record Local(
      Optional<Boolean> enabled, Optional<String> repo, Optional<String> publicKey) {
    public static final Local NONE =
        new Local(Optional.empty(), Optional.empty(), Optional.empty());
  }

  private static volatile Local local = Local.NONE;

  private UpdateSource() {}

  public static void configure(AppConfig cfg) {
    local = from(cfg);
  }

  public static void reset() {
    local = Local.NONE;
  }

  public static Local local() {
    return local;
  }

  static Local from(AppConfig cfg) {
    Optional<String> repo = cfg.get("update.repo");
    repo.ifPresent(
        r -> {
          if (!REPO.matcher(r).matches()) {
            throw new UpdateException("update.repo must look like owner/name, got: " + r);
          }
        });
    Optional<Boolean> enabled =
        cfg.get("update.enabled").isPresent()
            ? Optional.of(cfg.getBool("update.enabled", true))
            : Optional.empty();
    return new Local(enabled, repo, cfg.get("update.public_key"));
  }

  /** The verifier for the configured key, or the bundled one. */
  public static ManifestVerifier verifier() {
    return verifier(local);
  }

  static ManifestVerifier verifier(Local l) {
    if (l.publicKey().isEmpty()) {
      return ManifestVerifier.bundled();
    }
    String v = l.publicKey().get();
    String pem;
    if (v.contains("-----BEGIN")) {
      pem = v;
    } else {
      try {
        pem = Files.readString(Path.of(v), StandardCharsets.US_ASCII);
      } catch (IOException e) {
        throw new UpdateException("Can't read update.public_key " + v + ": " + e.getMessage(), e);
      }
    }
    return new ManifestVerifier(ManifestVerifier.parsePem(pem));
  }
}
