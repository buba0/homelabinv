package dev.homelabinv.core.search;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.repo.LocationDao;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.util.AssetTags;
import dev.homelabinv.core.util.Macs;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * The toolbar search (SPEC 10.1): exact matches first (tag, serial, MAC, IP, hostname), then
 * full-text, then a LIKE fallback when full-text finds fewer than 5. Grouped: items (8), locations
 * (4), notes (4). Archived items last.
 */
public final class GlobalSearch {
  /** A note hit: the note id, its item or location, and a snippet. */
  public record NoteHit(
      UUID noteId, UUID itemId, String itemTag, UUID locationId, String snippet) {}

  /**
   * LABEL-REASSIGN 6.5: an earlier owner of the searched code, "Formerly on Mouse A (until
   * 2026-12-09)". {@code itemCodeNow} is that item's code today (null when it was purged).
   */
  public record Former(
      String code, UUID itemId, String itemName, String itemCodeNow, java.time.Instant until) {
    /** "Formerly on Mouse A (until 2026-12-09)". */
    public String text() {
      return "Formerly on "
          + itemName
          + (until == null
              ? ""
              : " (until " + java.time.LocalDate.ofInstant(until, java.time.ZoneOffset.UTC) + ")");
    }
  }

  /**
   * PENDING-LABELS 4.3: a label that isn't an item, in its own group "Pending labels" below the
   * items. {@code summary} is the draft's summary (may be empty).
   */
  public record LabelHit(
      String code, LabelPoolService.State state, String summary, String draftLocationCode) {}

  /**
   * Grouped results; {@code formerly} lists earlier owners of a searched code, newest first; {@code
   * labels} are pending (or not printed) labels whose code, number or draft matches.
   */
  public record Results(
      List<Item> items,
      List<Location> locations,
      List<NoteHit> notes,
      int totalItems,
      List<Former> formerly,
      List<LabelHit> labels) {
    public Results(List<Item> items, List<Location> locations, List<NoteHit> notes, int total) {
      this(items, locations, notes, total, List.of(), List.of());
    }

    public Results(
        List<Item> items,
        List<Location> locations,
        List<NoteHit> notes,
        int total,
        List<Former> formerly) {
      this(items, locations, notes, total, formerly, List.of());
    }
  }

  /**
   * Pending labels for the search (4.3): the query as a code or a number (5.1 forms), then labels
   * whose draft values contain it. Filled labels are items; thrown-away ones are left out.
   */
  static List<LabelHit> labels(Handle h, String t) {
    java.util.Map<String, LabelHit> out = new LinkedHashMap<>();
    for (String code : LabelPoolService.resolveTyped(h, t)) {
      LabelPoolService.find(h, code, false).ifPresent(l -> add(out, l));
    }
    if (t.length() >= 2 && out.size() < 4) {
      String like = "%" + t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
      List<String> codes =
          h.createQuery(
                  "SELECT asset_tag FROM tag_pool WHERE state IN ('pending','reserved')"
                      + " AND draft IS NOT NULL AND JSON_SEARCH(draft, 'one', :l) IS NOT NULL"
                      + " ORDER BY asset_tag LIMIT 4")
              .bind("l", like)
              .mapTo(String.class)
              .list();
      for (String code : codes) {
        LabelPoolService.find(h, code, false).ifPresent(l -> add(out, l));
      }
    }
    return List.copyOf(out.values()).subList(0, Math.min(4, out.size()));
  }

  private static void add(java.util.Map<String, LabelHit> out, LabelPoolService.Label l) {
    if (l.state() != LabelPoolService.State.PENDING
        && l.state() != LabelPoolService.State.RESERVED) {
      return;
    }
    out.putIfAbsent(
        l.code(),
        new LabelHit(
            l.code(),
            l.state(),
            l.hasDraft() ? l.draft().summary(null) : "",
            l.draftLocationCode()));
  }

  private final Database db;

  public GlobalSearch(Database db) {
    this.db = db;
  }

  public Results search(String text) {
    String t = text == null ? "" : text.trim();
    if (t.isEmpty()) {
      return new Results(List.of(), List.of(), List.of(), 0);
    }
    return db.jdbi().withHandle(h -> search(h, t));
  }

  /** Earlier owners of {@code t} when it is shaped like a code (LABEL-REASSIGN 6.5). */
  static List<Former> formerly(Handle h, String t, int digits) {
    var tag = AssetTags.normalise(t, digits);
    if (tag.isEmpty()) {
      return List.of();
    }
    ItemDao dao = new ItemDao(h);
    UUID owner = dao.findByTag(tag.get()).map(Item::id).orElse(null);
    List<Former> out = new ArrayList<>();
    java.util.Set<UUID> seen = new java.util.HashSet<>();
    for (var row : dev.homelabinv.core.repo.TagHistoryDao.forCode(h, tag.get())) {
      if (row.open() || row.itemId().equals(owner) || !seen.add(row.itemId())) {
        continue;
      }
      Item now = dao.findAnyById(row.itemId()).orElse(null);
      out.add(
          new Former(
              tag.get(),
              row.itemId(),
              now == null ? row.itemName() : now.name(),
              now == null ? null : now.assetTag(),
              row.unassignedAt()));
      if (out.size() >= 4) {
        break;
      }
    }
    return List.copyOf(out);
  }

