package dev.homelabinv.core.repo;

import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.util.Json;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.core.statement.Update;

/**
 * items (SPEC 2.1). A class rather than a SqlObject because inserts and updates take a column map;
 * column names come only from {@link #WRITABLE}, values are always bound.
 */
public final class ItemDao {
  public static final String COLS =
      "i.id, i.asset_tag, i.name, i.category_id, i.manufacturer_id, i.model, i.part_number,"
          + " i.serial_number, i.status, "
          + ConditionDao.effective("i.condition_id", "i.item_condition")
          + " AS item_condition, i.location_id, i.rack_u_start,"
          + " i.rack_u_height, i.rack_face, i.parent_id, i.slot, i.quantity, i.unit,"
          + " i.is_consumable, i.min_quantity, i.hostname, i.primary_ip, i.os, i.firmware,"
          + " i.power_draw_w, CAST(i.custom AS CHAR) AS custom, i.description, i.photo_id,"
          + " i.external_url, i.sold_date, i.sold_price, i.sold_currency, i.sold_to, i.sold_via,"
          + " i.created_at, i.updated_at, i.deleted_at, i.version";

  /** Columns services may write. */
  public static final Set<String> WRITABLE =
      Set.of(
          "asset_tag",
          "name",
          "category_id",
          "manufacturer_id",
          "model",
          "part_number",
          "serial_number",
          "status",
          "item_condition",
          "location_id",
          "rack_u_start",
          "rack_u_height",
          "rack_face",
          "parent_id",
          "slot",
          "quantity",
          "unit",
          "is_consumable",
          "min_quantity",
          "hostname",
          "primary_ip",
          "os",
          "firmware",
          "power_draw_w",
          "custom",
          "description",
          "photo_id",
          "external_url",
          "sold_date",
          "sold_price",
          "sold_currency",
          "sold_to",
          "sold_via");

  public static final RowMapper<Item> MAPPER = new Mapper();

  private final Handle h;

  public ItemDao(Handle h) {
    this.h = h;
  }

  public Optional<Item> findById(UUID id) {
    return h.createQuery(
            "SELECT " + COLS + " FROM items i WHERE i.id = :id AND i.deleted_at IS NULL")
        .bind("id", id)
        .map(MAPPER)
        .findOne();
  }

  /** Locks the item row for the rest of the transaction. */
  public Optional<Item> lock(UUID id) {
    return h.createQuery(
            "SELECT " + COLS + " FROM items i WHERE i.id = :id AND i.deleted_at IS NULL FOR UPDATE")
        .bind("id", id)
        .map(MAPPER)
        .findOne();
  }

  public Optional<Item> findAnyById(UUID id) {
    return h.createQuery("SELECT " + COLS + " FROM items i WHERE i.id = :id")
        .bind("id", id)
        .map(MAPPER)
        .findOne();
  }

  public Optional<Item> findByTag(String assetTag) {
    return h.createQuery(
            "SELECT " + COLS + " FROM items i WHERE i.asset_tag = :t AND i.deleted_at IS NULL")
        .bind("t", assetTag)
        .map(MAPPER)
        .findOne();
  }

  public List<Item> findBySerial(String serial) {
    return h.createQuery(
            "SELECT "
                + COLS
                + " FROM items i WHERE i.serial_number = :s AND i.deleted_at IS NULL"
                + " ORDER BY i.archived, i.asset_tag")
        .bind("s", serial)
        .map(MAPPER)
        .list();
  }

  public List<Item> findByMac(String mac) {
    return h.createQuery(
            "SELECT "
                + COLS
                + " FROM items i JOIN interfaces f ON f.item_id = i.id"
                + " WHERE f.mac = :m AND i.deleted_at IS NULL")
        .bind("m", mac)
        .map(MAPPER)
        .list();
  }

  /** Active (not archived, not deleted) items with this serial, except {@code exceptId}. */
  public List<Item> activeWithSerial(String serial, UUID exceptId) {
    return h.createQuery(
            "SELECT "
                + COLS
                + " FROM items i WHERE i.serial_number = :s AND i.deleted_at IS NULL"
                + " AND i.archived = FALSE AND (:x IS NULL OR i.id <> :x)")
        .bind("s", serial)
        .bind("x", exceptId)
        .map(MAPPER)
        .list();
  }

  public List<Item> children(UUID parentId) {
    return h.createQuery(
            "SELECT "
                + COLS
                + " FROM items i WHERE i.parent_id = :p AND i.deleted_at IS NULL"
                + " ORDER BY i.slot, i.asset_tag")
        .bind("p", parentId)
        .map(MAPPER)
        .list();
  }

  /** Every descendant id (children, grandchildren, ...), via a recursive CTE (rule 2, 3). */
  public List<UUID> descendantIds(UUID rootId) {
    return h.createQuery(
            "WITH RECURSIVE d (id, lvl) AS ("
                + " SELECT id, 1 FROM items WHERE parent_id = :r AND deleted_at IS NULL"
                + " UNION ALL SELECT i.id, d.lvl + 1 FROM items i JOIN d ON i.parent_id = d.id"
                + " WHERE i.deleted_at IS NULL AND d.lvl < 20)"
                + " SELECT id FROM d")
        .bind("r", rootId)
        .mapTo(UUID.class)
        .list();
  }

