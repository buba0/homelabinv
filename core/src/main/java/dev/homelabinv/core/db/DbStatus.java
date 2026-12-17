package dev.homelabinv.core.db;

import java.util.Map;

/** Result of {@link DbStatusService#status()}, printed by {@code inv db status}. */
public record DbStatus(
    String host,
    int port,
    String database,
    String serverHostname,
    String mysqlVersion,
    String tlsCipher,
    int ftMinTokenSize,
    SchemaState schema,
    Map<String, Long> rowCounts,
    double latencyMs) {}