  static Results search(Handle h, String t) {
    Map<UUID, Item> hits = new LinkedHashMap<>();
    ItemDao dao = new ItemDao(h);
    int digits = SettingsService.get(h, "tag.digits").map(n -> n.asInt(6)).orElse(6);
    // 1. exact
    AssetTags.normalise(t, digits).flatMap(dao::findByTag).ifPresent(i -> hits.put(i.id(), i));
    for (Item i : dao.findBySerial(t)) {
      hits.putIfAbsent(i.id(), i);
    }
    Macs.normalise(t).ifPresent(m -> dao.findByMac(m).forEach(i -> hits.putIfAbsent(i.id(), i)));
    h.createQuery(
            "SELECT "
                + ItemDao.COLS
                + " FROM items i WHERE i.deleted_at IS NULL"
                + " AND (i.hostname = :t OR i.primary_ip = :t"
                + " OR EXISTS (SELECT 1 FROM interfaces f WHERE f.item_id = i.id AND f.ip = :t))"
                + " ORDER BY i.archived LIMIT 8")
        .bind("t", t)
        .map(ItemDao.MAPPER)
        .forEach(i -> hits.putIfAbsent(i.id(), i));
    // 2. full-text, each word with a trailing *
    StringBuilder ft = new StringBuilder();
    for (String w : t.split("\\s+")) {
      String clean = w.replaceAll("[^\\p{L}\\p{N}]", "");
      if (clean.length() >= 2) {
        ft.append('+').append(clean).append("* ");
      }
    }
    if (!ft.isEmpty()) {
      h.createQuery(
              "SELECT "
                  + ItemDao.COLS
                  + " FROM items i WHERE i.deleted_at IS NULL AND MATCH(i.asset_tag,"
                  + " i.name, i.model, i.part_number, i.serial_number, i.hostname, i.description)"
                  + " AGAINST(:q IN BOOLEAN MODE) ORDER BY i.archived, MATCH(i.asset_tag, i.name,"
                  + " i.model, i.part_number, i.serial_number, i.hostname, i.description)"
                  + " AGAINST(:q IN BOOLEAN MODE) DESC LIMIT 20")
          .bind("q", ft.toString().trim())
          .map(ItemDao.MAPPER)
          .forEach(i -> hits.putIfAbsent(i.id(), i));
    }
    // tags and location codes
    h.createQuery(
            "SELECT "
                + ItemDao.COLS
                + " FROM items i JOIN item_tags it ON it.item_id = i.id"
                + " JOIN tags tg ON tg.id = it.tag_id WHERE i.deleted_at IS NULL AND tg.name = :t"
                + " ORDER BY i.archived LIMIT 8")
        .bind("t", t.toLowerCase(java.util.Locale.ROOT))
        .map(ItemDao.MAPPER)
        .forEach(i -> hits.putIfAbsent(i.id(), i));
    // 3. LIKE fallback for short words
    if (hits.size() < 5) {
      String like = "%" + t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
      h.createQuery(
              "SELECT "
                  + ItemDao.COLS
                  + " FROM items i WHERE i.deleted_at IS NULL AND (i.name LIKE :l"
                  + " OR i.model LIKE :l OR i.serial_number LIKE :l OR i.hostname LIKE :l)"
                  + " ORDER BY i.archived, i.name LIMIT 20")
          .bind("l", like)
          .map(ItemDao.MAPPER)
          .forEach(i -> hits.putIfAbsent(i.id(), i));
    }
    List<Item> all = new ArrayList<>(hits.values());
    // archived last, otherwise keep rank order
    List<Item> sorted = new ArrayList<>(all.stream().filter(i -> !i.archived()).toList());
    sorted.addAll(all.stream().filter(Item::archived).toList());
    List<Item> items = sorted.size() > 8 ? sorted.subList(0, 8) : sorted;
    String likeAll = "%" + t.replace("%", "\\%").replace("_", "\\_") + "%";
    List<Location> locs =
        h.createQuery(
                "SELECT "
                    + LocationDao.COLS
                    + " FROM locations WHERE deleted_at IS NULL"
                    + " AND (code LIKE :l OR name LIKE :l) ORDER BY code = :t DESC, depth, code LIMIT 4")
            .bind("l", likeAll)
            .bind("t", t.toUpperCase(java.util.Locale.ROOT))
            .map(new LocationDao.Mapper())
            .list();
    List<NoteHit> notes = new ArrayList<>();
    if (!ft.isEmpty()) {
      notes =
          h.createQuery(
                  "SELECT n.id, n.item_id, i.asset_tag, n.location_id, LEFT(n.body, 120) AS snip"
                      + " FROM notes n LEFT JOIN items i ON i.id = n.item_id"
                      + " WHERE n.deleted_at IS NULL AND MATCH(n.body) AGAINST(:q IN BOOLEAN MODE)"
                      + " LIMIT 4")
              .bind("q", ft.toString().trim())
              .map(
                  (rs, ctx) ->
                      new NoteHit(
                          dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                              rs.getBytes("id")),
                          dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                              rs.getBytes("item_id")),
                          rs.getString("asset_tag"),
                          dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                              rs.getBytes("location_id")),
                          rs.getString("snip").replaceAll("\\s+", " ")))
              .list();
    }
    return new Results(
        List.copyOf(items), locs, notes, sorted.size(), formerly(h, t, digits), labels(h, t));
  }
}
