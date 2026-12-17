package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.VendorDao;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Purchases, lines, warranty and total cost of ownership (SPEC 8.1, 8.2). */
public final class PurchaseService {
  public static final List<String> WARRANTY_TYPES =
      List.of("manufacturer", "seller", "extended", "none");

  /** A purchase header. */
  public record Purchase(
      UUID id,
      UUID vendorId,
      String vendorName,
      String orderNumber,
      LocalDate orderDate,
      LocalDate receivedDate,
      String currency,
      BigDecimal shipping,
      String url,
      String notes,
      int lineCount,
      BigDecimal total,
      int version) {}

  /** A line: one item bought. */
  public record Line(
      UUID id,
      UUID purchaseId,
      UUID itemId,
      String assetTag,
      String itemName,
      BigDecimal unitPrice,
      BigDecimal quantity,
      Integer warrantyMonths,
      LocalDate warrantyEnd,
      String warrantyType,
      String condition) {}

  /** Header input. {@code vendor} is a name: a new name creates the vendor. */
  public record PurchaseInput(
      String vendor,
      String orderNumber,
      LocalDate orderDate,
      LocalDate receivedDate,
      String currency,
      BigDecimal shipping,
      String url,
      String notes) {}

  /** "Create N items" (8.1). {@code namePattern} may contain {n}. */
  public record NewItems(
      int count,
      String category,
      String namePattern,
      BigDecimal priceEach,
      Integer warrantyMonths,
      String warrantyType,
      UUID locationId) {}

  /** An existing item on a line. */
  public record ExistingLine(
      UUID itemId, BigDecimal unitPrice, Integer warrantyMonths, String warrantyType) {}

  /** The warranty chip (8.2). {@code kind}: green, amber, gray, none. */
  public record Chip(String kind, String text, LocalDate end) {}

  private final Database db;

  public PurchaseService(Database db) {
    this.db = db;
  }

  static final String P_SQL =
      "SELECT p.id, p.vendor_id, v.name, p.order_number, p.order_date, p.received_date, p.currency, p.shipping_cost, p.url, p.notes,"
          + " (SELECT COUNT(*) FROM purchase_lines l WHERE l.purchase_id = p.id AND l.deleted_at IS NULL),"
          + " (SELECT COALESCE(SUM(l.unit_price * l.quantity), 0) FROM purchase_lines l WHERE l.purchase_id = p.id AND l.deleted_at IS NULL) + p.shipping_cost,"
          + " p.version FROM purchases p LEFT JOIN vendors v ON v.id = p.vendor_id WHERE p.deleted_at IS NULL ";

  static Purchase mapP(java.sql.ResultSet rs) throws java.sql.SQLException {
    java.sql.Date od = rs.getDate(5);
    java.sql.Date rd = rs.getDate(6);
    return new Purchase(
        UuidArgumentFactory.fromBytes(rs.getBytes(1)),
        UuidArgumentFactory.fromBytes(rs.getBytes(2)),
        rs.getString(3),
        rs.getString(4),
        od == null ? null : od.toLocalDate(),
        rd == null ? null : rd.toLocalDate(),
        rs.getString(7),
        rs.getBigDecimal(8),
        rs.getString(9),
        rs.getString(10),
        rs.getInt(11),
        rs.getBigDecimal(12),
        rs.getInt(13));
  }

  static final String L_SQL =
      "SELECT l.id, l.purchase_id, l.item_id, i.asset_tag, i.name, l.unit_price, l.quantity, l.warranty_months, l.warranty_end, l.warranty_type, l.condition_at_purchase"
          + " FROM purchase_lines l JOIN items i ON i.id = l.item_id WHERE l.deleted_at IS NULL ";

  static Line mapL(java.sql.ResultSet rs) throws java.sql.SQLException {
    java.sql.Date we = rs.getDate(9);
    int wm = rs.getInt(8);
    return new Line(
        UuidArgumentFactory.fromBytes(rs.getBytes(1)),
        UuidArgumentFactory.fromBytes(rs.getBytes(2)),
        UuidArgumentFactory.fromBytes(rs.getBytes(3)),
        rs.getString(4),
        rs.getString(5),
        rs.getBigDecimal(6),
        rs.getBigDecimal(7),
        rs.wasNull() ? null : wm,
        we == null ? null : we.toLocalDate(),
        rs.getString(10),
        rs.getString(11));
  }

