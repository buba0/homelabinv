package dev.homelabinv.core.notify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.TagHistoryDao;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.HistoryRecorder;
import dev.homelabinv.core.service.Permissions;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.util.Json;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jdbi.v3.core.Handle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Outgoing webhooks (SPEC 13.2): built from history_events with an outbox cursor (setting {@code
 * webhook_cursor}), signed with HMAC-SHA256, 5 s timeout, retried after 10 s, 60 s and 5 min; after
 * that the status is stored and the event is skipped.
 */
public final class WebhookService {
  private static final Logger LOG = LoggerFactory.getLogger(WebhookService.class);
  public static final List<String> EVENTS =
      List.of(
          "item.created",
          "item.updated",
          "item.status_changed",
          "item.moved",
          "item.deleted",
          "label.printed",
          "item.code_reassigned");
  static final List<Duration> RETRIES =
      List.of(Duration.ofSeconds(10), Duration.ofSeconds(60), Duration.ofMinutes(5));
  static final ObjectMapper M = new ObjectMapper();

  /** A webhook row. */
  public record Webhook(
      UUID id,
      String url,
      String secret,
      List<String> events,
      boolean active,
      Integer lastStatus,
      Instant lastCalledAt,
      int version) {}

  private final Database db;

  /** Per webhook + event: failed attempts so far and when the next try is due (in memory). */
  private final Map<String, int[]> attempts = new ConcurrentHashMap<>();

  private final Map<String, Instant> nextTry = new ConcurrentHashMap<>();

  public WebhookService(Database db) {
    this.db = db;
  }

