package dev.homelabinv.core.domain;

/** Item status (SPEC 5.1). Colours are the chip colours used by the desktop and the CLI. */
public enum Status {
  ORDERED("slate", "#64748b", true),
  RECEIVED("sky", "#0ea5e9", true),
  IN_STOCK("blue", "#3b82f6", true),
  DEPLOYED("green", "#22c55e", true),
  SPARE("teal", "#14b8a6", true),
  TESTING("violet", "#8b5cf6", true),
  IN_REPAIR("amber", "#f59e0b", true),
  RMA("orange", "#f97316", true),
  LENT_OUT("pink", "#ec4899", true),
  RETIRED("gray", "#6b7280", true),
  FOR_SALE("yellow", "#eab308", true),
  SOLD("gray", "#9ca3af", false),
  DISPOSED("gray", "#9ca3af", false),
  LOST("red", "#ef4444", false);

  private final String colourName;
  private final String hex;
  private final boolean owned;

  Status(String colourName, String hex, boolean owned) {
    this.colourName = colourName;
    this.hex = hex;
    this.owned = owned;
  }

  public String db() {
    return DbEnums.db(this);
  }

  @Override
  public String toString() {
    return db();
  }

  public String colourName() {
    return colourName;
  }

  public String hex() {
    return hex;
  }

  public boolean owned() {
    return owned;
  }

  /** Matches the generated {@code items.archived} column. */
  public boolean archived() {
    return this == SOLD || this == DISPOSED || this == LOST;
  }

  public static Status fromDb(String s) {
    return DbEnums.fromDb(Status.class, s);
  }

  public static Status parse(String s) {
    return DbEnums.parse(Status.class, s, "status");
  }
}
