package dev.homelabinv.core.domain;

/** MySQL ENUM mirror: rack numbering. */
public enum RackNumbering {
  BOTTOM_UP,
  TOP_DOWN;

  public String db() {
    return DbEnums.db(this);
  }

  @Override
  public String toString() {
    return db();
  }

  public static RackNumbering fromDb(String s) {
    return DbEnums.fromDb(RackNumbering.class, s);
  }

  public static RackNumbering parse(String s) {
    return DbEnums.parse(RackNumbering.class, s, "rack numbering");
  }
}
