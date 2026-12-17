package dev.homelabinv.core.update;

/**
 * The official release source (RELEASE-PREP 4.2). Forks and private installs set {@code
 * update.repo} and {@code update.public_key} in config.toml (or the shared {@code update.repo}
 * setting) instead of changing this.
 */
public final class Upstream {
  /** GitHub {@code owner/name} of the official releases; set at release time (DECISIONS). */
  public static final String REPO = "buba0/homelabinv";

  private Upstream() {}
}
