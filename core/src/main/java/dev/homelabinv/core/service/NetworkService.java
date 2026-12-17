package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import dev.homelabinv.core.util.IpAddresses;
import dev.homelabinv.core.util.Macs;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Interfaces and connections (SPEC 2.5): which port goes to which, through which cable. */
public final class NetworkService {
  public static final List<String> KINDS =
      List.of(
          "ethernet",
          "sfp",
          "qsfp",
          "fiber",
          "power_in",
          "power_out",
          "usb",
          "serial",
          "hdmi",
          "other");

  /** A port on an item. */
  public record Iface(
      UUID id,
      UUID itemId,
      String name,
      String kind,
      Integer speedMbps,
      String mac,
      String ip,
      String vlan,
      boolean poe,
      int version) {}

  /** A connection, seen from both ends. */
  public record Connection(
      UUID id,
      UUID aInterfaceId,
      String aItemTag,
      String aItemLabel,
      String aPort,
      UUID aItemId,
      UUID bInterfaceId,
      String bItemTag,
      String bItemLabel,
      String bPort,
      UUID bItemId,
      UUID cableItemId,
      String cableTag,
      String labelText,
      String notes) {
    /** The QR payload on a cable label: {@code C:} + first 8 hex chars of the id (6.2). */
    public String qr() {
      return "C:" + id.toString().replace("-", "").substring(0, 8).toUpperCase(Locale.ROOT);
    }
  }

  private final Database db;

  public NetworkService(Database db) {
    this.db = db;
  }

  static final String I_SQL =
      "SELECT id, item_id, name, kind, speed_mbps, mac, ip, vlan, poe, version FROM interfaces WHERE deleted_at IS NULL ";

  static Iface mapI(java.sql.ResultSet rs) throws java.sql.SQLException {
    int sp = rs.getInt(5);
    Integer speed = rs.wasNull() ? null : sp;
    return new Iface(
        UuidArgumentFactory.fromBytes(rs.getBytes(1)),
        UuidArgumentFactory.fromBytes(rs.getBytes(2)),
        rs.getString(3),
        rs.getString(4),
        speed,
        rs.getString(6),
        rs.getString(7),
        rs.getString(8),
        rs.getBoolean(9),
        rs.getInt(10));
  }

