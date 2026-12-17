package dev.homelabinv.core.error;

import dev.homelabinv.core.db.SchemaState;

/** The database schema is older or newer than this program (SPEC 15.5). */
public final class SchemaMismatchException extends HomelabInvException {
  private final SchemaState state;

  public SchemaMismatchException(SchemaState state) {
    super(state.describe());
    this.state = state;
  }

  public SchemaState state() {
    return state;
  }
}
