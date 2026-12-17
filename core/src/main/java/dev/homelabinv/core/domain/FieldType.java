package dev.homelabinv.core.domain;

/** MySQL ENUM mirror: custom field type. */
public enum FieldType {
  TEXT,
  LONG_TEXT,
  INT,
  DECIMAL,
  BOOL,
  DATE,
  SELECT,
  MULTI_SELECT,
  URL,
  BYTES,
  ITEM_REF;

  public String db() {
    return DbEnums.db(this);
  }

  @Override
  public String toString() {
    return db();
  }

  public static FieldType fromDb(String s) {
    return DbEnums.fromDb(FieldType.class, s);
  }

  public static FieldType parse(String s) {
    return DbEnums.parse(FieldType.class, s, "custom field type");
  }
}