  public List<Iface> interfaces(UUID itemId) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(I_SQL + "AND item_id = :i ORDER BY name")
                    .bind("i", itemId)
                    .map((rs, c) -> mapI(rs))
                    .list());
  }

  public Iface iface(UUID id) {
    return db.jdbi().withHandle(h -> iface(h, id));
  }

  static Iface iface(Handle h, UUID id) {
    return h.createQuery(I_SQL + "AND id = :id")
        .bind("id", id)
        .map((rs, c) -> mapI(rs))
        .findOne()
        .orElseThrow(() -> new NotFoundException("Interface not found."));
  }

  /** Adds or updates a port. MAC in any format is normalised; IP is checked. */
  public Iface save(Actor actor, Iface in) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    if (in.name() == null || in.name().isBlank()) {
      throw new ValidationException("name_required", "name", "Port name is required, e.g. eth0.");
    }
    String kind = in.kind() == null ? "ethernet" : in.kind();
    if (!KINDS.contains(kind)) {
      throw new ValidationException(
          "kind_invalid", "kind", "Kind: " + String.join(", ", KINDS) + ".");
    }
    String mac = null;
    if (in.mac() != null && !in.mac().isBlank()) {
      mac =
          Macs.normalise(in.mac())
              .orElseThrow(
                  () ->
                      new ValidationException(
                          "mac_invalid", "mac", "MAC looks like aa:bb:cc:dd:ee:ff."));
    }
    String ip = null;
    if (in.ip() != null && !in.ip().isBlank()) {
      ip = in.ip().trim();
      if (!IpAddresses.valid(ip)) {
        throw new ValidationException("ip_invalid", "ip", "Not an IP address.");
      }
    }
    String fmac = mac;
    String fip = ip;
    return db.tx(
        h -> {
          if (fmac != null) {
            boolean taken =
                h.createQuery(
                            "SELECT COUNT(*) FROM interfaces WHERE mac = :m AND deleted_at IS NULL AND (:id IS NULL OR id <> :id)")
                        .bind("m", fmac)
                        .bind("id", in.id())
                        .mapTo(Integer.class)
                        .one()
                    > 0;
            if (taken) {
              throw new ConflictException("MAC " + fmac + " is already on another interface.");
            }
          }
          boolean dupName =
              h.createQuery(
                          "SELECT COUNT(*) FROM interfaces WHERE item_id = :i AND name = :n AND deleted_at IS NULL AND (:id IS NULL OR id <> :id)")
                      .bind("i", in.itemId())
                      .bind("n", in.name().trim())
                      .bind("id", in.id())
                      .mapTo(Integer.class)
                      .one()
                  > 0;
          if (dupName) {
            throw new ValidationException(
                "name_taken", "name", "This item already has a port " + in.name().trim() + ".");
          }
          UUID id = in.id();
          Map<String, Object> ch = new LinkedHashMap<>();
          if (id == null) {
            id = Ids.newId();
            h.createUpdate(
                    "INSERT INTO interfaces (id, item_id, name, kind, speed_mbps, mac, ip, vlan, poe, created_by, updated_by)"
                        + " VALUES (:id, :i, :n, :k, :s, :m, :ip, :v, :p, :by, :by)")
                .bind("id", id)
                .bind("i", in.itemId())
                .bind("n", in.name().trim())
                .bind("k", kind)
                .bind("s", in.speedMbps())
                .bind("m", fmac)
                .bind("ip", fip)
                .bind("v", blank(in.vlan()))
                .bind("p", in.poe())
                .bind("by", actor.userId())
                .execute();
            ch.put("interface", Arrays.asList(null, in.name().trim()));
          } else {
            Iface old = iface(h, id);
            int n =
                h.createUpdate(
                        "UPDATE interfaces SET name = :n, kind = :k, speed_mbps = :s, mac = :m, ip = :ip, vlan = :v, poe = :p,"
                            + " updated_by = :by, version = version + 1 WHERE id = :id AND version = :ver AND deleted_at IS NULL")
                    .bind("id", id)
                    .bind("ver", in.version())
                    .bind("n", in.name().trim())
                    .bind("k", kind)
                    .bind("s", in.speedMbps())
                    .bind("m", fmac)
                    .bind("ip", fip)
                    .bind("v", blank(in.vlan()))
                    .bind("p", in.poe())
                    .bind("by", actor.userId())
                    .execute();
            if (n == 0) {
              throw new StaleDataException("Someone else changed this port. Reload and try again.");
            }
            ch.put("interface", in.name().trim());
            if (!java.util.Objects.equals(old.mac(), fmac)) {
              ch.put("mac", Arrays.asList(old.mac(), fmac));
            }
            if (!java.util.Objects.equals(old.ip(), fip)) {
              ch.put("ip", Arrays.asList(old.ip(), fip));
            }
          }
          HistoryRecorder.record(h, actor, "item", in.itemId(), "update", ch);
          return iface(h, id);
        });
  }

  public void deleteInterface(Actor actor, UUID id) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    db.useTransaction(
        h -> {
          Iface i = iface(h, id);
          h.createUpdate(
                  "UPDATE connections SET deleted_at = UTC_TIMESTAMP(6) WHERE (a_interface_id = :i OR b_interface_id = :i) AND deleted_at IS NULL")
              .bind("i", id)
              .execute();
          // free the MAC and name for reuse: soft-deleted rows keep their unique values otherwise
          h.createUpdate(
                  "UPDATE interfaces SET deleted_at = UTC_TIMESTAMP(6), mac = NULL, name = CONCAT(LEFT(name, 20), '~', LEFT(HEX(id), 12)), updated_by = :by WHERE id = :id")
              .bind("id", id)
              .bind("by", actor.userId())
              .execute();
          HistoryRecorder.record(
              h,
              actor,
              "item",
              i.itemId(),
              "update",
              Map.of("interface", Arrays.asList(i.name(), null)));
        });
  }

  static final String C_SQL =
      "SELECT c.id, a.id, ia.asset_tag, COALESCE(ia.hostname, ia.name), a.name, ia.id,"
          + " b.id, ib.asset_tag, COALESCE(ib.hostname, ib.name), b.name, ib.id, c.cable_item_id, cb.asset_tag, c.label_text, c.notes"
          + " FROM connections c JOIN interfaces a ON a.id = c.a_interface_id JOIN items ia ON ia.id = a.item_id"
          + " JOIN interfaces b ON b.id = c.b_interface_id JOIN items ib ON ib.id = b.item_id"
          + " LEFT JOIN items cb ON cb.id = c.cable_item_id WHERE c.deleted_at IS NULL ";

  static Connection mapC(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new Connection(
        UuidArgumentFactory.fromBytes(rs.getBytes(1)),
        UuidArgumentFactory.fromBytes(rs.getBytes(2)),
        rs.getString(3),
        rs.getString(4),
        rs.getString(5),
        UuidArgumentFactory.fromBytes(rs.getBytes(6)),
        UuidArgumentFactory.fromBytes(rs.getBytes(7)),
        rs.getString(8),
        rs.getString(9),
        rs.getString(10),
        UuidArgumentFactory.fromBytes(rs.getBytes(11)),
        UuidArgumentFactory.fromBytes(rs.getBytes(12)),
        rs.getString(13),
        rs.getString(14),
        rs.getString(15));
  }

  /** Connections touching any port of an item. */
  public List<Connection> connections(UUID itemId) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(C_SQL + "AND (a.item_id = :i OR b.item_id = :i) ORDER BY a.name")
                    .bind("i", itemId)
                    .map((rs, c) -> mapC(rs))
                    .list());
  }

  public Connection connection(UUID id) {
    return db.jdbi().withHandle(h -> connection(h, id));
  }

  static Connection connection(Handle h, UUID id) {
    return h.createQuery(C_SQL + "AND c.id = :id")
        .bind("id", id)
        .map((rs, c) -> mapC(rs))
        .findOne()
        .orElseThrow(() -> new NotFoundException("Connection not found."));
  }

  /** Auto label: {@code SW1:Gi12 ↔ PVE02:eth0} (hostnames or names, shortened, ≤ 60 chars). */
  static String autoLabel(String aItem, String aPort, String bItem, String bPort) {
    String s =
        shortName(aItem)
            + ":"
            + shortPort(aPort)
            + " ↔ "
            + shortName(bItem)
            + ":"
            + shortPort(bPort);
    return s.length() > 60 ? s.substring(0, 59) + "…" : s;
  }

  static String shortName(String n) {
    String s = n == null ? "?" : n.trim().split("\\s+")[0].toUpperCase(Locale.ROOT);
    return s.length() > 12 ? s.substring(0, 12) : s;
  }

  static String shortPort(String p) {
    return p.replace("GigabitEthernet", "Gi")
        .replace("TenGigabitEthernet", "Te")
        .replace("Ethernet", "Eth");
  }

  /** Connects two ports. Each port can be in one connection only; A ≠ B (rule 9). */
  public Connection connect(
      Actor actor, UUID aIface, UUID bIface, UUID cableItemId, String label, String notes) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    if (aIface.equals(bIface)) {
      throw new ValidationException(
          "same_port", "b_interface_id", "A port can't connect to itself.");
    }
    return db.tx(
        h -> {
          Iface a = iface(h, aIface);
          Iface b = iface(h, bIface);
          int used =
              h.createQuery(
                      "SELECT COUNT(*) FROM connections WHERE deleted_at IS NULL AND (a_interface_id IN (:a, :b) OR b_interface_id IN (:a, :b))")
                  .bind("a", aIface)
                  .bind("b", bIface)
                  .mapTo(Integer.class)
                  .one();
          if (used > 0) {
            throw new ConflictException("One of these ports is already connected.");
          }
          String an =
              h.createQuery("SELECT COALESCE(hostname, name) FROM items WHERE id = :i")
                  .bind("i", a.itemId())
                  .mapTo(String.class)
                  .one();
          String bn =
              h.createQuery("SELECT COALESCE(hostname, name) FROM items WHERE id = :i")
                  .bind("i", b.itemId())
                  .mapTo(String.class)
                  .one();
          String lt =
              label == null || label.isBlank()
                  ? autoLabel(an, a.name(), bn, b.name())
                  : label.trim();
          // soft-deleted rows still hold the unique interface ids: clear them out first
          h.createUpdate(
                  "DELETE FROM connections WHERE deleted_at IS NOT NULL AND (a_interface_id IN (:a, :b) OR b_interface_id IN (:a, :b))")
              .bind("a", aIface)
              .bind("b", bIface)
              .execute();
          UUID id = Ids.newId();
          h.createUpdate(
                  "INSERT INTO connections (id, a_interface_id, b_interface_id, cable_item_id, label_text, notes, created_by, updated_by)"
                      + " VALUES (:id, :a, :b, :c, :l, :n, :by, :by)")
              .bind("id", id)
              .bind("a", aIface)
              .bind("b", bIface)
              .bind("c", cableItemId)
              .bind("l", lt)
              .bind("n", blank(notes))
              .bind("by", actor.userId())
              .execute();
          Map<String, Object> ch = new LinkedHashMap<>();
          ch.put("connection", lt);
          HistoryRecorder.record(h, actor, "item", a.itemId(), "update", ch);
          if (!a.itemId().equals(b.itemId())) {
            HistoryRecorder.record(h, actor, "item", b.itemId(), "update", ch);
          }
          return connection(h, id);
        });
  }

  public void disconnect(Actor actor, UUID connectionId) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    db.useTransaction(
        h -> {
          Connection c = connection(h, connectionId);
          h.createUpdate(
                  "UPDATE connections SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by WHERE id = :id")
              .bind("id", connectionId)
              .bind("by", actor.userId())
              .execute();
          Map<String, Object> ch = Map.of("connection", Arrays.asList(c.labelText(), null));
          HistoryRecorder.record(h, actor, "item", c.aItemId(), "update", ch);
          if (!c.aItemId().equals(c.bItemId())) {
            HistoryRecorder.record(h, actor, "item", c.bItemId(), "update", ch);
          }
        });
  }

  /** Label data for a connection (SPEC 6.4 "Connection target"). */
  public static Map<String, Object> labelData(Connection c) {
    Map<String, Object> d = new LinkedHashMap<>();
    d.put("label_text", c.labelText());
    d.put("qr", c.qr());
    d.put("a", Map.of("item", c.aItemLabel(), "port", c.aPort()));
    d.put("b", Map.of("item", c.bItemLabel(), "port", c.bPort()));
    if (c.cableTag() != null) {
      d.put("cable", Map.of("asset_tag", c.cableTag()));
    }
    return d;
  }

  static String blank(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }
}
