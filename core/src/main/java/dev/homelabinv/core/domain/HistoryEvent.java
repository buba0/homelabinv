package dev.homelabinv.core.domain;

import java.time.Instant;
import java.util.UUID;

/** One history_events row (SPEC 2.11, 9.3). {@code changesJson} is {@code {field: [old, new]}}. */
public record HistoryEvent(
    UUID id,
    String entityType,
    UUID entityId,
    String action,
    String changesJson,
    UUID actorId,
    String actorName,
    String source,
    UUID requestId,
    String host,
    Instant occurredAt) {}
