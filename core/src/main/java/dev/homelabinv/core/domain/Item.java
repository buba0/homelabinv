package dev.homelabinv.core.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/** An item (SPEC 2.1). {@code custom} holds the category's custom field values. */
public record Item(
    UUID id,
    String assetTag,
    String name,
    UUID categoryId,
    UUID manufacturerId,
    String model,
    String partNumber,
    String serialNumber,
    Status status,
    Condition condition,
    UUID locationId,
    Integer rackUStart,
    Integer rackUHeight,
    RackFace rackFace,
    UUID parentId,
    String slot,
    BigDecimal quantity,
    String unit,
    boolean consumable,
    BigDecimal minQuantity,
    String hostname,
    String primaryIp,
    String os,
    String firmware,
    Integer powerDrawW,
    Map<String, Object> custom,
    String description,
    UUID photoId,
    String externalUrl,
    LocalDate soldDate,
    BigDecimal soldPrice,
    String soldCurrency,
    String soldTo,
    UUID soldVia,
    Instant createdAt,
    Instant updatedAt,
    Instant deletedAt,
    int version) {
  public boolean archived() {
    return status.archived();
  }

  public boolean racked() {
    return rackUStart != null;
  }

  /** Last U the item occupies (inclusive), or null when not racked. */
  public Integer rackUEnd() {
    return rackUStart == null ? null : rackUStart + rackUHeight - 1;
  }
}
