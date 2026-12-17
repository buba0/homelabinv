package dev.homelabinv.core.update;

/** Any refusal or failure of the updater; the message is shown to the user as is. */
public class UpdateException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  public UpdateException(String message) {
    super(message);
  }

  public UpdateException(String message, Throwable cause) {
    super(message, cause);
  }
}
