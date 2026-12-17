package dev.homelabinv.core.db;

/** The schema version this build of HomelabInv expects (SPEC 15.5). */
public final class Schema {
  /** Highest {@code V<n>__*.sql} in {@code db/migration}. A unit test keeps this in sync. */
  public static final int EXPECTED_VERSION = 18;

  /** Oldest database schema this build still writes to (SPEC-UPDATE 6.1); V8 adds links (F-04). */
  public static final int MIN_VERSION =
      18; // V18 adds local_users and app_users.auth_source, read at every login

  // V17 (user_view_usage, Manage Views "last used") is optional on its own; V18 needs it applied.

  private Schema() {}
}