  /** Height of the subtree under an item (0 = no children). */
  public int subtreeHeight(UUID rootId) {
    return h.createQuery(
            "WITH RECURSIVE d (id, lvl) AS ("
                + " SELECT id, 1 FROM items WHERE parent_id = :r AND deleted_at IS NULL"
                + " UNION ALL SELECT i.id, d.lvl + 1 FROM items i JOIN d ON i.parent_id = d.id"
                + " WHERE i.deleted_at IS NULL AND d.lvl < 20)"
                + " SELECT COALESCE(MAX(lvl), 0) FROM d")
        .bind("r", rootId)
        .mapTo(Integer.class)
        .one();
  }

  /** Ancestor ids from the direct parent upwards. */
  public List<UUID> ancestorIds(UUID itemId) {
    return h.createQuery(
            "WITH RECURSIVE a (id, parent_id, lvl) AS ("
                + " SELECT id, parent_id, 0 FROM items WHERE id = :i"
                + " UNION ALL SELECT p.id, p.parent_id, a.lvl + 1 FROM items p"
                + " JOIN a ON p.id = a.parent_id WHERE a.lvl < 20)"
                + " SELECT id FROM a WHERE lvl > 0 ORDER BY lvl")
        .bind("i", itemId)
        .mapTo(UUID.class)
        .list();
  }

  /** Rule 3: descendants follow the item's location; they are never racked themselves. */
  public int setLocationOfDescendants(UUID rootId, UUID locationId, UUID by) {
    List<UUID> ids = descendantIds(rootId);
    if (ids.isEmpty()) {
      return 0;
    }
    return h.createUpdate(
            "UPDATE items SET location_id = :l, rack_u_start = NULL, rack_u_height = NULL,"
                + " updated_by = :by, version = version + 1 WHERE id IN (<ids>)")
        .bind("l", locationId)
        .bind("by", by)
        .bindList("ids", ids)
        .execute();
  }

  /** Racked items in a location, for the overlap check (rule 4) and the rack view. */
  public List<Item> rackOccupants(UUID locationId) {
    return h.createQuery(
            "SELECT "
                + COLS
                + " FROM items i WHERE i.location_id = :l AND i.parent_id IS NULL"
                + " AND i.rack_u_start IS NOT NULL AND i.deleted_at IS NULL"
                + " ORDER BY i.rack_u_start")
        .bind("l", locationId)
        .map(MAPPER)
        .list();
  }

  public List<Item> inLocation(UUID locationId) {
    return h.createQuery(
            "SELECT "
                + COLS
                + " FROM items i WHERE i.location_id = :l AND i.deleted_at IS NULL"
                + " ORDER BY i.archived, i.asset_tag")
        .bind("l", locationId)
        .map(MAPPER)
        .list();
  }

  /** Items whose location is this one or under it (by path). */
  public List<Item> underPath(String path, boolean includeArchived) {
    return h.createQuery(
            "SELECT "
                + COLS
                + " FROM items i JOIN locations l ON l.id = i.location_id"
                + " WHERE l.path LIKE CONCAT(:p, '%') AND i.deleted_at IS NULL"
                + (includeArchived ? "" : " AND i.archived = FALSE")
                + " ORDER BY l.code, i.asset_tag")
        .bind("p", path)
        .map(MAPPER)
        .list();
  }

  public boolean tagUsed(String assetTag) {
    return h.createQuery(
                "SELECT (SELECT COUNT(*) FROM items WHERE asset_tag = :t)"
                    + " + (SELECT COUNT(*) FROM tag_pool WHERE asset_tag = :t)")
            .bind("t", assetTag)
            .mapTo(Integer.class)
            .one()
        > 0;
  }

  public void insert(UUID id, Map<String, Object> cols, UUID by) {
    Map<String, Object> c = new LinkedHashMap<>(cols);
    check(c.keySet());
    StringJoiner names = new StringJoiner(", ");
    StringJoiner values = new StringJoiner(", ");
    names.add("id");
    values.add(":id");
    for (String k : c.keySet()) {
      names.add(k);
      values.add(value(k));
      if (k.equals("item_condition")) {
        names.add("condition_id"); // FIXES F-03: both columns, see V6
        values.add(CONDITION_ID);
      }
    }
    names.add("created_by").add("updated_by");
    values.add(":by").add(":by");
    Update u = h.createUpdate("INSERT INTO items (" + names + ") VALUES (" + values + ")");
    u.bind("id", id).bind("by", by);
    bindAll(u, c);
    u.execute();
  }

