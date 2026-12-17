package dev.homelabinv.core.scan;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.repo.LocationDao;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.util.AssetTags;
import dev.homelabinv.core.util.Macs;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Resolves a scanned or typed code (SPEC 7.1). */
public final class ScanService {
  private final Database db;

  public ScanService(Database db) {
    this.db = db;
  }

  /**
   * Trim, upper-case and undo common keyboard-layout swaps: a scanner set to a German/Polish QWERTZ
   * layout types {@code ß} or {@code /} for {@code -}.
   */
  public static String normalise(String raw) {
    // ß first: upper-casing would turn it into "SS"
    String c = raw == null ? "" : raw.strip().replace('ß', '-').replace('ẞ', '-');
    c = c.toUpperCase(Locale.ROOT);
    if (c.matches("^[A-Z]{1,6}/\\d+$") || c.matches("^[A-Z0-9]+(/[A-Z0-9]+)+$")) {
      c = c.replace('/', '-');
    }
    return c;
  }

  public ScanResult resolve(String raw) {
    String code = normalise(raw);
    if (code.isEmpty()) {
      return new ScanResult.Unknown(code);
    }
    return db.jdbi().withHandle(h -> resolve(h, code));
  }

  static ScanResult resolve(Handle h, String code) {
    ItemDao items = new ItemDao(h);
    // 1–2: asset tag (normalised: HL-123 → HL-000123)
    int digits = ItemService.tagDigits(h);
    Optional<String> tag = AssetTags.normalise(code, digits);
    if (tag.isPresent()) {
      Optional<Item> it = items.findByTag(tag.get());
      if (it.isPresent()) {
        return new ScanResult.ItemHit(tag.get(), it.get());
      }
      // 3: a pre-printed label that isn't an item (PENDING-LABELS 5.1)
      var label = LabelPoolService.find(h, tag.get(), false);
      if (label.isPresent()) {
        switch (label.get().state()) {
          case PENDING, RESERVED -> {
            return new ScanResult.PendingLabel(tag.get(), label.get());
          }
          case VOIDED -> {
            return new ScanResult.VoidedLabel(tag.get(), label.get());
          }
          default -> {}
        }
      }
      // LABEL-REASSIGN 6.4: a code given up in a reassignment explains itself
      if (dev.homelabinv.core.service.TagService.stateOf(h, tag.get())
          instanceof dev.homelabinv.core.service.TagService.Retired r) {
        return new ScanResult.RetiredCode(
            r.code(),
            r.retiredAt(),
            r.lastOwner() == null ? null : r.lastOwner().itemId(),
            r.lastOwner() == null ? null : r.lastOwner().itemName(),
            r.lastOwnerCodeNow());
      }
    }
    // 4: location code
    var loc = h.attach(LocationDao.class).findByCode(code);
    if (loc.isPresent()) {
      return new ScanResult.LocationHit(code, loc.get());
    }
    // 5: C: + first 8 hex of a connection id
    if (code.matches("^C:[0-9A-F]{8}$")) {
      String hex = code.substring(2).toLowerCase(Locale.ROOT);
      var conn =
          h.createQuery(
                  "SELECT id, label_text FROM connections WHERE deleted_at IS NULL"
                      + " AND LOWER(HEX(id)) LIKE CONCAT(:p, '%')")
              .bind("p", hex)
              .map(
                  (rs, ctx) ->
                      new ScanResult.ConnectionHit(
                          code,
                          dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                              rs.getBytes(1)),
                          rs.getString(2)))
              .findFirst();
      if (conn.isPresent()) {
        return conn.get();
      }
    }
    // 6: serial number
    List<Item> bySerial =
        h.createQuery(
                "SELECT "
                    + ItemDao.COLS
                    + " FROM items i WHERE i.deleted_at IS NULL AND UPPER(i.serial_number) = :s ORDER BY i.asset_tag")
            .bind("s", code)
            .map(ItemDao.MAPPER)
            .list();
    if (bySerial.size() == 1) {
      return new ScanResult.ItemHit(code, bySerial.get(0));
    }
    if (bySerial.size() > 1) {
      return new ScanResult.MultipleItems(code, bySerial);
    }
    // 7: MAC in any format → the interface's item
    Optional<String> mac = Macs.normalise(code);
    if (mac.isPresent()) {
      Optional<UUID> itemId =
          h.createQuery("SELECT item_id FROM interfaces WHERE mac = :m AND deleted_at IS NULL")
              .bind("m", mac.get())
              .mapTo(UUID.class)
              .findFirst();
      if (itemId.isPresent()) {
        Optional<Item> it = items.findById(itemId.get());
        if (it.isPresent()) {
          return new ScanResult.ItemHit(code, it.get());
        }
      }
    }
    // 8: "hl612" typed without the dash (PENDING-LABELS 5.1), only after serials and MACs, so a
    // serial like WX12345 still wins (SPEC 6.1)
    String typed = LabelPoolService.normaliseTyped(code, digits);
    if (tag.isEmpty() && typed != null && !typed.equals(code)) {
      ScanResult r = resolve(h, typed);
      if (!(r instanceof ScanResult.Unknown)) {
        return r;
      }
    }
    // 9: a number only (PENDING-LABELS 5.1, 7.2): the code with that number, whatever its prefix
    if (code.matches("^\\d{1," + digits + "}$")) {
      List<String> codes = LabelPoolService.resolveTyped(h, code);
      if (codes.size() == 1) {
        return resolve(h, codes.get(0));
      }
      if (codes.size() > 1) {
        return new ScanResult.Ambiguous(code, codes);
      }
    }
    // a code with a prefix in use that nothing has: never issued (PENDING-LABELS 5.1)
    if (tag.isPresent() && prefixInUse(h, tag.get().substring(0, tag.get().indexOf('-')))) {
      return new ScanResult.NeverIssued(tag.get());
    }
    return new ScanResult.Unknown(code);
  }

  /** True when some item or label uses this prefix, so a code with it is one of ours. */
  static boolean prefixInUse(Handle h, String prefix) {
    String like = prefix + "-%";
    return h.createQuery(
            "SELECT EXISTS (SELECT 1 FROM tag_pool WHERE asset_tag LIKE :p)"
                + " OR EXISTS (SELECT 1 FROM items WHERE asset_tag LIKE :p)")
        .bind("p", like)
        .mapTo(Boolean.class)
        .one();
  }
}
