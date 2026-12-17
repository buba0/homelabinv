package dev.homelabinv.core.notify;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.util.Json;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * Notifications (SPEC 13.1): jobs insert rows with a dedupe key ({@code INSERT IGNORE}, so an alert
 * is never created twice); the desktop polls for unread rows per user.
 */
public final class NotificationService {
  /** A notification row. {@code read} is for the asking user. */
  public record Notification(
      UUID id,
      String kind,
      String dedupeKey,
      String title,
      String body,
      String entityType,
      UUID entityId,
      Instant createdAt,
      List<String> sentChannels,
      boolean read) {}

  private final Database db;

  public NotificationService(Database db) {
    this.db = db;
  }

  /** Creates the notification unless its dedupe key exists. Returns true when it is new. */
  public static boolean create(
      Handle h,
      String kind,
      String dedupeKey,
      String title,
      String body,
      String entityType,
      UUID entityId) {
    return h.createUpdate(
                "INSERT IGNORE INTO notifications (id, kind, dedupe_key, title, body, entity_type, entity_id)"
                    + " VALUES (:id, :k, :d, :t, :b, :et, :ei)")
            .bind("id", Ids.newId())
            .bind("k", kind)
            .bind("d", dedupeKey)
            .bind("t", title.length() > 200 ? title.substring(0, 199) + "…" : title)
            .bind("b", body)
            .bind("et", entityType)
            .bind("ei", entityId)
            .execute()
        > 0;
  }

  public boolean create(
      String kind, String dedupeKey, String title, String body, String entityType, UUID entityId) {
    return db.jdbi().withHandle(h -> create(h, kind, dedupeKey, title, body, entityType, entityId));
  }

  /**
   * PENDING-LABELS 9.2 recipients (the table has no recipient column): the stale and running-low
   * reminders are for editors; a batch's failed or never-printed notice is for whoever made the
   * batch, and admins. Everything else is for everyone, as before.
   */
  static final String AUDIENCE =
      "(n.kind NOT IN ('labels_stale', 'labels_low') OR :editor)"
          + " AND (n.kind NOT IN ('labels_batch_failed', 'labels_not_printed') OR :admin"
          + " OR EXISTS (SELECT 1 FROM tag_batches b WHERE b.id = n.entity_id AND b.created_by = :u))"
          // FILTERS 7.2: "Notify me" is the view owner's: only they see it in the bell
          + " AND (n.kind <> 'view_not_empty' OR EXISTS (SELECT 1 FROM saved_views v"
          + " WHERE v.id = n.entity_id AND (v.user_id = :u OR (v.user_id IS NULL AND v.created_by = :u))))";

  static boolean editor(Actor actor) {
    return dev.homelabinv.core.service.Permissions.allowed(
        actor.role(), dev.homelabinv.core.domain.Action.EDIT_ITEMS);
  }

  static final String COLS =
      "n.id, n.kind, n.dedupe_key, n.title, n.body, n.entity_type, n.entity_id, n.created_at, CAST(n.sent_channels AS CHAR)";

  static Notification map(java.sql.ResultSet rs, boolean read) throws java.sql.SQLException {
    return new Notification(
        UuidArgumentFactory.fromBytes(rs.getBytes(1)),
        rs.getString(2),
        rs.getString(3),
        rs.getString(4),
        rs.getString(5),
        rs.getString(6),
        UuidArgumentFactory.fromBytes(rs.getBytes(7)),
        rs.getTimestamp(8).toInstant(),
        Json.readStringList(rs.getString(9)),
        read);
  }

  /** Recent notifications for a user, newest first, with their read flag. */
  public List<Notification> recent(Actor actor, int limit) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT "
                            + COLS
                            + ", r.read_at IS NOT NULL FROM notifications n"
                            + " LEFT JOIN notification_reads r ON r.notification_id = n.id AND r.user_id = :u"
                            + " WHERE "
                            + AUDIENCE
                            + " ORDER BY n.created_at DESC LIMIT :l")
                    .bind("u", actor.userId())
                    .bind("editor", editor(actor))
                    .bind("admin", actor.role() == dev.homelabinv.core.domain.Role.ADMIN)
                    .bind("l", limit)
                    .map((rs, c) -> map(rs, rs.getBoolean(10)))
                    .list());
  }

  public int unreadCount(Actor actor) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT COUNT(*) FROM notifications n WHERE n.created_at > UTC_TIMESTAMP(6) - INTERVAL 60 DAY"
                            + " AND NOT EXISTS (SELECT 1 FROM notification_reads r WHERE r.notification_id = n.id AND r.user_id = :u)"
                            + " AND "
                            + AUDIENCE)
                    .bind("u", actor.userId())
                    .bind("editor", editor(actor))
                    .bind("admin", actor.role() == dev.homelabinv.core.domain.Role.ADMIN)
                    .mapTo(Integer.class)
                    .one());
  }

  public void markRead(Actor actor, List<UUID> ids) {
    db.jdbi()
        .useHandle(
            h -> {
              for (UUID id : ids) {
                h.createUpdate(
                        "INSERT IGNORE INTO notification_reads (notification_id, user_id) VALUES (:n, :u)")
                    .bind("n", id)
                    .bind("u", actor.userId())
                    .execute();
              }
            });
  }

  public void markAllRead(Actor actor) {
    db.jdbi()
        .useHandle(
            h ->
                h.createUpdate(
                        "INSERT IGNORE INTO notification_reads (notification_id, user_id)"
                            + " SELECT id, :u FROM notifications")
                    .bind("u", actor.userId())
                    .execute());
  }

  /** Rows whose channels still need sending (created in the last 7 days). */
  public static List<Notification> unsent(Handle h) {
    return h.createQuery(
            "SELECT "
                + COLS
                + ", FALSE FROM notifications n WHERE n.created_at > UTC_TIMESTAMP(6) - INTERVAL 7 DAY ORDER BY n.created_at")
        .map((rs, c) -> map(rs, false))
        .list();
  }

  public static void markSent(Handle h, UUID id, List<String> channels) {
    h.createUpdate("UPDATE notifications SET sent_channels = CAST(:c AS JSON) WHERE id = :id")
        .bind("c", Json.write(channels))
        .bind("id", id)
        .execute();
  }
}
