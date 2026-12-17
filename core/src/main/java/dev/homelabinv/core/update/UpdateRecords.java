package dev.homelabinv.core.update;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.HistoryRecorder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** History rows for installs, rollbacks and migrations (SPEC-UPDATE 7.5). */
public final class UpdateRecords {
  private static final Logger LOG = LoggerFactory.getLogger(UpdateRecords.class);

  private UpdateRecords() {}

  /** {@code entity_type = 'system'}, {@code action = 'update'}; the host is the actor's. */
  public static void record(
      Database db, Actor actor, String program, String from, String to, String result) {
    Map<String, Object> ch = new LinkedHashMap<>();
    ch.put("from", from);
    ch.put("to", to);
    ch.put("program", program);
    ch.put("result", result);
    try {
      db.useTransaction(
          h ->
              HistoryRecorder.record(
                  h,
                  actor == null ? Actor.system() : actor,
                  "system",
                  UUID.nameUUIDFromBytes(("update:" + program).getBytes(StandardCharsets.UTF_8)),
                  "update",
                  ch));
    } catch (RuntimeException e) {
      LOG.warn("couldn't record the update in history: {}", e.getMessage());
    }
  }
}
