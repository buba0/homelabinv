package dev.homelabinv.core.domain;

import java.time.Instant;
import java.util.UUID;

/** A HomelabInv user: links a login (built-in or external table) to a role (SPEC 2.13). */
public record AppUser(
    UUID id,
    long authUserId,
    String username,
    String displayName,
    Role role,
    boolean active,
    Instant lastLoginAt,
    int version) {
  public String shownName() {
    return displayName == null || displayName.isBlank() ? username : displayName;
  }
}
