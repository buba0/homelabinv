package dev.homelabinv.core.domain;

/** MySQL ENUM mirror: vendor kind. */
public enum VendorKind {
  SHOP,
  MARKETPLACE,
  PRIVATE_SELLER,
  EMPLOYER_SURPLUS,
  OTHER;

  public String db() {
    return DbEnums.db(this);
  }

  @Override
  public String toString() {
    return db();
  }

  public static VendorKind fromDb(String s) {
    return DbEnums.fromDb(VendorKind.class, s);
  }

  public static VendorKind parse(String s) {
    return DbEnums.parse(VendorKind.class, s, "vendor kind");
  }
}
