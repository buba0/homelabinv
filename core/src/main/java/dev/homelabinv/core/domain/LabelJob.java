package dev.homelabinv.core.domain;

import java.time.Instant;
import java.util.UUID;

/** A queued print job (SPEC 2.12, 6.7). The payload is not loaded in lists. */
public record LabelJob(
    UUID id,
    UUID printerId,
    String printerName,
    UUID templateId,
    String templateName,
    String targetIds,
    int copies,
    String payloadKind,
    String status,
    String claimedBy,
    String error,
    UUID createdBy,
    Instant createdAt,
    Instant finishedAt) {}
