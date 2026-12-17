package dev.homelabinv.core.domain;

import java.time.Instant;
import java.util.UUID;

/** A place in the location tree (SPEC 2.4, 4). */
public record Location(
    UUID id,
    String name,
    String shortCode,
    String code,
    LocationType type,
    UUID parentId,
    String path,
    int depth,
    Integer rackUnits,
    RackNumbering rackNumbering,
    String address,
    boolean offsite,
    UUID photoId,
    String notes,
    int version,
    Instant deletedAt) {
  public boolean isRack() {
    return type == LocationType.RACK;
  }
}