  /** Optimistic update (rule 8). Returns rows changed: 0 means stale. */
  public int update(UUID id, int version, Map<String, Object> cols, UUID by) {
    check(cols.keySet());
    StringJoiner set = new StringJoiner(", ");
    for (String k : cols.keySet()) {
      set.add(k + " = " + value(k));
      if (k.equals("item_condition")) {
        set.add("condition_id = " + CONDITION_ID);
      }
    }
    set.add("updated_by = :by").add("version = version + 1");
    Update u =
        h.createUpdate(
            "UPDATE items SET " + set + " WHERE id = :id AND version = :v AND deleted_at IS NULL");
    u.bind("id", id).bind("v", version).bind("by", by);
    bindAll(u, cols);
    return u.execute();
  }

  public int softDelete(UUID id, int version, UUID by) {
    return h.createUpdate(
            "UPDATE items SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by,"
                + " version = version + 1 WHERE id = :id AND version = :v AND deleted_at IS NULL")
        .bind("id", id)
        .bind("v", version)
        .bind("by", by)
        .execute();
  }

  public int restore(UUID id, UUID by) {
    return h.createUpdate(
            "UPDATE items SET deleted_at = NULL, updated_by = :by, version = version + 1"
                + " WHERE id = :id AND deleted_at IS NOT NULL")
        .bind("id", id)
        .bind("by", by)
        .execute();
  }

  public List<Item> deleted() {
    return h.createQuery(
            "SELECT "
                + COLS
                + " FROM items i WHERE i.deleted_at IS NOT NULL"
                + " ORDER BY i.deleted_at DESC")
        .map(MAPPER)
        .list();
  }

  public int count() {
    return h.createQuery("SELECT COUNT(*) FROM items WHERE deleted_at IS NULL")
        .mapTo(Integer.class)
        .one();
  }

  /** FIXES F-03: the condition's id, and its legacy code for the older ENUM column. */
  private static final String CONDITION_ID =
      "(SELECT id FROM conditions WHERE code = :item_condition)";

  private static String value(String k) {
    return switch (k) {
      case "custom" -> "CAST(:custom AS JSON)";
      case "item_condition" -> "(SELECT legacy_code FROM conditions WHERE code = :item_condition)";
      default -> ":" + k;
    };
  }

  private static void check(Set<String> keys) {
    for (String k : keys) {
      if (!WRITABLE.contains(k)) {
        throw new IllegalArgumentException("not a writable item column: " + k);
      }
    }
  }

  private static void bindAll(Update u, Map<String, Object> cols) {
    cols.forEach(
        (k, v) -> {
          Object val =
              switch (v) {
                case null -> null;
                case Enum<?> e -> e.name().toLowerCase(java.util.Locale.ROOT);
                case Condition cond -> cond.code();
                case Map<?, ?> m -> Json.write(m);
                default -> v;
              };
          if (val == null) {
            u.bindByType(k, null, columnType(k));
          } else {
            u.bindByType(k, val, val.getClass());
          }
        });
  }

  private static Class<?> columnType(String k) {
    return switch (k) {
      case "category_id", "manufacturer_id", "location_id", "parent_id", "photo_id", "sold_via" ->
          UUID.class;
      case "rack_u_start", "rack_u_height", "power_draw_w" -> Integer.class;
      case "quantity", "min_quantity", "sold_price" -> java.math.BigDecimal.class;
      case "sold_date" -> java.time.LocalDate.class;
      case "is_consumable" -> Boolean.class;
      default -> String.class;
    };
  }

  /** Maps a row with the {@link #COLS} aliases. */
  static final class Mapper implements RowMapper<Item> {
    @Override
    public Item map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new Item(
          Rs.uuid(rs, "id"),
          rs.getString("asset_tag"),
          rs.getString("name"),
          Rs.uuid(rs, "category_id"),
          Rs.uuid(rs, "manufacturer_id"),
          rs.getString("model"),
          rs.getString("part_number"),
          rs.getString("serial_number"),
          Status.fromDb(rs.getString("status")),
          Condition.fromDb(rs.getString("item_condition")),
          Rs.uuid(rs, "location_id"),
          Rs.integer(rs, "rack_u_start"),
          Rs.integer(rs, "rack_u_height"),
          RackFace.fromDb(rs.getString("rack_face")),
          Rs.uuid(rs, "parent_id"),
          rs.getString("slot"),
          rs.getBigDecimal("quantity"),
          rs.getString("unit"),
          rs.getBoolean("is_consumable"),
          rs.getBigDecimal("min_quantity"),
          rs.getString("hostname"),
          rs.getString("primary_ip"),
          rs.getString("os"),
          rs.getString("firmware"),
          Rs.integer(rs, "power_draw_w"),
          Json.readMap(rs.getString("custom")),
          rs.getString("description"),
          Rs.uuid(rs, "photo_id"),
          rs.getString("external_url"),
          Rs.date(rs, "sold_date"),
          rs.getBigDecimal("sold_price"),
          rs.getString("sold_currency"),
          rs.getString("sold_to"),
          Rs.uuid(rs, "sold_via"),
          Rs.instant(rs, "created_at"),
          Rs.instant(rs, "updated_at"),
          Rs.instant(rs, "deleted_at"),
          rs.getInt("version"));
    }
  }
}
