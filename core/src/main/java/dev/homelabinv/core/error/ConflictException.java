package dev.homelabinv.core.error;

/** The change conflicts with existing data (e.g. a rack overlap). CLI exit code 5. */
public final class ConflictException extends HomelabInvException {
  public ConflictException(String message) {
    super(message);
  }
}
