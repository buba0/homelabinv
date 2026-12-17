package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.LinkType;
import dev.homelabinv.core.domain.LinkType.Together;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.ItemDao;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jdbi.v3.core.Handle;

/**
 * FIXES F-04: links between items that belong together but don't sit inside each other (a mouse and
 * its USB dongle). Rules: two different, non-consumable items; not twice with the same type;
 * symmetric pairs stored once with {@code a < b}; history on both items; editor role.
 */
public final class LinkService {
  /** One link as seen from one item. */
  public record LinkView(
      UUID linkId,
      LinkType type,
      boolean fromA,
      Item other,
      String otherLocation,
      String note,
      boolean separated) {
    /** "Paired with", "Accessory of", "Accessories" … from this item's side. */
    public String label() {
      return type.nameFrom(fromA);
    }
  }

  /** A linked item offered when moving or changing status, ticked or not. */
  public record Offer(LinkView link, boolean ticked, boolean always) {}

  private static final Pattern CODE = Pattern.compile("^[a-z][a-z0-9_]{1,39}$");
  private static final String TYPE_COLS =
      "id, code, name_forward, name_reverse, symmetric, move_together, status_together,"
          + " print_together, sort_order, version";

  private final Database db;

  public LinkService(Database db) {
    this.db = db;
  }

  // ---------- types ----------

  public List<LinkType> types() {
    return db.jdbi().withHandle(LinkService::types);
  }

  static List<LinkType> types(Handle h) {
    return h.createQuery(
            "SELECT "
                + TYPE_COLS
                + " FROM link_types WHERE deleted_at IS NULL ORDER BY sort_order, code")
        .map((rs, c) -> type(rs))
        .list();
  }

  private static LinkType type(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new LinkType(
        uuid(rs.getBytes("id")),
        rs.getString("code"),
        rs.getString("name_forward"),
        rs.getString("name_reverse"),
        rs.getBoolean("symmetric"),
        Together.parse(rs.getString("move_together")),
        Together.parse(rs.getString("status_together")),
        rs.getBoolean("print_together"),
        rs.getInt("sort_order"),
        rs.getInt("version"));
  }

  public LinkType type(String codeOrName) {
    return db.jdbi().withHandle(h -> type(h, codeOrName));
  }

  static LinkType type(Handle h, String codeOrName) {
    String q = codeOrName == null ? "paired_with" : codeOrName.trim();
    for (LinkType t : types(h)) {
      if (t.code().equalsIgnoreCase(q)
          || t.nameForward().equalsIgnoreCase(q)
          || t.nameReverse().equalsIgnoreCase(q)) {
        return t;
      }
    }
    throw new ValidationException(
        "link_type_unknown",
        "type",
        "No link type '"
            + q
            + "'. Known: "
            + String.join(", ", types(h).stream().map(LinkType::code).toList()));
  }

