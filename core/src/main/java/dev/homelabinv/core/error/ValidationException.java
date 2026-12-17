package dev.homelabinv.core.error;

/**
 * Invalid input. {@code code} is a stable snake_case code (e.g. {@code
 * location_parent_type_invalid}), {@code field} names the form field when there is one. CLI exit
 * code 2.
 */
public final class ValidationException extends HomelabInvException {
  private final String code;
  private final String field;

  public ValidationException(String code, String message) {
    this(code, null, message);
  }

  public ValidationException(String code, String field, String message) {
    super(message);
    this.code = code;
    this.field = field;
  }

  public String code() {
    return code;
  }

  public String field() {
    return field;
  }
}
