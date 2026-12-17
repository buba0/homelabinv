package dev.homelabinv.core.scan;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.HistoryRecorder;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.Permissions;
import dev.homelabinv.core.service.StatusService;
import dev.homelabinv.core.service.StockService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Audit mode, a stock check of one location (SPEC 7.5). */
public final class AuditService {
  /** An audit session row. */
  public record Session(
      UUID id,
      UUID locationId,
      String locationCode,
      boolean includeChildren,
      String startedBy,
      Instant startedAt,
      Instant finishedAt,
      String status,
      String name,
      boolean fromFilter) {
    public Session(
        UUID id,
        UUID locationId,
        String locationCode,
        boolean includeChildren,
        String startedBy,
        Instant startedAt,
        Instant finishedAt,
        String status) {
      this(
          id,
          locationId,
          locationCode,
          includeChildren,
          startedBy,
          startedAt,
          finishedAt,
          status,
          null,
          false);
    }

    public boolean open() {
      return "open".equals(status);
    }

    /** What the audit is called: its name (filter audits), else the location code. */
    public String title() {
      if (name != null && !name.isBlank()) {
        return name;
      }
      return locationCode == null ? "audit" : locationCode;
    }

    /** Where it happens, for messages: the location code, else "audit <name>". */
    String place() {
      return locationCode != null ? locationCode : "audit " + title();
    }
  }

  /**
   * One scan's outcome. {@code item} is null for unknown codes. {@code oldLabel} is the explanation
   * when the code is a retired label (LABEL-REASSIGN 6.4): {@link #scan} still reports such a scan
   * as {@code unknown} (that is what is stored), {@link #state} lists it as {@code old_label}. In
   * the same way a pending label (PENDING-LABELS 7.7) is stored as {@code unknown} and listed as
   * {@code unused_label}, with {@code unusedLabel} saying "Unused label found at …".
   */
  public record ScanOutcome(
      String result, Item item, String code, String livesIn, String oldLabel, String unusedLabel) {
    public ScanOutcome(String result, Item item, String code, String livesIn) {
      this(result, item, code, livesIn, null, null);
    }

    public ScanOutcome(String result, Item item, String code, String livesIn, String oldLabel) {
      this(result, item, code, livesIn, oldLabel, null);
    }

    /** True for a retired code ("Old label found"). */
    public boolean isOldLabel() {
      return oldLabel != null;
    }

    /** True for a pending label ("Unused label found", 7.7). */
    public boolean isUnusedLabel() {
      return unusedLabel != null;
    }
  }

  /** The three lists of the audit window. */
  public record State(
      Session session,
      List<Item> expected,
      List<Item> found,
      List<ScanOutcome> problems,
      int expectedTotal) {
    public int foundCount() {
      return expectedTotal - expected.size();
    }
  }

  /**
   * Finish summary: X found, Y missing, Z moved here, W unknown, V old labels found, U unused
   * labels found.
   */
  public record Summary(
      int found,
      List<Item> missing,
      int movedHere,
      int unknown,
      List<String> notes,
      int oldLabels,
      int unusedLabels) {
    public Summary(
        int found,
        List<Item> missing,
        int movedHere,
        int unknown,
        List<String> notes,
        int oldLabels) {
      this(found, missing, movedHere, unknown, notes, oldLabels, 0);
    }

    public Summary(int found, List<Item> missing, int movedHere, int unknown, List<String> notes) {
      this(found, missing, movedHere, unknown, notes, 0, 0);
    }

    public Summary(int found, List<Item> missing, int movedHere, int unknown) {
      this(found, missing, movedHere, unknown, List.of(), 0, 0);
    }
  }

  /**
   * "Unused label found at Rack A" for an audit scan of a pending or not-printed label (PENDING-
   * LABELS 7.7), or null.
   */
  static String unusedLabel(Handle h, String code, String where) {
    try {
      return ScanService.resolve(h, code) instanceof ScanResult.PendingLabel p
          ? "Unused label found at " + where + ": " + p.code()
          : null;
    } catch (RuntimeException e) {
      return null;
    }
  }

  /** The retired-code explanation for an unknown scan, or null (LABEL-REASSIGN 6.4). */
  static String oldLabel(Handle h, String code) {
    try {
      return ScanService.resolve(h, code) instanceof ScanResult.RetiredCode rc ? rc.text() : null;
    } catch (RuntimeException e) {
      return null;
    }
  }

