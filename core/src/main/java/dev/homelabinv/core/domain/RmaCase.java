package dev.homelabinv.core.domain;

import java.time.LocalDate;
import java.util.UUID;

/** An RMA case (SPEC 5.6). {@code outcome} is null while the item is away. */
public record RmaCase(
    UUID id,
    UUID itemId,
    UUID vendorId,
    String vendorName,
    String caseNumber,
    LocalDate sentOn,
    String trackingOut,
    LocalDate receivedBackOn,
    String trackingBack,
    String outcome,
    String replacementSerial,
    String notes,
    int version) {}
