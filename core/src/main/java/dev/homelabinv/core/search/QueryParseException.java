package dev.homelabinv.core.search;

import dev.homelabinv.core.error.HomelabInvException;

/** A bad filter (SPEC 10.2): names the token and its position. CLI exit code 2. */
public final class QueryParseException extends HomelabInvException {
  private final String token;
  private final int position;

  public QueryParseException(String message, String token, int position) {
    super(message + " (at " + (position + 1) + ": " + token + ")");
    this.token = token;
    this.position = position;
  }

  public String token() {
    return token;
  }

  public int position() {
    return position;
  }
}
