package dev.homelabinv.core.filter;

/** A filter that can't be used as written; {@code position} points into the typed text (or -1). */
public final class FilterException extends RuntimeException {
  private static final long serialVersionUID = 1L;
  private final int position;
  private final int length;

  public FilterException(String message, int position, int length) {
    super(message);
    this.position = position;
    this.length = length;
  }

  public FilterException(String message) {
    this(message, -1, 0);
  }

  public int position() {
    return position;
  }

  public int length() {
    return length;
  }
}
