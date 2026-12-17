package dev.homelabinv.core.domain;

/** MySQL ENUM mirror: rack face. */
public enum RackFace {
  FRONT,
  REAR,
  BOTH;

  public String db() {
    return DbEnums.db(this);
  }

  @Override
  public String toString() {
    return db();
  }

  public static RackFace fromDb(String s) {
    return DbEnums.fromDb(RackFace.class, s);
  }

  public static RackFace parse(String s) {
    return DbEnums.parse(RackFace.class, s, "rack face");
  }
}