  private final Database db;

  public AuditService(Database db) {
    this.db = db;
  }

  /** Filter audits (V16) may have no location: left join. */
  static final String SESSION_SQL =
      "SELECT s.id, s.location_id, l.code, s.include_children, u.username, s.started_at, s.finished_at, s.status,"
          + " s.name, s.expected_ids IS NOT NULL"
          + " FROM audit_sessions s LEFT JOIN locations l ON l.id = s.location_id"
          + " LEFT JOIN app_users u ON u.id = s.started_by ";

  static Session mapSession(java.sql.ResultSet rs) throws java.sql.SQLException {
    java.sql.Timestamp fin = rs.getTimestamp(7);
    return new Session(
        UuidArgumentFactory.fromBytes(rs.getBytes(1)),
        UuidArgumentFactory.fromBytes(rs.getBytes(2)),
        rs.getString(3),
        rs.getBoolean(4),
        rs.getString(5),
        rs.getTimestamp(6).toInstant(),
        fin == null ? null : fin.toInstant(),
        rs.getString(8),
        rs.getString(9),
        rs.getBoolean(10));
  }

  /** Starts an audit, or returns the one already open for this location (it survives restarts). */
  public Session start(Actor actor, UUID locationId, boolean includeChildren) {
    Permissions.require(actor, Action.RUN_AUDITS);
    return db.tx(
        h -> {
          LocationService.get(h, locationId);
          Optional<Session> open =
              // a filter audit held at this place is not the place's audit (FILTERS 7.2)
              h.createQuery(
                      SESSION_SQL
                          + "WHERE s.location_id = :l AND s.status = 'open'"
                          + " AND s.expected_ids IS NULL")
                  .bind("l", locationId)
                  .map((rs, c) -> mapSession(rs))
                  .findFirst();
          if (open.isPresent()) {
            return open.get();
          }
          UUID id = Ids.newId();
          h.createUpdate(
                  "INSERT INTO audit_sessions (id, location_id, include_children, started_by) VALUES (:id, :l, :c, :u)")
              .bind("id", id)
              .bind("l", locationId)
              .bind("c", includeChildren)
              .bind("u", actor.userId())
              .execute();
          return session(h, id);
        });
  }

  /**
   * FILTERS 7.2 "New audit from filter": the expected items are the filter's result now (a snapshot
   * of their ids), not a location's contents. {@code locationId} is optional: where the audit
   * happens, for "Move it here"; without one, misplaced items are only reported. {@code name}
   * titles the audit (e.g. the view's name). Always a new audit; an empty result is refused.
   */
  public Session startFromFilter(
      Actor actor, String name, dev.homelabinv.core.filter.FilterSpec spec, UUID locationId) {
    Permissions.require(actor, Action.RUN_AUDITS);
    if (spec == null) {
      throw new ValidationException("filter_missing", "filter", "Pick a filter or a view.");
    }
    String title =
        name == null || name.isBlank() ? "Filter audit" : name.strip().replaceAll("\\s+", " ");
    if (title.length() > 160) {
      title = title.substring(0, 159) + "…";
    }
    String t = title;
    return db.tx(
        h -> {
          if (locationId != null) {
            LocationService.get(h, locationId);
          }
          List<String> ids = new ArrayList<>();
          for (var r :
              dev.homelabinv.core.search.SearchService.all(
                  h, spec, dev.homelabinv.core.search.ItemSearchDao.Sort.parse("asset_tag"))) {
            ids.add(r.item().id().toString());
          }
          if (ids.isEmpty()) {
            throw new ValidationException(
                "audit_empty",
                "filter",
                "No items match this filter, so there is nothing to audit.");
          }
          UUID id = Ids.newId();
          h.createUpdate(
                  "INSERT INTO audit_sessions (id, location_id, include_children, started_by, name,"
                      + " filter_spec, expected_ids)"
                      + " VALUES (:id, :l, FALSE, :u, :n, CAST(:f AS JSON), CAST(:e AS JSON))")
              .bind("id", id)
              .bind("l", locationId)
              .bind("u", actor.userId())
              .bind("n", t)
              .bind("f", spec.json())
              .bind("e", dev.homelabinv.core.util.Json.write(ids))
              .execute();
          return session(h, id);
        });
  }

  public Session session(UUID id) {
    return db.jdbi().withHandle(h -> session(h, id));
  }

