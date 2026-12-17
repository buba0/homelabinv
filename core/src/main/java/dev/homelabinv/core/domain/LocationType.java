package dev.homelabinv.core.domain;

import java.util.EnumSet;
import java.util.Set;

/** Location types and their allowed parent types (SPEC 4.1). */
public enum LocationType {
  /**
   * A street grouping several addresses (sites). Stored as {@code type = 'site'} plus {@code kind =
   * 'street'} so schema-12 clients can still read it (V13, DECISIONS.md).
   */
  STREET,
  /** A site or address, e.g. "Elm 10A" or "Home". Top level, or under a street. */
  SITE,
  BUILDING,
  ROOM,
  RACK,
  SHELF,
  CABINET,
  DRAWER,
  CONTAINER,
  VEHICLE,
  OTHER;

  /** Types that may sit at the top level (parent_id null). */
  public static final Set<LocationType> TOP_LEVEL = EnumSet.of(STREET, SITE);

  public String db() {
    return DbEnums.db(this);
  }

  @Override
  public String toString() {
    return db();
  }

  /** The value written to {@code locations.type} (a street is stored as a site). */
  public String typeColumn() {
    return this == STREET ? "site" : db();
  }

  /** The value written to {@code locations.kind}: "street" for a street, else null. */
  public String kindColumn() {
    return this == STREET ? "street" : null;
  }

  /** Whether this type may hold an address. */
  public boolean hasAddress() {
    return this == STREET || this == SITE;
  }

  /** Allowed parent types; empty for a street (top level only). {@code OTHER} accepts any. */
  public Set<LocationType> allowedParents() {
    return switch (this) {
      case STREET -> EnumSet.noneOf(LocationType.class);
      case SITE -> EnumSet.of(STREET);
      case BUILDING, VEHICLE -> EnumSet.of(SITE);
      case ROOM -> EnumSet.of(SITE, BUILDING);
      case RACK -> EnumSet.of(ROOM, BUILDING, SITE);
      case SHELF -> EnumSet.of(ROOM, RACK, CABINET);
      case CABINET -> EnumSet.of(ROOM, BUILDING);
      case DRAWER -> EnumSet.of(CABINET, SHELF, ROOM);
      case CONTAINER -> EnumSet.of(SHELF, CABINET, DRAWER, ROOM, RACK, VEHICLE, CONTAINER);
      case OTHER -> EnumSet.allOf(LocationType.class);
    };
  }

  /** Whether a location of this type may sit under {@code parent} (null = top level). */
  public boolean allowsParent(LocationType parent) {
    if (parent == null) {
      return TOP_LEVEL.contains(this); // parent_id is null only for streets and sites (SPEC 2.4)
    }
    return allowedParents().contains(parent);
  }

  /** Types allowed directly under {@code parent} (null = top level), in declaration order. */
  public static Set<LocationType> allowedUnder(LocationType parent) {
    Set<LocationType> out = EnumSet.noneOf(LocationType.class);
    for (LocationType t : values()) {
      if (t.allowsParent(parent)) {
        out.add(t);
      }
    }
    return out;
  }

  public static LocationType fromDb(String s) {
    return DbEnums.fromDb(LocationType.class, s);
  }

  /**
   * Reads the two columns: {@code kind} counts only while {@code type} is still 'site' (an older
   * client that changed the type leaves {@code kind} behind).
   */
  public static LocationType fromColumns(String type, String kind) {
    LocationType t = fromDb(type);
    return t == SITE && "street".equalsIgnoreCase(kind) ? STREET : t;
  }

  /** Parses user input; "address" is accepted for a site (the owner's word for it). */
  public static LocationType parse(String s) {
    if (s != null && s.trim().equalsIgnoreCase("address")) {
      return SITE;
    }
    return DbEnums.parse(LocationType.class, s, "location type");
  }
}
