package dev.homelabinv.core.domain;

import java.time.Instant;
import java.util.UUID;

/** A print agent (SPEC 2.12). Offline after 90 s without a heartbeat. */
public record Agent(
    UUID id,
    String name,
    String os,
    String version,
    Instant lastSeenAt,
    boolean holdsScheduler,
    boolean updateRequested,
    String updateState) {
  public boolean online(Instant now) {
    return lastSeenAt != null && lastSeenAt.isAfter(now.minusSeconds(90));
  }
}
