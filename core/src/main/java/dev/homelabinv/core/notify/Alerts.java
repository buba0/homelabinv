package dev.homelabinv.core.notify;

import com.fasterxml.jackson.databind.JsonNode;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import dev.homelabinv.core.service.MaintenanceService;
import dev.homelabinv.core.service.SettingsService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The scheduled alert checks and the sender (SPEC 13.1). Only the agent holding the scheduler lock
 * runs them. Every check is idempotent: dedupe keys stop repeats, so it can run every few minutes.
 */
public final class Alerts {
  private static final Logger LOG = LoggerFactory.getLogger(Alerts.class);

  private final Database db;
  private final Clock clock;

  public Alerts(Database db) {
    this(db, Clock.systemUTC());
  }

  public Alerts(Database db, Clock clock) {
    this.db = db;
    this.clock = clock;
  }

  ZoneId zone(Handle h) {
    try {
      return ZoneId.of(
          SettingsService.getString(
              h, "display_timezone", dev.homelabinv.core.service.LocalDefaults.zoneId()));
    } catch (RuntimeException e) {
      return ZoneId.systemDefault();
    }
  }

  LocalDate today(Handle h) {
    return LocalDate.now(clock.withZone(zone(h)));
  }

  static String week(LocalDate d) {
    return d.get(IsoFields.WEEK_BASED_YEAR)
        + "-W"
        + String.format("%02d", d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
  }

  /** Runs every check; returns how many notifications were created. */
  public int runChecks() {
    return db.jdbi()
        .withHandle(
            h ->
                warranty(h)
                    + maintenance(h)
                    + loans(h)
                    + lowStock(h)
                    + rmaStale(h)
                    + agents(h)
                    + printFailed(h)
                    + labels(h)
                    + views(h)
                    + digest(h));
  }

  // ------------------------------------------------------------------ FILTERS 7.2

  /** The internal setting holding each Notify-me view's count at the last check. */
  static final String VIEW_COUNTS = "views.notify_counts";

  /**
   * Views marked Notify me (saved_views.notify): a notification when the count goes from 0 to more
   * ("Overdue now has 2 items"). The count of each view at the last check is kept in {@link
   * #VIEW_COUNTS}; a view seen for the first time only records its count (no "from 0" yet). A view
   * whose filter fails is skipped and logged, so it can't stop the other checks.
   */
  int views(Handle h) {
    var rows =
        h.createQuery(
                "SELECT id, name, CAST(spec AS CHAR), query FROM saved_views"
                    + " WHERE notify AND deleted_at IS NULL AND screen = 'items' ORDER BY name")
            .map(
                (rs, c) ->
                    new Object[] {
                      UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                      rs.getString(2),
                      rs.getString(3),
                      rs.getString(4)
                    })
            .list();
    JsonNode stored = SettingsService.get(h, VIEW_COUNTS).orElse(null);
    var next = dev.homelabinv.core.util.Json.MAPPER.createObjectNode();
    int created = 0;
    for (Object[] r : rows) {
      UUID id = (UUID) r[0];
      String name = (String) r[1];
      int count;
      try {
        dev.homelabinv.core.filter.FilterSpec spec =
            r[2] != null
                ? dev.homelabinv.core.filter.FilterSpec.parse((String) r[2])
                : new dev.homelabinv.core.filter.TextFilter(
                        dev.homelabinv.core.filter.ItemFields.registry(h),
                        dev.homelabinv.core.filter.Resolver.of(h),
                        dev.homelabinv.core.service.ItemService.tagDigits(h))
                    .parse((String) r[3])
                    .spec();
        count = dev.homelabinv.core.search.SearchService.count(h, spec);
      } catch (RuntimeException e) {
        LOG.warn("view {} ({}) skipped: {}", name, id, e.getMessage());
        if (stored != null && stored.has(id.toString())) {
          next.set(id.toString(), stored.get(id.toString()));
        }
        continue;
      }
      next.put(id.toString(), count);
      JsonNode prev = stored == null ? null : stored.get(id.toString());
      if (prev != null && prev.asInt() == 0 && count > 0) {
        if (NotificationService.create(
            h,
            "view_not_empty",
            "view-found:" + id + ":" + Instant.now(clock).toEpochMilli(),
            "View \"" + name + "\" now has " + count + (count == 1 ? " item" : " items"),
            "It had none at the last check. Open the view to see them.",
            "saved_view",
            id)) {
          created++;
        }
      }
    }
    if (!next.equals(stored)) {
      h.createUpdate(
              "INSERT INTO settings (setting_key, value) VALUES (:k, CAST(:v AS JSON))"
                  + " ON DUPLICATE KEY UPDATE value = CAST(:v AS JSON)")
          .bind("k", VIEW_COUNTS)
          .bind("v", next.toString())
          .execute();
    }
    return created;
  }

  // ------------------------------------------------------------------ PENDING-LABELS 7.8, 9.2

  /** Kinds meant for editors (the bell hides them from viewers). */
  public static final List<String> EDITOR_KINDS = List.of("labels_stale", "labels_low");

  /** Kinds meant for the batch's creator (and admins). */
  public static final List<String> CREATOR_KINDS =
      List.of("labels_batch_failed", "labels_not_printed");

  /** Pending-label reminders: stale labels, running low, failed batches, never printed. */
  int labels(Handle h) {
    return labelsStale(h) + labelsLow(h) + labelsBatchFailed(h) + labelsNotPrinted(h);
  }

  static int settingInt(Handle h, String key, int def) {
    try {
      return Integer.parseInt(SettingsService.getString(h, key, String.valueOf(def)).trim());
    } catch (NumberFormatException e) {
      return def;
    }
  }

  /** Weekly: "9 labels waiting more than 30 days (oldest HL-000412, 64 days)". */
  int labelsStale(Handle h) {
    int days = settingInt(h, "labels.stale_days", 30);
    if (days <= 0) {
      return 0;
    }
    Instant now = Instant.now(clock);
    var rows =
        h.createQuery(
                "SELECT asset_tag, printed_at FROM tag_pool WHERE state = 'pending'"
                    + " AND printed_at < :t ORDER BY printed_at, asset_tag")
            .bind("t", now.minus(days, ChronoUnit.DAYS))
            .map((rs, c) -> new Object[] {rs.getString(1), rs.getTimestamp(2).toInstant()})
            .list();
    if (rows.isEmpty()) {
      return 0;
    }
    long oldest = ChronoUnit.DAYS.between((Instant) rows.get(0)[1], now);
    return NotificationService.create(
            h,
            "labels_stale",
            "labels-stale:" + week(today(h)),
            rows.size()
                + (rows.size() == 1 ? " label" : " labels")
                + " waiting more than "
                + days
                + " days (oldest "
                + rows.get(0)[0]
                + ", "
                + oldest
                + " days)",
            "Open Pending Labels to fill or void them.",
            "labels",
            null)
        ? 1
        : 0;
  }

  /**
   * "Only 6 blank labels left · Print more": pending labels without a draft below {@code
   * labels.low_count} (0 = off). Once, until the count is back at or above it (the state is the
   * internal setting {@code labels.low_alerted}).
   */
  int labelsLow(Handle h) {
    int low = settingInt(h, "labels.low_count", 10);
    if (low <= 0
        || !h.createQuery("SELECT EXISTS (SELECT 1 FROM tag_pool)").mapTo(Boolean.class).one()) {
      return 0; // nobody uses pre-printed labels: nothing is "running low"
    }
    int blank =
        h.createQuery("SELECT COUNT(*) FROM tag_pool WHERE state = 'pending' AND draft IS NULL")
            .mapTo(Integer.class)
            .one();
    boolean alerted = SettingsService.getBool(h, "labels.low_alerted", false);
    if (blank >= low) {
      if (alerted) {
        lowAlerted(h, false);
      }
      return 0;
    }
    if (alerted) {
      return 0;
    }
    lowAlerted(h, true);
    return NotificationService.create(
            h,
            "labels_low",
            "labels-low:" + Instant.now(clock).toEpochMilli(),
            "Only " + blank + (blank == 1 ? " blank label left" : " blank labels left"),
            "Print more: Tools → Print New Labels…, or inv labels batch -n 50.",
            "labels",
            null)
        ? 1
        : 0;
  }

  private static void lowAlerted(Handle h, boolean on) {
    h.createUpdate(
            "INSERT INTO settings (setting_key, value) VALUES ('labels.low_alerted', CAST(:v AS JSON))"
                + " ON DUPLICATE KEY UPDATE value = CAST(:v AS JSON)")
        .bind("v", on ? "true" : "false")
        .execute();
  }

  private static String batchName(String note, String first, String last) {
    return note != null && !note.isBlank() ? note : first + " … " + last;
  }

  /** "Batch Order 1234: 0 of 50 printed (Zebra offline)", to the batch's creator. */
  int labelsBatchFailed(Handle h) {
    var rows =
        h.createQuery(
                "SELECT DISTINCT j.id, j.error, b.id, b.note, b.first_tag, b.last_tag, b.label_count"
                    + " FROM label_jobs j JOIN tag_pool p ON JSON_CONTAINS(j.target_ids,"
                    + " JSON_QUOTE(p.asset_tag)) JOIN tag_batches b ON b.id = p.batch_id"
                    + " WHERE j.status = 'failed' AND j.finished_at > :t")
            .bind("t", Instant.now(clock).minus(1, ChronoUnit.DAYS))
            .map(
                (rs, c) ->
                    new Object[] {
                      UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                      rs.getString(2),
                      UuidArgumentFactory.fromBytes(rs.getBytes(3)),
                      batchName(rs.getString(4), rs.getString(5), rs.getString(6)),
                      rs.getInt(7)
                    })
            .list();
    int created = 0;
    for (Object[] r : rows) {
      int printed =
          h.createQuery(
                  "SELECT COUNT(*) FROM tag_pool WHERE batch_id = :b AND printed_at IS NOT NULL")
              .bind("b", r[2])
              .mapTo(Integer.class)
              .one();
      if (NotificationService.create(
          h,
          "labels_batch_failed",
          "labels-batch-failed:" + r[0],
          "Batch "
              + r[3]
              + ": "
              + printed
              + " of "
              + r[4]
              + " printed"
              + (r[1] == null ? "" : " (" + r[1] + ")"),
          "Print again from the batch on Pending Labels, or inv labels reprint.",
          "tag_batch",
          (UUID) r[2])) {
        created++;
      }
    }
    return created;
  }

  /** "20 labels never printed": a batch with labels reserved for over a day, to its creator. */
  int labelsNotPrinted(Handle h) {
    var rows =
        h.createQuery(
                "SELECT b.id, b.note, b.first_tag, b.last_tag, COUNT(*) FROM tag_batches b"
                    + " JOIN tag_pool p ON p.batch_id = b.id WHERE b.cancelled_at IS NULL"
                    + " AND p.state = 'reserved' AND p.created_at < :t"
                    + " GROUP BY b.id, b.note, b.first_tag, b.last_tag")
            .bind("t", Instant.now(clock).minus(1, ChronoUnit.DAYS))
            .map(
                (rs, c) ->
                    new Object[] {
                      UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                      batchName(rs.getString(2), rs.getString(3), rs.getString(4)),
                      rs.getInt(5)
                    })
            .list();
    int created = 0;
    for (Object[] r : rows) {
      int n = (Integer) r[2];
      if (NotificationService.create(
          h,
          "labels_not_printed",
          "labels-not-printed:" + r[0],
          n + (n == 1 ? " label" : " labels") + " never printed (batch " + r[1] + ")",
          "Print them again, mark them printed, or cancel the batch.",
          "tag_batch",
          (UUID) r[0])) {
        created++;
      }
    }
    return created;
  }

  /** Warranty ending within a threshold: one alert for the smallest threshold reached. */
  int warranty(Handle h) {
    List<Integer> days = new ArrayList<>();
    JsonNode n = SettingsService.get(h, "warranty.alert_days").orElse(null);
    if (n != null && n.isArray()) {
      n.forEach(x -> days.add(x.asInt()));
    } else {
      days.addAll(List.of(30, 7));
    }
    days.sort(null);
    LocalDate today = today(h);
    int created = 0;
    var rows =
        h.createQuery(
                "SELECT l.id, l.warranty_end, i.id, i.asset_tag, i.name FROM purchase_lines l JOIN items i ON i.id = l.item_id"
                    + " WHERE l.deleted_at IS NULL AND i.deleted_at IS NULL AND l.warranty_end BETWEEN :a AND :b"
                    + " AND i.status NOT IN ('sold','disposed','lost')")
            .bind("a", today)
            .bind("b", today.plusDays(days.isEmpty() ? 30 : days.get(days.size() - 1)))
            .map(
                (rs, c) ->
                    new Object[] {
                      UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                      rs.getDate(2).toLocalDate(),
                      UuidArgumentFactory.fromBytes(rs.getBytes(3)),
                      rs.getString(4),
                      rs.getString(5)
                    })
            .list();
    for (Object[] r : rows) {
      LocalDate end = (LocalDate) r[1];
      long left = ChronoUnit.DAYS.between(today, end);
      Integer threshold = days.stream().filter(d -> left <= d).findFirst().orElse(null);
      if (threshold == null) {
        continue;
      }
      if (NotificationService.create(
          h,
          "warranty_expiring",
          "warranty:" + r[0] + ":" + threshold,
          "Warranty of " + r[3] + " " + r[4] + " ends in " + left + " day" + (left == 1 ? "" : "s"),
          "Warranty end: " + end,
          "item",
          (UUID) r[2])) {
        created++;
      }
    }
    return created;
  }

  int maintenance(Handle h) {
    LocalDate today = today(h);
    int created = 0;
    for (MaintenanceService.Due d : MaintenanceService.due(h, today, 60)) {
      if (d.dueOn().isBefore(today)) {
        String wk = week(today);
        if (NotificationService.create(
            h,
            "maintenance_overdue",
            "maint-over:" + d.planId() + ":" + d.itemId() + ":" + wk,
            "Overdue: " + d.title() + " on " + d.assetTag() + " " + d.itemName(),
            "Was due " + d.dueOn() + ".",
            "item",
            d.itemId())) {
          created++;
        }
      } else if (!d.dueOn().isAfter(today.plusDays(d.remindDays()))) {
        if (NotificationService.create(
            h,
            "maintenance_due",
            "maint:" + d.planId() + ":" + d.itemId() + ":" + d.dueOn(),
            "Due " + d.dueOn() + ": " + d.title() + " on " + d.assetTag() + " " + d.itemName(),
            null,
            "item",
            d.itemId())) {
          created++;
        }
      }
    }
    return created;
  }

  int loans(Handle h) {
    LocalDate today = today(h);
    int created = 0;
    var rows =
        h.createQuery(
                "SELECT l.id, l.borrower_name, l.due_on, i.id, i.asset_tag, i.name FROM loans l JOIN items i ON i.id = l.item_id"
                    + " WHERE l.returned_on IS NULL AND l.due_on IS NOT NULL AND l.due_on <= :t")
            .bind("t", today)
            .map(
                (rs, c) ->
                    new Object[] {
                      UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                      rs.getString(2),
                      rs.getDate(3).toLocalDate(),
                      UuidArgumentFactory.fromBytes(rs.getBytes(4)),
                      rs.getString(5),
                      rs.getString(6)
                    })
            .list();
    for (Object[] r : rows) {
      LocalDate due = (LocalDate) r[2];
      long over = ChronoUnit.DAYS.between(due, today);
      if (NotificationService.create(
          h,
          "loan_overdue",
          "loan:" + r[0] + ":" + week(today),
          (over == 0 ? "Due back today: " : "Overdue " + over + " d: ")
              + r[4]
              + " "
              + r[5]
              + " ("
              + r[1]
              + ")",
          "Due " + due + ".",
          "item",
          (UUID) r[3])) {
        created++;
      }
    }
    return created;
  }

  /**
   * Low stock, once per drop below the threshold: the drop number goes up when the quantity was
   * back at or above the minimum after the last alert.
   */
  int lowStock(Handle h) {
    int created = 0;
    var rows =
        h.createQuery(
                "SELECT i.id, i.asset_tag, i.name, i.quantity, i.min_quantity, i.unit FROM items i"
                    + " WHERE i.deleted_at IS NULL AND i.is_consumable = TRUE AND i.min_quantity IS NOT NULL AND i.quantity < i.min_quantity")
            .map(
                (rs, c) ->
                    new Object[] {
                      UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                      rs.getString(2),
                      rs.getString(3),
                      rs.getBigDecimal(4),
                      rs.getBigDecimal(5),
                      rs.getString(6)
                    })
            .list();
    for (Object[] r : rows) {
      UUID id = (UUID) r[0];
      BigDecimal q = (BigDecimal) r[3];
      BigDecimal min = (BigDecimal) r[4];
      var last =
          h.createQuery(
                  "SELECT dedupe_key, created_at FROM notifications WHERE kind = 'low_stock' AND entity_id = :i ORDER BY created_at DESC LIMIT 1")
              .bind("i", id)
              .map((rs, c) -> new Object[] {rs.getString(1), rs.getTimestamp(2).toInstant()})
              .findOne();
      int drop = 1;
      if (last.isPresent()) {
        String key = (String) last.get()[0];
        int prev = Integer.parseInt(key.substring(key.lastIndexOf(':') + 1));
        drop = recovered(h, id, q, min, (Instant) last.get()[1]) ? prev + 1 : prev;
      }
      if (NotificationService.create(
          h,
          "low_stock",
          "stock:" + id + ":" + drop,
          "Low stock: "
              + r[1]
              + " "
              + r[2]
              + " ("
              + q.stripTrailingZeros().toPlainString()
              + (r[5] == null ? "" : " " + r[5])
              + " left)",
          "Minimum " + min.stripTrailingZeros().toPlainString() + ".",
          "item",
          id)) {
        created++;
      }
    }
    return created;
  }

  /** Walks the movements since {@code since} backwards: was the quantity ever ≥ min again? */
  static boolean recovered(Handle h, UUID itemId, BigDecimal now, BigDecimal min, Instant since) {
    List<BigDecimal> deltas =
        h.createQuery(
                "SELECT delta FROM stock_movements WHERE item_id = :i AND occurred_at > :s ORDER BY occurred_at DESC, id DESC")
            .bind("i", itemId)
            .bind("s", since)
            .mapTo(BigDecimal.class)
            .list();
    BigDecimal q = now;
    for (BigDecimal d : deltas) {
      q = q.subtract(d); // the quantity before this movement
      if (q.compareTo(min) >= 0) {
        return true;
      }
    }
    return false;
  }

  int rmaStale(Handle h) {
    LocalDate today = today(h);
    int created = 0;
    var rows =
        h.createQuery(
                "SELECT r.id, r.case_number, r.sent_on, i.id, i.asset_tag, i.name FROM rma_cases r JOIN items i ON i.id = r.item_id"
                    + " WHERE r.deleted_at IS NULL AND r.outcome IS NULL AND r.sent_on < :d")
            .bind("d", today.minusDays(30))
            .map(
                (rs, c) ->
                    new Object[] {
                      UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                      rs.getString(2),
                      rs.getDate(3).toLocalDate(),
                      UuidArgumentFactory.fromBytes(rs.getBytes(4)),
                      rs.getString(5),
                      rs.getString(6)
                    })
            .list();
    for (Object[] r : rows) {
      if (NotificationService.create(
          h,
          "rma_stale",
          "rma:" + r[0] + ":" + week(today),
          "RMA " + r[1] + " open since " + r[2] + ": " + r[4] + " " + r[5],
          null,
          "item",
          (UUID) r[3])) {
        created++;
      }
    }
    return created;
  }

  int agents(Handle h) {
    LocalDate today = today(h);
    int created = 0;
    List<String> names =
        h.createQuery(
                "SELECT a.name FROM agents a WHERE (a.last_seen_at IS NULL OR a.last_seen_at < :t)"
                    + " AND EXISTS (SELECT 1 FROM printers p WHERE p.agent_name = a.name AND p.deleted_at IS NULL)")
            .bind("t", Instant.now(clock).minus(10, ChronoUnit.MINUTES))
            .mapTo(String.class)
            .list();
    for (String n : names) {
      if (NotificationService.create(
          h,
          "agent_offline",
          "agent:" + n + ":" + today,
          "Print agent " + n + " is offline",
          "No heartbeat for over 10 minutes.",
          null,
          null)) {
        created++;
      }
    }
    return created;
  }

  int printFailed(Handle h) {
    int created = 0;
    var rows =
        h.createQuery(
                "SELECT j.id, p.name, j.error FROM label_jobs j JOIN printers p ON p.id = j.printer_id"
                    + " WHERE j.status = 'failed' AND j.finished_at > :t")
            .bind("t", Instant.now(clock).minus(1, ChronoUnit.DAYS))
            .map(
                (rs, c) ->
                    new Object[] {
                      UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                      rs.getString(2),
                      rs.getString(3)
                    })
            .list();
    for (Object[] r : rows) {
      if (NotificationService.create(
          h,
          "print_failed",
          "print:" + r[0],
          "Print failed on " + r[1],
          (String) r[2],
          "label_job",
          (UUID) r[0])) {
        created++;
      }
    }
    return created;
  }

  /** Daily digest at digest.time (default 08:00 local): everything still open, in one message. */
  int digest(Handle h) {
    if (!SettingsService.getBool(h, "digest.enabled", true)) {
      return 0;
    }
    ZonedDateTime now = ZonedDateTime.now(clock.withZone(zone(h)));
    LocalTime at;
    try {
      at = LocalTime.parse(SettingsService.getString(h, "digest.time", "08:00"));
    } catch (RuntimeException e) {
      at = LocalTime.of(8, 0);
    }
    if (now.toLocalTime().isBefore(at)) {
      return 0;
    }
    LocalDate today = now.toLocalDate();
    List<String> lines = new ArrayList<>();
    for (MaintenanceService.Due d : MaintenanceService.due(h, today, 7)) {
      lines.add(
          (d.dueOn().isBefore(today) ? "OVERDUE " : "due ")
              + d.dueOn()
              + "  "
              + d.title()
              + " – "
              + d.assetTag()
              + " "
              + d.itemName());
    }
    h.createQuery(
            "SELECT l.warranty_end, i.asset_tag, i.name FROM purchase_lines l JOIN items i ON i.id = l.item_id"
                + " WHERE l.deleted_at IS NULL AND i.deleted_at IS NULL AND l.warranty_end BETWEEN :a AND :b"
                + " AND i.status NOT IN ('sold','disposed','lost') ORDER BY l.warranty_end")
        .bind("a", today)
        .bind("b", today.plusDays(30))
        .map(
            (rs, c) ->
                lines.add(
                    "warranty ends "
                        + rs.getDate(1)
                        + "  "
                        + rs.getString(2)
                        + " "
                        + rs.getString(3)))
        .list();
    h.createQuery(
            "SELECT l.due_on, l.borrower_name, i.asset_tag FROM loans l JOIN items i ON i.id = l.item_id"
                + " WHERE l.returned_on IS NULL AND l.due_on < :t ORDER BY l.due_on")
        .bind("t", today)
        .map(
            (rs, c) ->
                lines.add(
                    "loan overdue since "
                        + rs.getDate(1)
                        + "  "
                        + rs.getString(3)
                        + " ("
                        + rs.getString(2)
                        + ")"))
        .list();
    if (lines.isEmpty()) {
      return 0;
    }
    return NotificationService.create(
            h,
            "digest",
            "digest:" + today,
            "HomelabInv daily digest – " + lines.size() + " open",
            String.join("\n", lines),
            null,
            null)
        ? 1
        : 0;
  }

  /** Kinds folded into the digest instead of being sent one by one (when the digest is on). */
  static final List<String> DIGESTED =
      List.of("warranty_expiring", "maintenance_due", "maintenance_overdue");

  /** Sends new notifications to their channels and records each channel as sent. */
  public int sendPending() {
    return db.jdbi()
        .withHandle(
            h -> {
              int sent = 0;
              boolean digestOn = SettingsService.getBool(h, "digest.enabled", true);
              for (NotificationService.Notification n : NotificationService.unsent(h)) {
                List<String> want = Channels.enabledFor(h, n.kind());
                if (digestOn && DIGESTED.contains(n.kind())) {
                  want = List.of();
                }
                List<String> done = new ArrayList<>(n.sentChannels());
                boolean changed = false;
                for (String c : want) {
                  if (done.contains(c)) {
                    continue;
                  }
                  try {
                    Channels.send(
                        c,
                        Channels.config(h, c).orElseThrow(),
                        new Channels.Message(n.kind(), n.title(), n.body()));
                    done.add(c);
                    changed = true;
                    sent++;
                  } catch (Exception e) {
                    LOG.warn("sending {} via {} failed: {}", n.dedupeKey(), c, e.getMessage());
                  }
                }
                if (changed) {
                  NotificationService.markSent(h, n.id(), done);
                }
              }
              return sent;
            });
  }
}