  static Session session(Handle h, UUID id) {
    return h.createQuery(SESSION_SQL + "WHERE s.id = :id")
        .bind("id", id)
        .map((rs, c) -> mapSession(rs))
        .findOne()
        .orElseThrow(() -> new NotFoundException("Audit not found."));
  }

  public List<Session> forLocation(UUID locationId) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(SESSION_SQL + "WHERE s.location_id = :l ORDER BY s.started_at DESC")
                    .bind("l", locationId)
                    .map((rs, c) -> mapSession(rs))
                    .list());
  }

  /** The user's open audits, newest first (for {@code inv audit scan} without an id). */
  public List<Session> openFor(Actor actor) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        SESSION_SQL
                            + "WHERE s.status = 'open' AND s.started_by = :u ORDER BY s.started_at DESC")
                    .bind("u", actor.userId())
                    .map((rs, c) -> mapSession(rs))
                    .list());
  }

  /** Last finished audit time per location id (dashboard "Last audited"). */
  public Map<UUID, Instant> lastAudited() {
    return db.jdbi()
        .withHandle(
            h -> {
              Map<UUID, Instant> m = new LinkedHashMap<>();
              h.createQuery(
                      "SELECT location_id, MAX(finished_at) FROM audit_sessions WHERE status = 'finished'"
                          + " AND location_id IS NOT NULL AND expected_ids IS NULL"
                          + " GROUP BY location_id")
                  .map(
                      (rs, c) -> {
                        m.put(
                            UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                            rs.getTimestamp(2).toInstant());
                        return 1;
                      })
                  .list();
              return m;
            });
  }

  // ---------- state ----------

  /** Items that should be here: in the location (and sub-locations), not archived. */
  static List<Item> expectedAll(Handle h, Session s) {
    if (s.fromFilter()) {
      return expectedFromFilter(h, s.id());
    }
    Location l = LocationService.get(h, s.locationId());
    List<Item> all =
        s.includeChildren()
            ? new ItemDao(h).underPath(l.path(), false)
            : new ItemDao(h).inLocation(l.id());
    return all.stream().filter(i -> !i.status().archived() && i.status() != Status.LOST).toList();
  }

  /**
   * A filter audit's expected items: the snapshot taken at the start, minus items deleted since.
   * Not narrowed by status: the filter chose them (it may well be "status:lost").
   */
  static List<Item> expectedFromFilter(Handle h, UUID sessionId) {
    String json =
        h.createQuery("SELECT CAST(expected_ids AS CHAR) FROM audit_sessions WHERE id = :id")
            .bind("id", sessionId)
            .mapTo(String.class)
            .one();
    List<UUID> ids =
        dev.homelabinv.core.util.Json.readStringList(json).stream().map(UUID::fromString).toList();
    List<Item> out = new ArrayList<>();
    for (int k = 0; k < ids.size(); k += 500) {
      List<UUID> chunk = ids.subList(k, Math.min(ids.size(), k + 500));
      out.addAll(
          h.createQuery(
                  "SELECT "
                      + ItemDao.COLS
                      + " FROM items i WHERE i.deleted_at IS NULL AND i.id IN (<ids>)"
                      + " ORDER BY i.asset_tag")
              .bindList("ids", chunk)
              .map(ItemDao.MAPPER)
              .list());
    }
    return out;
  }

  record Scan(UUID itemId, String raw, String result) {}

  static List<Scan> scans(Handle h, UUID sessionId) {
    return h.createQuery(
            "SELECT item_id, raw_code, result FROM audit_scans WHERE session_id = :s ORDER BY scanned_at, id")
        .bind("s", sessionId)
        .map(
            (rs, c) ->
                new Scan(
                    UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                    rs.getString(2),
                    rs.getString(3)))
        .list();
  }

  /** Item ids counted as found: scanned found/misplaced items and everything inside them. */
  static Set<UUID> foundIds(Handle h, List<Scan> scans) {
    Set<UUID> ids = new LinkedHashSet<>();
    ItemDao dao = new ItemDao(h);
    for (Scan s : scans) {
      if (s.itemId() != null && ("found".equals(s.result()) || "misplaced".equals(s.result()))) {
        ids.add(s.itemId());
        ids.addAll(dao.descendantIds(s.itemId()));
      }
    }
    return ids;
  }

  public State state(UUID sessionId) {
    return db.jdbi().withHandle(h -> state(h, sessionId));
  }

  static State state(Handle h, UUID sessionId) {
    Session s = session(h, sessionId);
    List<Item> expected = expectedAll(h, s);
    List<Scan> scans = scans(h, sessionId);
    Set<UUID> found = foundIds(h, scans);
    List<Item> notYet = new ArrayList<>();
    List<Item> got = new ArrayList<>();
    for (Item i : expected) {
      (found.contains(i.id()) ? got : notYet).add(i);
    }
    ItemDao dao = new ItemDao(h);
    Set<UUID> expectedIds = new HashSet<>();
    expected.forEach(i -> expectedIds.add(i.id()));
    List<ScanOutcome> problems = new ArrayList<>();
    for (Scan sc : scans) {
      if ("unknown".equals(sc.result())) {
        String unused = unusedLabel(h, sc.raw(), s.place());
        if (unused != null) {
          problems.add(new ScanOutcome("unused_label", null, sc.raw(), null, null, unused));
          continue;
        }
        String old = oldLabel(h, sc.raw());
        problems.add(
            new ScanOutcome(old == null ? "unknown" : "old_label", null, sc.raw(), null, old));
      } else if ("misplaced".equals(sc.result()) && sc.itemId() != null) {
        Item i = dao.findById(sc.itemId()).orElse(null);
        if (i != null && !expectedIds.contains(i.id())) {
          problems.add(new ScanOutcome("misplaced", i, sc.raw(), where(h, i)));
        } else if (i != null) {
          got.add(i); // moved here since
        }
      }
    }
    return new State(s, notYet, got, problems, expected.size());
  }

  static String where(Handle h, Item i) {
    if (i.locationId() == null) {
      return null;
    }
    return LocationService.get(h, i.locationId()).code();
  }

  // ---------- scanning ----------

  public ScanOutcome scan(Actor actor, UUID sessionId, String raw) {
    Permissions.require(actor, Action.RUN_AUDITS);
    return db.tx(
        h -> {
          Session s = session(h, sessionId);
          if (!s.open()) {
            throw new ValidationException(
                "audit_closed", "audit", "This audit is " + s.status() + ".");
          }
          String code = ScanService.normalise(raw);
          ScanResult r = ScanService.resolve(h, code);
          Item item = r instanceof ScanResult.ItemHit hit ? hit.item() : null;
          String result;
          String livesIn = null;
          List<Scan> scans = scans(h, sessionId);
          if (item == null) {
            boolean dup = scans.stream().anyMatch(x -> x.itemId() == null && x.raw().equals(code));
            result = dup ? "duplicate" : "unknown";
          } else if (foundIds(h, scans).contains(item.id())) {
            result = "duplicate";
          } else if (expectedAll(h, s).stream().anyMatch(x -> x.id().equals(item.id()))) {
            result = "found";
          } else {
            result = "misplaced";
            livesIn = where(h, item);
          }
          h.createUpdate(
                  "INSERT INTO audit_scans (id, session_id, item_id, raw_code, result) VALUES (:id, :s, :i, :r, :res)")
              .bind("id", Ids.newId())
              .bind("s", sessionId)
              .bind("i", item == null ? null : item.id())
              .bind("r", code)
              .bind("res", result)
              .execute();
          if (item != null && !"duplicate".equals(result)) {
            Map<String, Object> ch = new LinkedHashMap<>();
            ch.put("audit", s.title());
            ch.put("result", result);
            HistoryRecorder.record(h, actor, "item", item.id(), "scan", ch);
          }
          return new ScanOutcome(
              result,
              item,
              code,
              livesIn,
              "unknown".equals(result) && r instanceof ScanResult.RetiredCode rc ? rc.text() : null,
              "unknown".equals(result) && r instanceof ScanResult.PendingLabel p
                  ? "Unused label found at " + s.place() + ": " + p.code()
                  : null);
        });
  }

  /** Audit "Set draft location here" for an unused label (7.7): the audited place. */
  public java.util.UUID tagHere(Actor actor, UUID sessionId, String code) {
    Session s = located(session(sessionId));
    return new dev.homelabinv.core.service.LabelPoolService(db)
        .tagAt(actor, code, s.locationId(), null, null);
  }

  /** "Move it here" for a misplaced item. */
  public Item moveHere(Actor actor, UUID sessionId, UUID itemId) {
    Session s = located(session(sessionId));
    return new ItemService(db).move(actor, List.of(itemId), s.locationId(), null).get(0);
  }

  /** A filter audit without a location has no "here" (FILTERS 7.2). */
  static Session located(Session s) {
    if (s.locationId() == null) {
      throw new ValidationException(
          "audit_no_location",
          "audit",
          "This audit (" + s.title() + ") has no location, so there is no \"here\" to move to.");
    }
    return s;
  }

  /** A consumable's counted quantity: the difference becomes an {@code audit} stock movement. */
  public Item count(Actor actor, UUID sessionId, UUID itemId, BigDecimal counted) {
    Permissions.require(actor, Action.RUN_AUDITS);
    return db.tx(
        h -> {
          Item i =
              new ItemDao(h)
                  .findById(itemId)
                  .orElseThrow(() -> new NotFoundException("Item not found."));
          BigDecimal have = i.quantity() == null ? BigDecimal.ZERO : i.quantity();
          BigDecimal delta = counted.subtract(have);
          if (delta.signum() == 0) {
            return i;
          }
          return StockService.move(
              h, actor, itemId, delta, "audit", "audit " + session(h, sessionId).title());
        });
  }

  public Summary finish(Actor actor, UUID sessionId) {
    Permissions.require(actor, Action.RUN_AUDITS);
    return db.tx(
        h -> {
          State st = state(h, sessionId);
          List<Scan> scans = scans(h, sessionId);
          int moved = 0;
          Set<UUID> expectedNow = new HashSet<>();
          expectedAll(h, st.session()).forEach(i -> expectedNow.add(i.id()));
          for (Scan sc : scans) {
            if ("misplaced".equals(sc.result())
                && sc.itemId() != null
                && expectedNow.contains(sc.itemId())) {
              moved++;
            }
          }
          int unknown = 0;
          int oldLabels = 0;
          int unused = 0;
          for (Scan sc : scans) {
            if ("unknown".equals(sc.result())) {
              if (unusedLabel(h, sc.raw(), "") != null) {
                unused++;
              } else if (oldLabel(h, sc.raw()) != null) {
                oldLabels++;
              } else {
                unknown++;
              }
            }
          }
          h.createUpdate(
                  "UPDATE audit_sessions SET status = 'finished', finished_at = UTC_TIMESTAMP(6) WHERE id = :id")
              .bind("id", sessionId)
              .execute();
          // F-04: a missing item whose linked item (pair, accessory) was scanned gets a note
          Set<UUID> scanned = new HashSet<>();
          for (Scan sc : scans) {
            if (sc.itemId() != null && !"unknown".equals(sc.result())) {
              scanned.add(sc.itemId());
            }
          }
          List<String> notes = new java.util.ArrayList<>();
          for (Item miss : st.expected()) {
            for (var v : dev.homelabinv.core.service.LinkService.linksOf(h, miss.id())) {
              if (v.type().moveTogether() != dev.homelabinv.core.domain.LinkType.Together.NEVER
                  && scanned.contains(v.other().id())) {
                notes.add(
                    miss.assetTag()
                        + " is missing but "
                        + v.other().assetTag()
                        + " ("
                        + v.label().toLowerCase(java.util.Locale.ROOT)
                        + ") was scanned");
                break;
              }
            }
          }
          return new Summary(
              st.foundCount(),
              st.expected(),
              moved,
              unknown,
              List.copyOf(notes),
              oldLabels,
              unused);
        });
  }

  public void cancel(Actor actor, UUID sessionId) {
    Permissions.require(actor, Action.RUN_AUDITS);
    db.jdbi()
        .useHandle(
            h ->
                h.createUpdate(
                        "UPDATE audit_sessions SET status = 'cancelled', finished_at = UTC_TIMESTAMP(6) WHERE id = :id AND status = 'open'")
                    .bind("id", sessionId)
                    .execute());
  }

  /**
   * "Mark lost" for a missing item after Finish. {@code lastSeen} null = the day the item was last
   * changed.
   */
  public Item markLost(Actor actor, Item item, java.time.LocalDate lastSeen) {
    StatusService ss = new StatusService(db);
    Map<String, String> f = new LinkedHashMap<>();
    java.time.LocalDate d =
        lastSeen != null
            ? lastSeen
            : item.updatedAt().atZone(java.time.ZoneId.systemDefault()).toLocalDate();
    f.put("last_seen", d.toString());
    return ss.change(
            actor,
            new StatusService.Change(
                item.id(), item.version(), Status.LOST, f, false, "missing in audit", null))
        .item();
  }
}
