package dev.homelabinv.core.error;

/** Optimistic lock failed: someone else changed the row. CLI exit code 5. */
public final class StaleDataException extends HomelabInvException {
  public StaleDataException(String message) {
    super(message);
  }
}
