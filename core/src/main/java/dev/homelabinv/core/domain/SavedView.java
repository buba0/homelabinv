package dev.homelabinv.core.domain;

import java.util.List;
import java.util.UUID;

/** A saved Items query (SPEC 2.13, 10.4). {@code userId} null = shared. */
public record SavedView(
    UUID id,
    UUID userId,
    String name,
    String query,
    List<String> columns,
    String sort,
    boolean pinned,
    int version) {
  public boolean shared() {
    return userId == null;
  }
}
