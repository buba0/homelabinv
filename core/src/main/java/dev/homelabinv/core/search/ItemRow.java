package dev.homelabinv.core.search;

import dev.homelabinv.core.domain.Item;

/** An item with the display values a list needs. */
public record ItemRow(
    Item item,
    String categoryName,
    String locationCode,
    String manufacturerName,
    String parentTag,
    String types,
    String previousCodes) {

  /** Without previous codes (LABEL-REASSIGN 6.5 added them). */
  public ItemRow(
      Item item,
      String categoryName,
      String locationCode,
      String manufacturerName,
      String parentTag,
      String types) {
    this(item, categoryName, locationCode, manufacturerName, parentTag, types, null);
  }

  /** Without types (FIXES F-02 added them). */
  public ItemRow(
      Item item,
      String categoryName,
      String locationCode,
      String manufacturerName,
      String parentTag) {
    this(item, categoryName, locationCode, manufacturerName, parentTag, null, null);
  }
}