  public List<Webhook> list() {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT id, url, secret, CAST(events AS CHAR), active, last_status, last_called_at, version FROM webhooks WHERE deleted_at IS NULL ORDER BY url")
                    .map(
                        (rs, c) -> {
                          int st = rs.getInt(6);
                          Integer status = rs.wasNull() ? null : st;
                          java.sql.Timestamp t = rs.getTimestamp(7);
                          return new Webhook(
                              UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                              rs.getString(2),
                              rs.getString(3),
                              Json.readStringList(rs.getString(4)),
                              rs.getBoolean(5),
                              status,
                              t == null ? null : t.toInstant(),
                              rs.getInt(8));
                        })
                    .list());
  }

  public Webhook save(
      Actor actor, UUID id, String url, String secret, List<String> events, boolean active) {
    Permissions.require(actor, Action.MANAGE_WEBHOOKS);
    if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
      throw new ValidationException("url_invalid", "url", "URL: http:// or https://");
    }
    if (secret == null || secret.length() < 8) {
      throw new ValidationException("secret_short", "secret", "Secret: at least 8 characters.");
    }
    for (String e : events) {
      if (!EVENTS.contains(e)) {
        throw new ValidationException(
            "event_invalid", "events", "Events: " + String.join(", ", EVENTS) + ".");
      }
    }
    return db.tx(
        h -> {
          UUID wid = id;
          if (wid == null) {
            wid = Ids.newId();
            h.createUpdate(
                    "INSERT INTO webhooks (id, url, secret, events, active, created_by, updated_by) VALUES (:id, :u, :s, CAST(:e AS JSON), :a, :by, :by)")
                .bind("id", wid)
                .bind("u", url)
                .bind("s", secret)
                .bind("e", Json.write(events))
                .bind("a", active)
                .bind("by", actor.userId())
                .execute();
            HistoryRecorder.record(h, actor, "webhook", wid, "create", Map.of("url", url));
          } else {
            h.createUpdate(
                    "UPDATE webhooks SET url = :u, secret = :s, events = CAST(:e AS JSON), active = :a, updated_by = :by, version = version + 1 WHERE id = :id")
                .bind("id", wid)
                .bind("u", url)
                .bind("s", secret)
                .bind("e", Json.write(events))
                .bind("a", active)
                .bind("by", actor.userId())
                .execute();
            HistoryRecorder.record(
                h, actor, "webhook", wid, "update", Map.of("url", url, "active", active));
          }
          UUID f = wid;
          return list().stream().filter(w -> w.id().equals(f)).findFirst().orElseThrow();
        });
  }

  public void delete(Actor actor, UUID id) {
    Permissions.require(actor, Action.MANAGE_WEBHOOKS);
    db.useTransaction(
        h -> {
          h.createUpdate("UPDATE webhooks SET deleted_at = UTC_TIMESTAMP(6) WHERE id = :id")
              .bind("id", id)
              .execute();
          HistoryRecorder.record(h, actor, "webhook", id, "delete", Map.of());
        });
  }

  /** The event name for a history row, or null when it isn't a webhook event. */
  static String event(String entityType, String action) {
    if ("item".equals(entityType)) {
      return switch (action) {
        case "create" -> "item.created";
        case "update" -> "item.updated";
        case "status_change" -> "item.status_changed";
        case "move" -> "item.moved";
        case "delete" -> "item.deleted";
        case "print" -> "label.printed";
        case "code_reassigned" -> "item.code_reassigned"; // LABEL-REASSIGN 6.8
        default -> null;
      };
    }
    return null;
  }

  public static String sign(String secret, byte[] body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  record Event(
      UUID id,
      String entityType,
      UUID entityId,
      String action,
      String changes,
      String actor,
      Instant at) {}

  /**
   * Sends events after the cursor (ordered by id: UUIDv7 ids sort by time). Stops at an event that
   * still has a retry pending, so nothing is skipped. Returns the number of POSTs that succeeded.
   */
  public int dispatch() {
    return db.jdbi()
        .withHandle(
            h -> {
              List<Webhook> hooks = list().stream().filter(Webhook::active).toList();
              String cursor = SettingsService.getString(h, "webhook_cursor", "");
              if (hooks.isEmpty()) {
                // nothing to send: keep the cursor at the newest event so enabling a hook later
                // doesn't replay history
                h.createQuery("SELECT HEX(MAX(id)) FROM history_events")
                    .mapTo(String.class)
                    .findOne()
                    .ifPresent(m -> setCursor(h, m));
                return 0;
              }
              if (cursor.isEmpty()) {
                cursor =
                    h.createQuery(
                            "SELECT HEX(MAX(id)) FROM history_events WHERE occurred_at < UTC_TIMESTAMP(6) - INTERVAL 1 MINUTE")
                        .mapTo(String.class)
                        .findOne()
                        .orElse("00");
              }
              List<Event> events =
                  h.createQuery(
                          "SELECT e.id, e.entity_type, e.entity_id, e.action, CAST(e.changes AS CHAR), u.username, e.occurred_at FROM history_events e"
                              + " LEFT JOIN app_users u ON u.id = e.actor_id WHERE e.id > UNHEX(:c) AND e.entity_type = 'item' ORDER BY e.id LIMIT 200")
                      .bind("c", cursor == null ? "00" : cursor)
                      .map(
                          (rs, c) ->
                              new Event(
                                  UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                                  rs.getString(2),
                                  UuidArgumentFactory.fromBytes(rs.getBytes(3)),
                                  rs.getString(4),
                                  rs.getString(5),
                                  rs.getString(6),
                                  rs.getTimestamp(7).toInstant()))
                      .list();
              int ok = 0;
              for (Event e : events) {
                String name = event(e.entityType(), e.action());
                TagHistoryDao.Reassignment reassignment = null;
                if ("item.code_reassigned".equals(name)) {
                  // both items get a history event; send one webhook, on the new owner's event
                  reassignment = reassignment(h, e);
                  if (reassignment == null || !e.entityId().equals(reassignment.toItemId())) {
                    name = null;
                  }
                }
                boolean blocked = false;
                if (name != null) {
                  byte[] body =
                      reassignment != null ? reassignedBody(h, e, reassignment) : body(h, e, name);
                  for (Webhook w : hooks) {
                    if (!w.events().isEmpty() && !w.events().contains(name)) {
                      continue;
                    }
                    String key = w.id() + ":" + e.id();
                    Instant due = nextTry.get(key);
                    if (due != null && Instant.now().isBefore(due)) {
                      blocked = true;
                      continue;
                    }
                    int status = post(w, body);
                    h.createUpdate(
                            "UPDATE webhooks SET last_status = :s, last_called_at = UTC_TIMESTAMP(6) WHERE id = :id")
                        .bind("s", status)
                        .bind("id", w.id())
                        .execute();
                    if (status / 100 == 2) {
                      ok++;
                      attempts.remove(key);
                      nextTry.remove(key);
                    } else {
                      int n = attempts.computeIfAbsent(key, k -> new int[1])[0]++;
                      if (n < RETRIES.size()) {
                        nextTry.put(key, Instant.now().plus(RETRIES.get(n)));
                        blocked = true;
                      } else {
                        LOG.warn(
                            "webhook {} gave up on event {} (status {})", w.url(), e.id(), status);
                        attempts.remove(key);
                        nextTry.remove(key);
                      }
                    }
                  }
                }
                if (blocked) {
                  break;
                }
                setCursor(h, e.id().toString().replace("-", ""));
              }
              return ok;
            });
  }

  static void setCursor(Handle h, String hex) {
    h.createUpdate(
            "INSERT INTO settings (setting_key, value) VALUES ('webhook_cursor', CAST(:v AS JSON)) ON DUPLICATE KEY UPDATE value = CAST(:v AS JSON)")
        .bind("v", Json.write(hex))
        .execute();
  }

  byte[] body(Handle h, Event e, String name) {
    Map<String, Object> item = new LinkedHashMap<>();
    h.createQuery("SELECT asset_tag, name, status, hostname FROM items WHERE id = :i")
        .bind("i", e.entityId())
        .map(
            (rs, c) -> {
              item.put("id", e.entityId().toString());
              item.put("asset_tag", rs.getString(1));
              item.put("name", rs.getString(2));
              item.put("status", rs.getString(3));
              item.put("hostname", rs.getString(4));
              return 1;
            })
        .findOne();
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("event", name);
    m.put("occurred_at", e.at().toString());
    m.put("actor", e.actor());
    m.put("item", item);
    JsonNode ch;
    try {
      ch = M.readTree(e.changes());
    } catch (java.io.IOException ex) {
      ch = M.createObjectNode();
    }
    m.put("changes", ch);
    return Json.write(m).getBytes(StandardCharsets.UTF_8);
  }

  /** The reassignment a {@code code_reassigned} event belongs to (its changes name it). */
  static TagHistoryDao.Reassignment reassignment(Handle h, Event e) {
    try {
      JsonNode ch = M.readTree(e.changes());
      String id = ch.path("reassignment_id").asText("");
      if (id.isEmpty()) {
        return null;
      }
      return TagHistoryDao.findReassignment(h, UUID.fromString(id), false).orElse(null);
    } catch (java.io.IOException | IllegalArgumentException ex) {
      return null;
    }
  }

  /**
   * LABEL-REASSIGN 6.8: {@code {"event", "occurred_at", "code", "mode", "from_item": {"id", "name",
   * "new_code"}, "to_item": {"id", "name", "old_code"}, "old_code_fate", "actor", "reason"}}.
   * {@code from_item} is null when the code had no owner (a pool tag or a retired code).
   */
  byte[] reassignedBody(Handle h, Event e, TagHistoryDao.Reassignment r) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("event", "item.code_reassigned");
    m.put("occurred_at", e.at().toString());
    m.put("code", r.code());
    m.put("mode", r.mode());
    Map<String, Object> from = null;
    if (r.fromItemId() != null) {
      from = new LinkedHashMap<>();
      from.put("id", r.fromItemId().toString());
      from.put("name", itemName(h, r.fromItemId()));
      from.put("new_code", r.fromItemNewCode());
    }
    m.put("from_item", from);
    Map<String, Object> to = new LinkedHashMap<>();
    to.put("id", r.toItemId().toString());
    to.put("name", itemName(h, r.toItemId()));
    to.put("old_code", r.toItemOldCode());
    m.put("to_item", to);
    m.put("old_code_fate", r.toItemOldCodeFate());
    m.put("actor", e.actor());
    m.put("reason", r.reason());
    return Json.write(m).getBytes(StandardCharsets.UTF_8);
  }

  static String itemName(Handle h, UUID id) {
    return h.createQuery("SELECT name FROM items WHERE id = :i")
        .bind("i", id)
        .mapTo(String.class)
        .findOne()
        .orElse(null);
  }

  static int post(Webhook w, byte[] body) {
    try {
      HttpRequest r =
          HttpRequest.newBuilder(URI.create(w.url()))
              .timeout(Duration.ofSeconds(5))
              .header("Content-Type", "application/json")
              .header("X-HomelabInv-Signature", sign(w.secret(), body))
              .POST(HttpRequest.BodyPublishers.ofByteArray(body))
              .build();
      return Channels.HTTP.send(r, HttpResponse.BodyHandlers.discarding()).statusCode();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return 0;
    } catch (Exception e) {
      return 0;
    }
  }
}
