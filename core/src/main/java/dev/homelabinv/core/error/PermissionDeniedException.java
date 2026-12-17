package dev.homelabinv.core.error;

/** The user's role does not allow the action (SPEC 14.3). CLI exit code 2. */
public final class PermissionDeniedException extends HomelabInvException {
  public PermissionDeniedException(String message) {
    super(message);
  }
}
