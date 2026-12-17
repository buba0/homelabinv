package dev.homelabinv.core.domain;

import java.util.UUID;

/** A free tag such as {@code 10gbe} or {@code zfs:tank} (SPEC 2.6). */
public record Tag(UUID id, String name, String color) {}
