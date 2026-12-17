package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.ItemDao;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Consumable stock movements (SPEC 8.5): every change of quantity is a stock_movements row. */
public final class StockService {
  public static final List<String> REASONS =
      List.of("purchase", "used", "adjustment", "audit", "transfer", "lost");

  /** One movement row. */
  public record Movement(
      UUID id,
      UUID itemId,
      BigDecimal delta,
      String reason,
      String note,
      String actor,
      java.time.Instant at) {}

  private final Database db;

  public StockService(Database db) {
    this.db = db;
  }

  /** Adds {@code delta} (negative = used) and returns the updated item. */
  public Item move(Actor actor, UUID itemId, BigDecimal delta, String reason, String note) {
    Permissions.require(actor, Action.EDIT_STOCK);
    return db.tx(h -> move(h, actor, itemId, delta, reason, note));
  }

  public static Item move(
      Handle h, Actor actor, UUID itemId, BigDecimal delta, String reason, String note) {
    if (delta == null || delta.signum() == 0) {
      throw new ValidationException("delta_zero", "delta", "The change can't be 0.");
    }
    if (!REASONS.contains(reason)) {
      throw new ValidationException(
          "reason_invalid", "reason", "Reason: " + String.join(", ", REASONS) + ".");
    }
    ItemDao dao = new ItemDao(h);
    Item i =
        h.createQuery(
                "SELECT "
                    + ItemDao.COLS
                    + " FROM items i WHERE i.id = :id AND i.deleted_at IS NULL FOR UPDATE")
            .bind("id", itemId)
            .map(ItemDao.MAPPER)
            .findOne()
            .orElseThrow(() -> new dev.homelabinv.core.error.NotFoundException("Item not found."));
    if (!i.consumable()) {
      throw new ValidationException(
          "not_consumable", "item", i.assetTag() + " is not a consumable.");
    }
    BigDecimal old = i.quantity() == null ? BigDecimal.ZERO : i.quantity();
    BigDecimal now = old.add(delta);
    if (now.signum() < 0) {
      throw new ValidationException(
          "stock_negative",
          "delta",
          "Only " + old.stripTrailingZeros().toPlainString() + " in stock.");
    }
    int n =
        h.createUpdate(
                "UPDATE items SET quantity = :q, version = version + 1, updated_by = :by WHERE id = :id AND version = :v")
            .bind("q", now)
            .bind("by", actor.userId())
            .bind("id", itemId)
            .bind("v", i.version())
            .execute();
    if (n == 0) {
      throw new StaleDataException("Someone else changed this item. Reload and try again.");
    }
    h.createUpdate(
            "INSERT INTO stock_movements (id, item_id, delta, reason, location_id, note, actor_id)"
                + " VALUES (:id, :i, :d, :r, :l, :n, :a)")
        .bind("id", Ids.newId())
        .bind("i", itemId)
        .bind("d", delta)
        .bind("r", reason)
        .bind("l", i.locationId())
        .bind("n", note)
        .bind("a", actor.userId())
        .execute();
    Map<String, Object> ch = new LinkedHashMap<>();
    ch.put("quantity", Arrays.asList(plain(old), plain(now)));
    ch.put("reason", reason);
    if (note != null && !note.isBlank()) {
      ch.put("note", note);
    }
    HistoryRecorder.record(h, actor, "item", itemId, "update", ch);
    return dao.findById(itemId).orElseThrow();
  }

  static String plain(BigDecimal b) {
    return b == null ? "" : b.stripTrailingZeros().toPlainString();
  }

