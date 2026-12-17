package dev.homelabinv.core.error;

/** Base class for expected, user-facing errors. The message is a stable code or a sentence. */
public class HomelabInvException extends RuntimeException {
  public HomelabInvException(String message) {
    super(message);
  }

  public HomelabInvException(String message, Throwable cause) {
    super(message, cause);
  }
}
