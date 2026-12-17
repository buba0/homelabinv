package dev.homelabinv.core.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.repo.HistoryDao;
import dev.homelabinv.core.repo.Ids;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * Writes history_events in the caller's transaction (SPEC 3, rule 7). {@code changes} holds only
 * changed fields as {@code {field: [old, new]}}.
 */
public final class HistoryRecorder {
  private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

  private HistoryRecorder() {}

  public static void record(
      Handle h,
      Actor actor,
      String entityType,
      UUID entityId,
      String action,
      Map<String, ?> changes) {
    record(h, actor, null, entityType, entityId, action, changes);
  }

  /** As {@link #record}, grouping events of one user action under {@code requestId}. */
  public static void record(
      Handle h,
      Actor actor,
      UUID requestId,
      String entityType,
      UUID entityId,
      String action,
      Map<String, ?> changes) {
    String json;
    try {
      json = JSON.writeValueAsString(changes == null ? Map.of() : changes);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("history changes not serialisable", e);
    }
    h.attach(HistoryDao.class)
        .insert(
            Ids.newId(),
            entityType,
            entityId,
            action,
            json,
            actor.userId(),
            actor.source().db(),
            requestId,
            actor.host());
  }

  /** A foreign key as id plus display value (SPEC 9.3), e.g. {"id": "…", "code": "HOME"}. */
  public static Map<String, Object> ref(UUID id, String displayKey, String display) {
    if (id == null) {
      return null;
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", id.toString());
    m.put(displayKey, display);
    return m;
  }

  /** Builds {@code {field: [old, new]}} from alternating name/old/new triples, skipping equals. */
  public static Map<String, Object> diff(Object... triples) {
    if (triples.length % 3 != 0) {
      throw new IllegalArgumentException("diff needs name, old, new triples");
    }
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < triples.length; i += 3) {
      if (!Objects.equals(triples[i + 1], triples[i + 2])) {
        m.put((String) triples[i], Arrays.asList(triples[i + 1], triples[i + 2]));
      }
    }
    return m;
  }
}
