package dev.homelabinv.core.domain;

import java.util.UUID;

/** A type inside a category, e.g. Printer → Label (FIXES F-02). */
public record CategoryType(UUID id, UUID categoryId, String name, int sortOrder) {}
