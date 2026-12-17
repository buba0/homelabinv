package dev.homelabinv.core.config.secrets;

/** A keychain call failed (tool missing, locked keyring, no D-Bus session…). */
public final class SecretStoreException extends RuntimeException {
  public SecretStoreException(String message) {
    super(message);
  }

  public SecretStoreException(String message, Throwable cause) {
    super(message, cause);
  }
}
