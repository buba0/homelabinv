package dev.homelabinv.core.error;

/** Login refused. The message is shown to the user as is (SPEC 14.2). CLI exit code 2. */
public final class AuthException extends HomelabInvException {
  /** Why the login was refused. */
  public enum Reason {
    INVALID_CREDENTIALS,
    LOCKED_OUT,
    ACCESS_DISABLED,
    NO_ACCESS,
    SESSION_INVALID,
    NOT_LOGGED_IN
  }

  private final Reason reason;

  public AuthException(Reason reason, String message) {
    super(message);
    this.reason = reason;
  }

  public Reason reason() {
    return reason;
  }
}
