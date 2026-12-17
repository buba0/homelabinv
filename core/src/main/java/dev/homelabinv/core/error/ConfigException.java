package dev.homelabinv.core.error;

/** The config file is missing or has an invalid value. */
public final class ConfigException extends HomelabInvException {
  public ConfigException(String message) {
    super(message);
  }
}
