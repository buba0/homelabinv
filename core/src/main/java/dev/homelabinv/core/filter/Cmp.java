package dev.homelabinv.core.filter;

import java.util.Locale;

/** Filter operators (FILTERS.md 3.1). Stable keys in the stored spec. */
public enum Cmp {
  // text
  CONTAINS("contains"),
  NOT_CONTAINS("doesn't contain"),
  IS("is"),
  IS_NOT("is not"),
  STARTS("starts with"),
  ENDS("ends with"),
  PATTERN("matches"),
  // numbers, counts, money
  EQ("="),
  NE("≠"),
  LT("<"),
  LE("≤"),
  GT(">"),
  GE("≥"),
  BETWEEN("between"),
  // dates
  BEFORE("before"),
  AFTER("after"),
  LAST("in the last"),
  NEXT("in the next"),
  AGO("more than … ago"),
  AHEAD("more than … from now"),
  THIS("this"),
  // choices, references, tags
  ANY_OF("is any of"),
  NONE_OF("is none of"),
  ALL_OF("has all of"),
  // yes / no
  YES("is yes"),
  NO("is no"),
  // existence and emptiness
  HAS("has"),
  HAS_NOT("has not"),
  EMPTY("is empty"),
  NOT_EMPTY("is not empty");

  private final String label;

  Cmp(String label) {
    this.label = label;
  }

  /** English reading, used by the "Reads:" sentence. */
  public String label() {
    return label;
  }

  public String key() {
    return name().toLowerCase(Locale.ROOT);
  }

  public static Cmp of(String key) {
    return valueOf(key.toUpperCase(Locale.ROOT));
  }

  /** Operators that take no value. */
  public boolean unary() {
    return this == EMPTY
        || this == NOT_EMPTY
        || this == YES
        || this == NO
        || this == HAS
        || this == HAS_NOT;
  }
}
