package dev.homelabinv.core.error;

/** The database could not be reached or refused the login. CLI exit code 4 (SPEC 11.1). */
public final class DatabaseUnavailableException extends HomelabInvException {
  public DatabaseUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
