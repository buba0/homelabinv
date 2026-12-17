package dev.homelabinv.core.error;

/** The named thing does not exist (or is soft-deleted). CLI exit code 3. */
public final class NotFoundException extends HomelabInvException {
  public NotFoundException(String message) {
    super(message);
  }
}
