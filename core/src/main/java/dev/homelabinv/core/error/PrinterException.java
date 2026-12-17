package dev.homelabinv.core.error;

/** A printer or print agent problem (no tape, refused, offline). CLI exit code 6. */
public class PrinterException extends HomelabInvException {
  public PrinterException(String message) {
    super(message);
  }

  public PrinterException(String message, Throwable cause) {
    super(message, cause);
  }
}
