package dev.homelabinv.core.domain;

import java.util.UUID;

/** Manufacturer (SPEC 2.6). */
public record Manufacturer(
    UUID id,
    String name,
    String website,
    String supportUrl,
    String supportPhone,
    String notes,
    int version) {}
