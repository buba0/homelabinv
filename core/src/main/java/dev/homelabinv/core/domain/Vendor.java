package dev.homelabinv.core.domain;

import java.util.UUID;

/** Vendor / shop (SPEC 2.6). */
public record Vendor(
    UUID id,
    String name,
    String website,
    VendorKind kind,
    String contact,
    String notes,
    int version) {}
