package dev.homelabinv.core.repo;

import com.github.f4b6a3.uuid.UuidCreator;
import java.util.UUID;

/** New primary keys: UUIDv7, sortable by time (SPEC 2). */
public final class Ids {
  private Ids() {}

  public static UUID newId() {
    return UuidCreator.getTimeOrderedEpoch();
  }
}
