package dev.homelabinv.core.auth;

/** A row of the external auth table (read only). */
public record AuthUser(long id, String username, String passwordHash, boolean active) {
  @Override
  public String toString() {
    return "AuthUser[id=" + id + ", username=" + username + "]"; // never print the hash
  }
}
