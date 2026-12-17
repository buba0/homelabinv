package dev.homelabinv.core.domain;

import java.time.Instant;
import java.util.UUID;

/** A Markdown note on an item or a location (SPEC 2.11, 9.1). */
public record Note(
    UUID id,
    UUID itemId,
    UUID locationId,
    String kind,
    String body,
    boolean pinned,
    Instant createdAt,
    Instant updatedAt,
    UUID createdBy,
    String author,
    int version) {
  public boolean edited() {
    return updatedAt != null && createdAt != null && updatedAt.isAfter(createdAt.plusSeconds(1));
  }
}
