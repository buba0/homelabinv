package dev.homelabinv.core.db;

/**
 * The database schema version compared with this program (SPEC 15.5, refined by SPEC-UPDATE 6.1).
 *
 * @param current applied version, or 0 when the database has no Flyway history yet
 * @param expected this build's {@link Schema#EXPECTED_VERSION}
 * @param minSchema this build's {@link Schema#MIN_VERSION}: oldest schema it can write to
 * @param minClientSchema the database's {@code schema.min_client_schema}: oldest client schema that
 *     may still write ({@link Integer#MAX_VALUE} when unknown, which keeps the strict rule)
 */
public record SchemaState(int current, int expected, int minSchema, int minClientSchema) {
  public enum Kind {
    /** No schema yet. */
    EMPTY,
    /** Database older than this build can use: wait for the migration (read-only). */
    OLDER,
    /** Usable read-write (equal, an older-but-tolerated database, or an expand-only newer one). */
    CURRENT,
    /** A contract migration happened: this build must update first (read-only). */
    NEWER
  }

  public SchemaState(int current, int expected) {
    this(current, expected, expected, Integer.MAX_VALUE);
  }

  public Kind kind() {
    if (current == 0) {
      return Kind.EMPTY;
    }
    if (current < minSchema) {
      return Kind.OLDER;
    }
    if (current <= expected) {
      return Kind.CURRENT;
    }
    return expected >= minClientSchema ? Kind.CURRENT : Kind.NEWER;
  }

  public boolean writable() {
    return kind() == Kind.CURRENT;
  }

  /** The database is ahead of this build but still writable: show the update hint. */
  public boolean updateHint() {
    return kind() == Kind.CURRENT && current > expected;
  }

  public String describe() {
    return switch (kind()) {
      case EMPTY -> "Database is empty (no schema yet). Run: inv db migrate";
      case OLDER ->
          "Database needs migrating: schema version "
              + current
              + ", this program needs "
              + (minSchema == expected ? String.valueOf(expected) : minSchema + "–" + expected)
              + ". Run: inv db migrate";
      case CURRENT ->
          current == expected
              ? "Schema version " + current + " (up to date)"
              : current > expected
                  ? "Schema version "
                      + current
                      + " (newer than this program's "
                      + expected
                      + ", still compatible; an update is available)"
                  : "Schema version "
                      + current
                      + " (this program expects "
                      + expected
                      + ", compatible)";
      case NEWER ->
          "Database schema version "
              + current
              + " is newer than this program ("
              + expected
              + "). Update required: Run: inv update apply. Read-only mode.";
    };
  }
}