  public List<Movement> movements(UUID itemId, int limit) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT m.id, m.item_id, m.delta, m.reason, m.note, u.username, m.occurred_at FROM stock_movements m"
                            + " LEFT JOIN app_users u ON u.id = m.actor_id WHERE m.item_id = :i ORDER BY m.occurred_at DESC LIMIT :l")
                    .bind("i", itemId)
                    .bind("l", limit)
                    .map(
                        (rs, ctx) ->
                            new Movement(
                                dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                                    rs.getBytes(1)),
                                dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                                    rs.getBytes(2)),
                                rs.getBigDecimal(3),
                                rs.getString(4),
                                rs.getString(5),
                                rs.getString(6),
                                rs.getTimestamp(7).toInstant()))
                    .list());
  }

  /** A consumable for the Stock screen and the shopping list. */
  public record Consumable(
      UUID id,
      String assetTag,
      String name,
      String locationCode,
      BigDecimal quantity,
      String unit,
      BigDecimal minQuantity,
      String lastVendor,
      BigDecimal lastPrice) {
    public boolean low() {
      return minQuantity != null && quantity != null && quantity.compareTo(minQuantity) < 0;
    }
  }

  /** All consumables, or only those below their minimum (the shopping list, 8.5). */
  public List<Consumable> consumables(boolean lowOnly) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT i.id, i.asset_tag, i.name, l.code, i.quantity, i.unit, i.min_quantity,"
                            + " (SELECT v.name FROM purchase_lines pl JOIN purchases p ON p.id = pl.purchase_id LEFT JOIN vendors v ON v.id = p.vendor_id"
                            + "   WHERE pl.item_id = i.id AND pl.deleted_at IS NULL ORDER BY p.order_date DESC LIMIT 1),"
                            + " (SELECT pl.unit_price FROM purchase_lines pl JOIN purchases p ON p.id = pl.purchase_id"
                            + "   WHERE pl.item_id = i.id AND pl.deleted_at IS NULL ORDER BY p.order_date DESC LIMIT 1)"
                            + " FROM items i LEFT JOIN locations l ON l.id = i.location_id"
                            + " WHERE i.deleted_at IS NULL AND i.is_consumable = TRUE"
                            + (lowOnly
                                ? " AND i.min_quantity IS NOT NULL AND i.quantity < i.min_quantity"
                                : "")
                            + " ORDER BY i.name, l.code")
                    .map(
                        (rs, c) ->
                            new Consumable(
                                dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                                    rs.getBytes(1)),
                                rs.getString(2),
                                rs.getString(3),
                                rs.getString(4),
                                rs.getBigDecimal(5),
                                rs.getString(6),
                                rs.getBigDecimal(7),
                                rs.getString(8),
                                rs.getBigDecimal(9)))
                    .list());
  }

  /** Moves quantity between two lines of the same consumable in one transaction (8.5). */
  public void transfer(Actor actor, UUID fromId, UUID toId, BigDecimal qty) {
    Permissions.require(actor, Action.EDIT_STOCK);
    if (qty == null || qty.signum() <= 0) {
      throw new ValidationException("qty_invalid", "qty", "Transfer a positive amount.");
    }
    if (fromId.equals(toId)) {
      throw new ValidationException("same_item", "to", "Pick another stock line.");
    }
    db.useTransaction(
        h -> {
          String toTag =
              h.createQuery("SELECT asset_tag FROM items WHERE id = :i")
                  .bind("i", toId)
                  .mapTo(String.class)
                  .one();
          String fromTag =
              h.createQuery("SELECT asset_tag FROM items WHERE id = :i")
                  .bind("i", fromId)
                  .mapTo(String.class)
                  .one();
          move(h, actor, fromId, qty.negate(), "transfer", "to " + toTag);
          move(h, actor, toId, qty, "transfer", "from " + fromTag);
        });
  }

  public String shoppingListCsv() {
    StringBuilder sb =
        new StringBuilder(
            "asset_tag,name,location,quantity,min_quantity,unit,last_vendor,last_price\n");
    for (Consumable c : consumables(true)) {
      sb.append(csv(c.assetTag()))
          .append(',')
          .append(csv(c.name()))
          .append(',')
          .append(csv(c.locationCode()))
          .append(',')
          .append(plain(c.quantity()))
          .append(',')
          .append(plain(c.minQuantity()))
          .append(',')
          .append(csv(c.unit()))
          .append(',')
          .append(csv(c.lastVendor()))
          .append(',')
          .append(c.lastPrice() == null ? "" : plain(c.lastPrice()))
          .append('\n');
    }
    return sb.toString();
  }

  public String shoppingListMarkdown() {
    StringBuilder sb =
        new StringBuilder(
            "# Shopping list\n\n| Item | Location | Have | Min | Last vendor | Last price |\n| --- | --- | --- | --- | --- | --- |\n");
    for (Consumable c : consumables(true)) {
      sb.append("| ")
          .append(c.assetTag())
          .append(' ')
          .append(md(c.name()))
          .append(" | ")
          .append(md(c.locationCode()))
          .append(" | ")
          .append(plain(c.quantity()))
          .append(c.unit() == null ? "" : " " + c.unit())
          .append(" | ")
          .append(plain(c.minQuantity()))
          .append(" | ")
          .append(md(c.lastVendor()))
          .append(" | ")
          .append(c.lastPrice() == null ? "" : plain(c.lastPrice()))
          .append(" |\n");
    }
    return sb.toString();
  }

  static String csv(String s) {
    if (s == null) {
      return "";
    }
    return s.contains(",") || s.contains("\"") || s.contains("\n")
        ? "\"" + s.replace("\"", "\"\"") + "\""
        : s;
  }

  static String md(String s) {
    return s == null ? "" : s.replace("|", "\\|");
  }
}