  /** Purchases list with filters (8.1): vendor name, year, unreceived only. */
  public List<Purchase> list(String vendor, Integer year, boolean unreceivedOnly) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        P_SQL
                            + "AND (:v IS NULL OR v.name = :v) AND (:y IS NULL OR YEAR(p.order_date) = :y)"
                            + (unreceivedOnly ? " AND p.received_date IS NULL" : "")
                            + " ORDER BY p.order_date DESC, p.id DESC")
                    .bind("v", vendor)
                    .bind("y", year)
                    .map((rs, c) -> mapP(rs))
                    .list());
  }

  public Purchase get(UUID id) {
    return db.jdbi().withHandle(h -> get(h, id));
  }

  static Purchase get(Handle h, UUID id) {
    return h.createQuery(P_SQL + "AND p.id = :id")
        .bind("id", id)
        .map((rs, c) -> mapP(rs))
        .findOne()
        .orElseThrow(() -> new NotFoundException("Purchase not found."));
  }

  public List<Line> lines(UUID purchaseId) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(L_SQL + "AND l.purchase_id = :p ORDER BY i.asset_tag")
                    .bind("p", purchaseId)
                    .map((rs, c) -> mapL(rs))
                    .list());
  }

  /**
   * The unit price of each item's latest purchase line (by order date), for price columns in lists
   * (FIXES F-12). Items never bought are missing from the map.
   */
  public java.util.Map<UUID, BigDecimal> latestUnitPrices(java.util.Collection<UUID> itemIds) {
    java.util.Map<UUID, BigDecimal> out = new java.util.HashMap<>();
    if (itemIds.isEmpty()) {
      return out;
    }
    db.jdbi()
        .useHandle(
            h ->
                h.createQuery(
                        "SELECT l.item_id, l.unit_price FROM purchase_lines l"
                            + " JOIN purchases p ON p.id = l.purchase_id"
                            + " WHERE l.deleted_at IS NULL AND p.deleted_at IS NULL"
                            + " AND l.item_id IN (<ids>) AND l.unit_price IS NOT NULL"
                            + " ORDER BY p.order_date, l.id")
                    .bindList("ids", List.copyOf(itemIds))
                    .map(
                        (rs, c) ->
                            java.util.Map.entry(
                                UuidArgumentFactory.fromBytes(rs.getBytes(1)), rs.getBigDecimal(2)))
                    .forEach(e -> out.put(e.getKey(), e.getValue()))); // later lines win
    return out;
  }

  /** Which of {@code itemIds} already have a purchase line (FIXES F-05: "Pick existing items"). */
  public java.util.Set<UUID> itemsWithLines(java.util.Collection<UUID> itemIds) {
    if (itemIds.isEmpty()) {
      return java.util.Set.of();
    }
    return db.jdbi()
        .withHandle(
            h ->
                new java.util.HashSet<>(
                    h.createQuery(
                            "SELECT DISTINCT l.item_id FROM purchase_lines l"
                                + " WHERE l.deleted_at IS NULL AND l.item_id IN (<ids>)")
                        .bindList("ids", List.copyOf(itemIds))
                        .mapTo(UUID.class)
                        .list()));
  }

  public List<Line> linesForItem(UUID itemId) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(L_SQL + "AND l.item_id = :i")
                    .bind("i", itemId)
                    .map((rs, c) -> mapL(rs))
                    .list());
  }

  static UUID vendor(Handle h, Actor actor, String name) {
    if (name == null || name.isBlank()) {
      return null;
    }
    VendorDao d = h.attach(VendorDao.class);
    return d.findByName(name.trim())
        .map(v -> v.id())
        .orElseGet(
            () -> {
              UUID id = Ids.newId();
              d.insert(id, name.trim(), null, "shop", actor.userId());
              HistoryRecorder.record(
                  h,
                  actor,
                  "vendor",
                  id,
                  "create",
                  Map.of("name", Arrays.asList(null, name.trim())));
              return id;
            });
  }

  /** Creates a purchase with existing-item lines and / or "Create N items" batches. */
  public Purchase create(
      Actor actor, PurchaseInput in, List<ExistingLine> existing, List<NewItems> batches) {
    Permissions.require(actor, Action.EDIT_PURCHASES);
    return db.tx(
        h -> {
          UUID id = Ids.newId();
          String cur =
              in.currency() == null || in.currency().isBlank()
                  ? SettingsService.getString(
                      h, "currency", dev.homelabinv.core.service.LocalDefaults.currency())
                  : in.currency().trim().toUpperCase(java.util.Locale.ROOT);
          if (cur.length() != 3) {
            throw new ValidationException(
                "currency_invalid", "currency", "Currency: 3 letters, e.g. PLN.");
          }
          h.createUpdate(
                  "INSERT INTO purchases (id, vendor_id, order_number, order_date, received_date, currency, shipping_cost, url, notes, created_by, updated_by)"
                      + " VALUES (:id, :v, :o, :od, :rd, :c, :s, :u, :n, :by, :by)")
              .bind("id", id)
              .bind("v", vendor(h, actor, in.vendor()))
              .bind("o", blank(in.orderNumber()))
              .bind("od", in.orderDate() == null ? LocalDate.now() : in.orderDate())
              .bind("rd", in.receivedDate())
              .bind("c", cur)
              .bind("s", in.shipping() == null ? BigDecimal.ZERO : in.shipping())
              .bind("u", blank(in.url()))
              .bind("n", blank(in.notes()))
              .bind("by", actor.userId())
              .execute();
          Map<String, Object> ch = new LinkedHashMap<>();
          ch.put("vendor", in.vendor());
          ch.put("order_number", in.orderNumber());
          HistoryRecorder.record(h, actor, "purchase", id, "create", ch);
          LocalDate base = in.orderDate() == null ? LocalDate.now() : in.orderDate();
          for (ExistingLine l : existing == null ? List.<ExistingLine>of() : existing) {
            addLine(
                h,
                actor,
                id,
                l.itemId(),
                l.unitPrice(),
                l.warrantyMonths(),
                l.warrantyType(),
                base);
          }
          ItemService items = new ItemService(db);
          for (NewItems b : batches == null ? List.<NewItems>of() : batches) {
            if (b.count() < 1 || b.count() > 500) {
              throw new ValidationException("count_invalid", "count", "Count: 1–500.");
            }
            for (int n = 1; n <= b.count(); n++) {
              String name =
                  b.namePattern().contains("{n}")
                      ? b.namePattern().replace("{n}", String.valueOf(n))
                      : (b.count() > 1 ? b.namePattern() + " #" + n : b.namePattern());
              Map<String, Object> f = new LinkedHashMap<>();
              f.put("category_id", b.category());
              f.put("name", name);
              f.put("status", in.receivedDate() != null ? "received" : "ordered");
              if (b.locationId() != null) {
                f.put("location_id", b.locationId());
              }
              Item it = items.createIn(h, actor, f);
              addLine(
                  h, actor, id, it.id(), b.priceEach(), b.warrantyMonths(), b.warrantyType(), base);
            }
          }
          return get(h, id);
        });
  }

  static void addLine(
      Handle h,
      Actor actor,
      UUID purchaseId,
      UUID itemId,
      BigDecimal price,
      Integer months,
      String type,
      LocalDate base) {
    String wt = type == null ? (months != null && months > 0 ? "seller" : "none") : type;
    if (!WARRANTY_TYPES.contains(wt)) {
      throw new ValidationException(
          "warranty_type_invalid",
          "warranty_type",
          "Warranty type: " + String.join(", ", WARRANTY_TYPES) + ".");
    }
    LocalDate end = months == null || months <= 0 ? null : base.plusMonths(months);
    h.createUpdate(
            "INSERT INTO purchase_lines (id, purchase_id, item_id, unit_price, quantity, warranty_months, warranty_end, warranty_type, created_by, updated_by)"
                + " VALUES (:id, :p, :i, :u, 1, :m, :e, :t, :by, :by)")
        .bind("id", Ids.newId())
        .bind("p", purchaseId)
        .bind("i", itemId)
        .bind("u", price == null ? BigDecimal.ZERO : price)
        .bind("m", months)
        .bind("e", end)
        .bind("t", wt)
        .bind("by", actor.userId())
        .execute();
    Map<String, Object> ch = new LinkedHashMap<>();
    ch.put("purchase", purchaseId.toString());
    ch.put("unit_price", price == null ? "0" : price.toPlainString());
    if (end != null) {
      ch.put("warranty_end", end.toString());
    }
    HistoryRecorder.record(h, actor, "item", itemId, "update", ch);
  }

  /** Edits a line's warranty end (computed from months, editable — 8.2). */
  public void setWarrantyEnd(Actor actor, UUID lineId, LocalDate end, String type) {
    Permissions.require(actor, Action.EDIT_PURCHASES);
    db.useTransaction(
        h -> {
          Line old =
              h.createQuery(L_SQL + "AND l.id = :id")
                  .bind("id", lineId)
                  .map((rs, c) -> mapL(rs))
                  .findOne()
                  .orElseThrow(() -> new NotFoundException("Line not found."));
          h.createUpdate(
                  "UPDATE purchase_lines SET warranty_end = :e, warranty_type = :t, version = version + 1, updated_by = :by WHERE id = :id")
              .bind("e", end)
              .bind("t", type == null ? old.warrantyType() : type)
              .bind("by", actor.userId())
              .bind("id", lineId)
              .execute();
          HistoryRecorder.record(
              h,
              actor,
              "item",
              old.itemId(),
              "update",
              Map.of(
                  "warranty_end",
                  Arrays.asList(String.valueOf(old.warrantyEnd()), String.valueOf(end))));
        });
  }

  /**
   * Sets the received date; with {@code receiveItems} every {@code ordered} item of the purchase
   * goes to {@code received} (8.1, one click). Returns the items changed.
   */
  public List<Item> receive(Actor actor, UUID purchaseId, LocalDate date, boolean receiveItems) {
    Permissions.require(actor, Action.EDIT_PURCHASES);
    LocalDate d = date == null ? LocalDate.now() : date;
    db.useTransaction(
        h -> {
          h.createUpdate(
                  "UPDATE purchases SET received_date = :d, version = version + 1, updated_by = :by WHERE id = :id")
              .bind("d", d)
              .bind("by", actor.userId())
              .bind("id", purchaseId)
              .execute();
          HistoryRecorder.record(
              h, actor, "purchase", purchaseId, "update", Map.of("received_date", d.toString()));
        });
    List<Item> changed = new ArrayList<>();
    if (receiveItems) {
      StatusService ss = new StatusService(db);
      ItemService items = new ItemService(db);
      for (Line l : lines(purchaseId)) {
        Item i = items.get(l.itemId());
        if (i.status() == Status.ORDERED) {
          changed.add(
              ss.change(
                      actor,
                      new StatusService.Change(
                          i.id(),
                          i.version(),
                          Status.RECEIVED,
                          Map.of("received_date", d.toString()),
                          false,
                          null,
                          null))
                  .item());
        }
      }
    }
    return changed;
  }

  /** Warranty chip for an item (8.2), from its latest warranty end. */
  public Chip chip(UUID itemId) {
    Optional<LocalDate> end =
        db.jdbi()
            .withHandle(
                h ->
                    Optional.ofNullable(
                        h.attach(dev.homelabinv.core.repo.PurchaseDao.class).warrantyEnd(itemId)));
    return chip(end.orElse(null), LocalDate.now());
  }

  public static Chip chip(LocalDate end, LocalDate today) {
    if (end == null) {
      return new Chip("none", "No warranty", null);
    }
    long left = java.time.temporal.ChronoUnit.DAYS.between(today, end);
    if (left < 0) {
      return new Chip("gray", "Expired " + end, end);
    }
    if (left <= 30) {
      return new Chip("amber", "Expires in " + left + " day" + (left == 1 ? "" : "s"), end);
    }
    return new Chip("green", "In warranty – " + left + " days left", end);
  }

  /**
   * Total cost of ownership (8.1): unit price + share of shipping (split by price share) + the sum
   * of maintenance costs.
   */
  public BigDecimal totalCost(UUID itemId) {
    return db.jdbi()
        .withHandle(
            h -> {
              BigDecimal total = BigDecimal.ZERO;
              for (Line l :
                  h.createQuery(L_SQL + "AND l.item_id = :i")
                      .bind("i", itemId)
                      .map((rs, c) -> mapL(rs))
                      .list()) {
                BigDecimal price = l.unitPrice().multiply(l.quantity());
                Purchase p = get(h, l.purchaseId());
                BigDecimal sum = p.total().subtract(p.shipping());
                BigDecimal share =
                    sum.signum() == 0
                        ? BigDecimal.ZERO
                        : p.shipping().multiply(price).divide(sum, 2, RoundingMode.HALF_UP);
                total = total.add(price).add(share);
              }
              return total.add(MaintenanceService.costs(h, itemId));
            });
  }

  static String blank(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }
}