  /** Adds a link type (editor), e.g. {@code license_for}. */
  public LinkType addType(Actor actor, LinkType t) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    String code = t.code() == null ? "" : t.code().trim().toLowerCase(Locale.ROOT);
    if (!CODE.matcher(code).matches()) {
      throw new ValidationException(
          "link_type_code", "code", "Code: 2–40 of a–z, 0–9 and _, starting with a letter.");
    }
    if (t.nameForward() == null || t.nameForward().isBlank()) {
      throw new ValidationException("link_type_name", "name_forward", "Give the link a name.");
    }
    return db.tx(
        h -> {
          if (h.createQuery(
                      "SELECT COUNT(*) FROM link_types WHERE code = :c AND deleted_at IS NULL")
                  .bind("c", code)
                  .mapTo(Integer.class)
                  .one()
              > 0) {
            throw new ValidationException(
                "link_type_exists", "code", "Link type " + code + " exists.");
          }
          UUID id = Ids.newId();
          h.createUpdate(
                  "INSERT INTO link_types (id, code, name_forward, name_reverse, symmetric, move_together,"
                      + " status_together, print_together, sort_order, created_by, updated_by)"
                      + " VALUES (:id, :code, :f, :r, :s, :m, :st, :p, :o, :by, :by)")
              .bind("id", id)
              .bind("code", code)
              .bind("f", t.nameForward().trim())
              .bind(
                  "r",
                  t.symmetric() || t.nameReverse() == null || t.nameReverse().isBlank()
                      ? t.nameForward().trim()
                      : t.nameReverse().trim())
              .bind("s", t.symmetric())
              .bind("m", (t.moveTogether() == null ? Together.ASK_OFF : t.moveTogether()).db())
              .bind("st", (t.statusTogether() == null ? Together.ASK_OFF : t.statusTogether()).db())
              .bind("p", t.printTogether())
              .bind("o", t.sortOrder() == 0 ? 100 : t.sortOrder())
              .bind("by", actor.userId())
              .execute();
          HistoryRecorder.record(h, actor, "link_type", id, "create", Map.of("code", code));
          return type(h, code);
        });
  }

  /** Deletes a link type (admin); refused while links use it. */
  public void deleteType(Actor actor, UUID id) {
    Permissions.require(actor, Action.MANAGE_CATEGORIES);
    db.useTransaction(
        h -> {
          int used =
              h.createQuery(
                      "SELECT COUNT(*) FROM item_links WHERE type_id = :t AND deleted_at IS NULL")
                  .bind("t", id)
                  .mapTo(Integer.class)
                  .one();
          if (used > 0) {
            throw new ValidationException(
                "link_type_used", "type", used + " link(s) use this type. Unlink them first.");
          }
          h.createUpdate("UPDATE link_types SET deleted_at = UTC_TIMESTAMP(6) WHERE id = :id")
              .bind("id", id)
              .execute();
          HistoryRecorder.record(h, actor, "link_type", id, "delete", Map.of());
        });
  }

  // ---------- links ----------

  /** Links {@code from} to {@code to} with {@code typeCode} (default paired_with). */
  public LinkView link(Actor actor, UUID from, UUID to, String typeCode, String note) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return db.tx(h -> link(h, actor, from, to, typeCode, note));
  }

  static LinkView link(Handle h, Actor actor, UUID from, UUID to, String typeCode, String note) {
    LinkType t = type(h, typeCode);
    ItemDao dao = new ItemDao(h);
    Item a = dao.findById(from).orElseThrow(() -> new NotFoundException("No item " + from));
    Item b = dao.findById(to).orElseThrow(() -> new NotFoundException("No item " + to));
    if (a.id().equals(b.id())) {
      throw new ValidationException("link_self", "item", "An item can't be linked to itself.");
    }
    for (Item i : List.of(a, b)) {
      if (i.consumable()) {
        throw new ValidationException(
            "link_consumable",
            "item",
            i.assetTag() + " is a consumable (tracked by quantity) and can't be linked.");
      }
    }
    if (note != null && note.length() > 200) {
      throw new ValidationException("link_note_long", "note", "Note: up to 200 characters.");
    }
    UUID first = a.id();
    UUID second = b.id();
    if (t.symmetric() && compare(first, second) > 0) {
      first = b.id();
      second = a.id();
    }
    int dup =
        h.createQuery(
                "SELECT COUNT(*) FROM item_links WHERE type_id = :t AND deleted_at IS NULL AND"
                    + " ((a_item_id = :a AND b_item_id = :b)"
                    + (t.symmetric() ? " OR (a_item_id = :b AND b_item_id = :a)" : "")
                    + ")")
            .bind("t", t.id())
            .bind("a", first)
            .bind("b", second)
            .mapTo(Integer.class)
            .one();
    if (dup > 0) {
      throw new ValidationException(
          "link_exists",
          "item",
          a.assetTag() + " and " + b.assetTag() + " are already linked (" + t.nameForward() + ").");
    }
    UUID id = Ids.newId();
    h.createUpdate(
            "INSERT INTO item_links (id, type_id, a_item_id, b_item_id, note, created_by, updated_by)"
                + " VALUES (:id, :t, :a, :b, :n, :by, :by)")
        .bind("id", id)
        .bind("t", t.id())
        .bind("a", first)
        .bind("b", second)
        .bind("n", note == null || note.isBlank() ? null : note.strip())
        .bind("by", actor.userId())
        .execute();
    history(h, actor, "link", t, a, b, note);
    return links(h, a.id()).stream().filter(l -> l.linkId().equals(id)).findFirst().orElseThrow();
  }

  private static void history(
      Handle h, Actor actor, String action, LinkType t, Item a, Item b, String note) {
    Map<String, Object> ca = new LinkedHashMap<>();
    ca.put("type", t.code());
    ca.put("other", b.assetTag());
    if (note != null && !note.isBlank()) {
      ca.put("note", note.strip());
    }
    Map<String, Object> cb = new LinkedHashMap<>(ca);
    cb.put("other", a.assetTag());
    HistoryRecorder.record(h, actor, "item", a.id(), action, ca);
    HistoryRecorder.record(h, actor, "item", b.id(), action, cb);
  }

  /** Removes the links between two items (of {@code typeCode}, or all types); returns how many. */
  public int unlink(Actor actor, UUID x, UUID y, String typeCode) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return db.tx(
        h -> {
          int n = 0;
          for (LinkView l : links(h, x)) {
            if (l.other().id().equals(y)
                && (typeCode == null
                    || l.type().code().equalsIgnoreCase(typeCode)
                    || l.label().equalsIgnoreCase(typeCode))) {
              h.createUpdate(
                      "UPDATE item_links SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by,"
                          + " version = version + 1 WHERE id = :id")
                  .bind("id", l.linkId())
                  .bind("by", actor.userId())
                  .execute();
              Item me = new ItemDao(h).findAnyById(x).orElseThrow();
              history(h, actor, "unlink", l.type(), me, l.other(), null);
              n++;
            }
          }
          if (n == 0) {
            throw new NotFoundException("These items are not linked.");
          }
          return n;
        });
  }

  /** Removes one link by id. */
  public void unlink(Actor actor, UUID linkId) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    db.useTransaction(
        h -> {
          var row =
              h.createQuery(
                      "SELECT a_item_id, b_item_id, type_id FROM item_links WHERE id = :id AND deleted_at IS NULL")
                  .bind("id", linkId)
                  .map(
                      (rs, c) ->
                          new UUID[] {
                            uuid(rs.getBytes(1)), uuid(rs.getBytes(2)), uuid(rs.getBytes(3))
                          })
                  .findOne()
                  .orElseThrow(() -> new NotFoundException("No link " + linkId));
          h.createUpdate(
                  "UPDATE item_links SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by,"
                      + " version = version + 1 WHERE id = :id")
              .bind("id", linkId)
              .bind("by", actor.userId())
              .execute();
          ItemDao dao = new ItemDao(h);
          LinkType t =
              types(h).stream().filter(x -> x.id().equals(row[2])).findFirst().orElseThrow();
          history(
              h,
              actor,
              "unlink",
              t,
              dao.findAnyById(row[0]).orElseThrow(),
              dao.findAnyById(row[1]).orElseThrow(),
              null);
        });
  }

  /** An item's links, grouped by type order. */
  public List<LinkView> links(UUID itemId) {
    return db.jdbi().withHandle(h -> links(h, itemId));
  }

  /** {@link #links(UUID)} inside an open handle (labels, CSV). */
  public static List<LinkView> linksOf(Handle h, UUID itemId) {
    return links(h, itemId);
  }

  static List<LinkView> links(Handle h, UUID itemId) {
    Map<UUID, LinkType> types = new LinkedHashMap<>();
    types(h).forEach(t -> types.put(t.id(), t));
    record Row(UUID id, UUID type, UUID a, UUID b, String note) {}
    List<Row> rows =
        h.createQuery(
                "SELECT id, type_id, a_item_id, b_item_id, note FROM item_links"
                    + " WHERE deleted_at IS NULL AND (a_item_id = :i OR b_item_id = :i)")
            .bind("i", itemId)
            .map(
                (rs, c) ->
                    new Row(
                        uuid(rs.getBytes(1)),
                        uuid(rs.getBytes(2)),
                        uuid(rs.getBytes(3)),
                        uuid(rs.getBytes(4)),
                        rs.getString(5)))
            .list();
    ItemDao dao = new ItemDao(h);
    Item me = dao.findAnyById(itemId).orElse(null);
    List<LinkView> out = new ArrayList<>();
    for (Row r : rows) {
      LinkType t = types.get(r.type());
      boolean fromA = r.a().equals(itemId);
      Item other = dao.findById(fromA ? r.b() : r.a()).orElse(null);
      if (t == null || other == null) {
        continue;
      }
      String loc =
          other.locationId() == null
              ? ""
              : h.createQuery("SELECT code FROM locations WHERE id = :l")
                  .bind("l", other.locationId())
                  .mapTo(String.class)
                  .findOne()
                  .orElse("");
      out.add(new LinkView(r.id(), t, fromA, other, loc, r.note(), separated(t, me, other)));
    }
    out.sort(
        java.util.Comparator.comparingInt((LinkView l) -> l.type().sortOrder())
            .thenComparing(l -> l.other().assetTag()));
    return out;
  }

  /**
   * Two items that move together (paired_with, accessory_of and user types that move together) are
   * separated when they are in different locations and neither is deployed.
   */
  static boolean separated(LinkType t, Item a, Item b) {
    if (a == null
        || b == null
        || !(t.moveTogether() == Together.ASK_ON || t.moveTogether() == Together.ALWAYS)) {
      return false;
    }
    if (a.status() == Status.DEPLOYED || b.status() == Status.DEPLOYED) {
      return false;
    }
    UUID la = a.locationId();
    UUID lb = b.locationId();
    return la != null && lb != null && !la.equals(lb);
  }

  /** Linked items offered when {@code itemIds} move ({@code move}) or change status. */
  public List<Offer> offers(List<UUID> itemIds, boolean move) {
    return db.jdbi()
        .withHandle(
            h -> {
              List<Offer> out = new ArrayList<>();
              List<UUID> seen = new ArrayList<>(itemIds);
              for (UUID id : itemIds) {
                for (LinkView l : links(h, id)) {
                  Together tg = move ? l.type().moveTogether() : l.type().statusTogether();
                  if (!tg.offered() || seen.contains(l.other().id())) {
                    continue;
                  }
                  // one-way types: the accessory follows the device, not the other way round
                  if (!l.type().symmetric() && l.fromA()) {
                    continue;
                  }
                  seen.add(l.other().id());
                  out.add(new Offer(l, tg.ticked(), tg == Together.ALWAYS));
                }
              }
              return out;
            });
  }

  // ---------- lifecycle hooks ----------

  /** Soft-deleting an item soft-deletes its links (FIXES F-04 rule). */
  static void deleteFor(Handle h, UUID itemId) {
    h.createUpdate(
            "UPDATE item_links SET deleted_at = UTC_TIMESTAMP(6), version = version + 1"
                + " WHERE deleted_at IS NULL AND (a_item_id = :i OR b_item_id = :i)")
        .bind("i", itemId)
        .execute();
  }

  /** Restoring an item restores the links deleted with it (when the other item is alive). */
  static void restoreFor(Handle h, UUID itemId, java.time.Instant deletedAt) {
    if (deletedAt == null) {
      return;
    }
    h.createUpdate(
            "UPDATE item_links l SET l.deleted_at = NULL, l.version = l.version + 1"
                + " WHERE l.deleted_at IS NOT NULL AND ABS(TIMESTAMPDIFF(SECOND, l.deleted_at, :at)) < 5"
                + " AND (l.a_item_id = :i OR l.b_item_id = :i)"
                + " AND NOT EXISTS (SELECT 1 FROM items o WHERE o.id IN (l.a_item_id, l.b_item_id)"
                + " AND o.id <> :i AND o.deleted_at IS NOT NULL)")
        .bind("i", itemId)
        .bind("at", java.sql.Timestamp.from(deletedAt))
        .execute();
  }

  /** "paired_with:HL-000231;accessory_of:HL-000100" for CSV export (from this item's side). */
  public static String csv(List<LinkView> links) {
    List<String> parts = new ArrayList<>();
    for (LinkView l : links) {
      if (l.type().symmetric() || l.fromA()) {
        parts.add(l.type().code() + ":" + l.other().assetTag());
      }
    }
    return String.join(";", parts);
  }

  static int compare(UUID a, UUID b) {
    return java.util.Arrays.compareUnsigned(bytes(a), bytes(b));
  }

  private static byte[] bytes(UUID u) {
    return ByteBuffer.allocate(16)
        .putLong(u.getMostSignificantBits())
        .putLong(u.getLeastSignificantBits())
        .array();
  }

  static UUID uuid(byte[] b) {
    ByteBuffer bb = ByteBuffer.wrap(b);
    return new UUID(bb.getLong(), bb.getLong());
  }
}
