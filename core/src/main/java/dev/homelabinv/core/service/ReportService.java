package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.search.ItemSearchDao;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.util.Csv;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.jdbi.v3.core.Handle;

/** Reports (SPEC 10.6): Value, Power, Disks, Insurance; each as a table with CSV and PDF export. */
public final class ReportService {
  public static final List<String> NAMES = List.of("value", "power", "disks", "insurance");

  /** A report: title, column headers, rows of cells (strings). */
  public record Table(String title, List<String> headers, List<List<String>> rows) {
    public String csv() {
      StringBuilder sb = new StringBuilder(Csv.line(headers));
      rows.forEach(r -> sb.append(Csv.line(r)));
      return sb.toString();
    }
  }

  private final Database db;

  public ReportService(Database db) {
    this.db = db;
  }

  public Table report(String name) {
    return report(name, null, null);
  }

  /**
   * A report limited to the items of a filter (FILTERS 7.2 "Limit to": a view or a custom filter).
   * {@code limit} null or empty = every item, as before; {@code label} names the limit in the title
   * ("Value (PLN) · limited to: Overdue"), so exported files say what they cover.
   */
  public Table report(String name, FilterSpec limit, String label) {
    Limit l = new Limit(limit == null || limit.isEmpty() ? null : limit, label);
    Table t =
        switch (name.toLowerCase(Locale.ROOT)) {
          case "value" -> value(l);
          case "power" -> power(l);
          case "disks" -> disks(l);
          case "insurance" -> insurance(l);
          default ->
              throw new dev.homelabinv.core.error.ValidationException(
                  "report_unknown", "report", "Reports: " + String.join(", ", NAMES) + ".");
        };
    if (l.spec() == null) {
      return t;
    }
    return new Table(
        t.title() + " · limited to: " + (label == null || label.isBlank() ? "a filter" : label),
        t.headers(),
        t.rows());
  }

  /** The "Limit to" filter of a report run; {@code spec} null = no limit. */
  record Limit(FilterSpec spec, String label) {
    static final Limit NONE = new Limit(null, null);

    /** " AND <i.id IN (…)> " for the item alias {@code a}, or "". */
    String and(Handle h, String a) {
      var r = restriction(h, a);
      return r == null ? "" : " AND " + r.sql() + " ";
    }

    ItemSearchDao.Restriction restriction(Handle h, String a) {
      return spec == null ? null : SearchService.restriction(h, spec, a + ".id");
    }

    /** Binds the limit's parameters (only when the statement contains {@link #and}). */
    <S extends org.jdbi.v3.core.statement.SqlStatement<S>> S bind(Handle h, S q) {
      var r = restriction(h, "i");
      return r == null ? q : r.bind(q);
    }
  }

  static String m(BigDecimal b) {
    return b == null ? "0" : b.setScale(2, RoundingMode.HALF_UP).toPlainString();
  }

  /** Total cost by category, location and year; sold totals; net spend. */
  public Table value() {
    return value(Limit.NONE);
  }

  /**
   * With a limit, shipping counts the purchases that have a line for a matching item, and "sold"
   * the matching items.
   */
  Table value(Limit lim) {
    return db.jdbi()
        .withHandle(
            h -> {
              List<List<String>> rows = new ArrayList<>();
              String cur =
                  SettingsService.getString(
                      h, "currency", dev.homelabinv.core.service.LocalDefaults.currency());
              String base =
                  " FROM purchase_lines l JOIN purchases p ON p.id = l.purchase_id JOIN items i ON i.id = l.item_id"
                      + " WHERE l.deleted_at IS NULL AND p.deleted_at IS NULL AND i.deleted_at IS NULL ";
              // after base.replace(" WHERE", …): the limit's subquery has its own WHERE
              String lw = lim.and(h, "i");
              for (var r :
                  lim.bind(
                          h,
                          h.createQuery(
                              "SELECT c.name, SUM(l.unit_price * l.quantity), COUNT(*)"
                                  + base.replace(
                                      " WHERE", " JOIN categories c ON c.id = i.category_id WHERE")
                                  + lw
                                  + "GROUP BY c.name ORDER BY 2 DESC"))
                      .map(
                          (rs, c) ->
                              List.of(
                                  "category",
                                  rs.getString(1),
                                  m(rs.getBigDecimal(2)),
                                  String.valueOf(rs.getInt(3))))
                      .list()) {
                rows.add(r);
              }
              for (var r :
                  lim.bind(
                          h,
                          h.createQuery(
                              "SELECT COALESCE("
                                  + siteCode("lo")
                                  + ", '(none)'), SUM(l.unit_price * l.quantity), COUNT(*)"
                                  + base.replace(
                                      " WHERE",
                                      " LEFT JOIN locations lo ON lo.id = i.location_id WHERE")
                                  + lw
                                  + "GROUP BY 1 ORDER BY 2 DESC"))
                      .map(
                          (rs, c) ->
                              List.of(
                                  "site",
                                  rs.getString(1),
                                  m(rs.getBigDecimal(2)),
                                  String.valueOf(rs.getInt(3))))
                      .list()) {
                rows.add(r);
              }
              BigDecimal bought = BigDecimal.ZERO;
              for (var r :
                  lim.bind(
                          h,
                          h.createQuery(
                              "SELECT YEAR(p.order_date), SUM(l.unit_price * l.quantity) + 0, COUNT(*)"
                                  + base
                                  + lw
                                  + "GROUP BY 1 ORDER BY 1"))
                      .map(
                          (rs, c) -> new Object[] {rs.getInt(1), rs.getBigDecimal(2), rs.getInt(3)})
                      .list()) {
                rows.add(
                    List.of(
                        "year", String.valueOf(r[0]), m((BigDecimal) r[1]), String.valueOf(r[2])));
                bought = bought.add((BigDecimal) r[1]);
              }
              BigDecimal ship =
                  lim.bind(
                          h,
                          h.createQuery(
                              "SELECT COALESCE(SUM(p.shipping_cost), 0) FROM purchases p WHERE p.deleted_at IS NULL"
                                  + (lim.spec() == null
                                      ? ""
                                      : " AND EXISTS (SELECT 1 FROM purchase_lines pl JOIN items i ON i.id = pl.item_id"
                                          + " WHERE pl.purchase_id = p.id AND pl.deleted_at IS NULL"
                                          + lim.and(h, "i")
                                          + ")")))
                      .mapTo(BigDecimal.class)
                      .one();
              BigDecimal sold =
                  lim.bind(
                          h,
                          h.createQuery(
                              "SELECT COALESCE(SUM(i.sold_price), 0) FROM items i WHERE i.deleted_at IS NULL AND i.sold_price IS NOT NULL"
                                  + lim.and(h, "i")))
                      .mapTo(BigDecimal.class)
                      .one();
              int soldN =
                  lim.bind(
                          h,
                          h.createQuery(
                              "SELECT COUNT(*) FROM items i WHERE i.deleted_at IS NULL AND i.sold_price IS NOT NULL"
                                  + lim.and(h, "i")))
                      .mapTo(Integer.class)
                      .one();
              rows.add(List.of("total", "shipping", m(ship), ""));
              rows.add(List.of("total", "bought", m(bought.add(ship)), ""));
              rows.add(List.of("total", "sold", m(sold), String.valueOf(soldN)));
              rows.add(List.of("total", "net spend", m(bought.add(ship).subtract(sold)), ""));
              return new Table(
                  "Value (" + cur + ")", List.of("Group", "Name", "Total", "Items"), rows);
            });
  }

  /**
   * SQL for the site (address) code of location alias {@code a}: its nearest site ancestor, not the
   * first code segment, which is a street once streets exist (V13). Falls back to the first
   * segment; null when {@code a} is null.
   */
  static String siteCode(String a) {
    return "COALESCE((SELECT s.code FROM locations s WHERE s.type = 'site' AND s.kind IS NULL"
        + " AND "
        + a
        + ".path LIKE CONCAT(s.path, '%') ORDER BY s.depth DESC LIMIT 1), SUBSTRING_INDEX("
        + a
        + ".code, '-', 1))";
  }

  /** Watts per rack and per site, and the yearly cost (W × 24 × 365 / 1000 × price). */
  public Table power() {
    return power(Limit.NONE);
  }

  Table power(Limit lim) {
    return db.jdbi()
        .withHandle(
            h -> {
              BigDecimal price =
                  SettingsService.get(h, "power.price_kwh")
                      .map(n -> n.decimalValue())
                      .orElse(new BigDecimal("1.10"));
              String cur =
                  SettingsService.getString(
                      h, "currency", dev.homelabinv.core.service.LocalDefaults.currency());
              List<List<String>> rows = new ArrayList<>();
              String w = "SUM(COALESCE(i.power_draw_w, 0))";
              // racks: items located in the rack (children inherit the rack as location)
              for (var r :
                  lim.bind(
                          h,
                          h.createQuery(
                              "SELECT l.code, "
                                  + w
                                  + " FROM items i JOIN locations l ON l.id = i.location_id"
                                  + " WHERE i.deleted_at IS NULL AND i.status = 'deployed' AND l.type = 'rack'"
                                  + lim.and(h, "i")
                                  + " GROUP BY l.code ORDER BY 2 DESC"))
                      .map((rs, c) -> new Object[] {rs.getString(1), rs.getInt(2)})
                      .list()) {
                rows.add(row("rack", (String) r[0], (Integer) r[1], price));
              }
              for (var r :
                  lim.bind(
                          h,
                          h.createQuery(
                              "SELECT "
                                  + siteCode("l")
                                  + ", "
                                  + w
                                  + " FROM items i JOIN locations l ON l.id = i.location_id"
                                  + " WHERE i.deleted_at IS NULL AND i.status = 'deployed'"
                                  + lim.and(h, "i")
                                  + " GROUP BY 1 ORDER BY 2 DESC"))
                      .map((rs, c) -> new Object[] {rs.getString(1), rs.getInt(2)})
                      .list()) {
                rows.add(row("site", (String) r[0], (Integer) r[1], price));
              }
              return new Table(
                  "Power (deployed items, " + price.toPlainString() + " " + cur + "/kWh)",
                  List.of("Group", "Name", "Watts", "kWh / year", "Cost / year"),
                  rows);
            });
  }

  static List<String> row(String g, String n, int watts, BigDecimal price) {
    BigDecimal kwh =
        BigDecimal.valueOf(watts)
            .multiply(BigDecimal.valueOf(24 * 365))
            .divide(BigDecimal.valueOf(1000), 1, RoundingMode.HALF_UP);
    return List.of(g, n, String.valueOf(watts), kwh.toPlainString(), m(kwh.multiply(price)));
  }

  /** Every disk (items with capacity_bytes), highest power-on hours first. */
  public Table disks() {
    return disks(Limit.NONE);
  }

  Table disks(Limit lim) {
    return db.jdbi()
        .withHandle(
            h -> {
              List<List<String>> rows = new ArrayList<>();
              lim.bind(
                      h,
                      h.createQuery(
                          "SELECT i.asset_tag, i.name, i.serial_number, JSON_EXTRACT(i.custom, '$.capacity_bytes'), JSON_EXTRACT(i.custom, '$.power_on_hours'),"
                              + " JSON_UNQUOTE(JSON_EXTRACT(i.custom, '$.smart_status')), JSON_UNQUOTE(JSON_EXTRACT(i.custom, '$.zfs_pool')),"
                              + " COALESCE(p.hostname, p.name, ''), i.status"
                              + " FROM items i LEFT JOIN items p ON p.id = i.parent_id"
                              + " WHERE i.deleted_at IS NULL AND (JSON_CONTAINS_PATH(i.custom, 'one', '$.capacity_bytes')"
                              + " OR i.category_id IN (SELECT category_id FROM custom_field_defs WHERE field_key = 'capacity_bytes'))"
                              + lim.and(h, "i")
                              + " ORDER BY CAST(JSON_EXTRACT(i.custom, '$.power_on_hours') AS UNSIGNED) DESC, i.asset_tag"))
                  .map(
                      (rs, c) -> {
                        String cap = rs.getString(4);
                        String capH =
                            cap == null || "null".equals(cap)
                                ? ""
                                : dev.homelabinv.core.util.Bytes.format(
                                    Long.parseLong(cap.replaceAll("\\D", "")));
                        String poh = rs.getString(5);
                        return List.of(
                            rs.getString(1),
                            rs.getString(2),
                            n(rs.getString(3)),
                            capH,
                            poh == null || "null".equals(poh) ? "" : poh,
                            n(rs.getString(6)),
                            n(rs.getString(7)),
                            n(rs.getString(8)),
                            rs.getString(9));
                      })
                  .list()
                  .forEach(rows::add);
              return new Table(
                  "Disks",
                  List.of(
                      "Tag",
                      "Name",
                      "Serial",
                      "Capacity",
                      "Power-on h",
                      "SMART",
                      "ZFS pool",
                      "Host",
                      "Status"),
                  rows);
            });
  }

  static String n(String s) {
    return s == null || "null".equals(s) ? "" : s;
  }

  /** All owned items with serial, purchase price and date, grouped by site. */
  public Table insurance() {
    return insurance(Limit.NONE);
  }

  Table insurance(Limit lim) {
    return db.jdbi()
        .withHandle(
            h -> {
              List<List<String>> rows = new ArrayList<>();
              lim.bind(
                      h,
                      h.createQuery(
                          "SELECT COALESCE("
                              + siteCode("lo")
                              + ", '(none)'), i.asset_tag, i.name, COALESCE(i.serial_number, ''),"
                              + " (SELECT l.unit_price FROM purchase_lines l JOIN purchases p ON p.id = l.purchase_id WHERE l.item_id = i.id AND l.deleted_at IS NULL ORDER BY p.order_date DESC LIMIT 1),"
                              + " (SELECT p.order_date FROM purchase_lines l JOIN purchases p ON p.id = l.purchase_id WHERE l.item_id = i.id AND l.deleted_at IS NULL ORDER BY p.order_date DESC LIMIT 1),"
                              + " i.photo_id IS NOT NULL"
                              + " FROM items i LEFT JOIN locations lo ON lo.id = i.location_id"
                              + " WHERE i.deleted_at IS NULL AND i.status NOT IN ('sold','disposed','lost') AND i.is_consumable = FALSE"
                              + lim.and(h, "i")
                              + " ORDER BY 1, i.asset_tag"))
                  .map(
                      (rs, c) ->
                          List.of(
                              rs.getString(1),
                              rs.getString(2),
                              rs.getString(3),
                              rs.getString(4),
                              rs.getBigDecimal(5) == null ? "" : m(rs.getBigDecimal(5)),
                              rs.getDate(6) == null ? "" : rs.getDate(6).toString(),
                              rs.getBoolean(7) ? "yes" : ""))
                  .list()
                  .forEach(rows::add);
              return new Table(
                  "Insurance export",
                  List.of("Site", "Tag", "Name", "Serial", "Price", "Bought", "Photo"),
                  rows);
            });
  }

  /** A simple A4 PDF of a table; the insurance report adds each item's photo (SPEC 10.6). */
  public byte[] pdf(Table t) {
    boolean photos = t.title().startsWith("Insurance");
    try (PDDocument doc = new PDDocument()) {
      PDFont font =
          PDType0Font.load(doc, ReportService.class.getResourceAsStream("/fonts/DejaVuSans.ttf"));
      PDFont bold =
          PDType0Font.load(
              doc, ReportService.class.getResourceAsStream("/fonts/DejaVuSans-Bold.ttf"));
      PDRectangle a4 = PDRectangle.A4;
      float margin = 36;
      float usable = a4.getWidth() - 2 * margin;
      float colW = usable / t.headers().size();
      float rowH = photos ? 44 : 14;
      PDPage page = null;
      PDPageContentStream cs = null;
      float y = 0;
      int n = 0;
      for (int r = -1; r < t.rows().size(); r++) {
        if (cs == null || y < margin + rowH) {
          if (cs != null) {
            cs.close();
          }
          page = new PDPage(a4);
          doc.addPage(page);
          cs = new PDPageContentStream(doc, page);
          y = a4.getHeight() - margin;
          cs.beginText();
          cs.setFont(bold, 14);
          cs.newLineAtOffset(margin, y);
          cs.showText(t.title() + (n++ > 0 ? " (cont.)" : ""));
          cs.endText();
          y -= 22;
          float x = margin;
          for (String hd : t.headers()) {
            text(cs, bold, 8, x, y, hd, colW);
            x += colW;
          }
          y -= 14;
          if (r == -1) {
            continue;
          }
        }
        if (r < 0) {
          continue;
        }
        List<String> row = t.rows().get(r);
        float x = margin;
        for (String cell : row) {
          text(cs, font, 8, x, y, cell, colW);
          x += colW;
        }
        if (photos && "yes".equals(row.get(row.size() - 1))) {
          byte[] thumb = db.jdbi().withHandle(h -> photoThumb(h, row.get(1)));
          if (thumb != null) {
            var img = JPEGFactory.createFromByteArray(doc, thumb);
            float k = Math.min(colW / img.getWidth(), (rowH - 4) / img.getHeight());
            cs.drawImage(
                img,
                margin + colW * (row.size() - 1),
                y - rowH + 12,
                img.getWidth() * k,
                img.getHeight() * k);
          }
        }
        y -= rowH;
      }
      if (cs != null) {
        cs.close();
      }
      ByteArrayOutputStream bo = new ByteArrayOutputStream();
      doc.save(bo);
      return bo.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static byte[] photoThumb(Handle h, String tag) {
    return h.createQuery(
            "SELECT t.jpeg FROM items i JOIN attachment_thumbs t ON t.attachment_id = i.photo_id AND t.size_px = 256 WHERE i.asset_tag = :t")
        .bind("t", tag)
        .map((rs, c) -> rs.getBytes(1))
        .findOne()
        .orElse(null);
  }

  static void text(
      PDPageContentStream cs, PDFont f, float size, float x, float y, String s, float maxW)
      throws IOException {
    String v = s == null ? "" : s;
    while (!v.isEmpty() && f.getStringWidth(v) / 1000 * size > maxW - 4) {
      v = v.substring(0, v.length() - 1);
    }
    cs.beginText();
    cs.setFont(f, size);
    cs.newLineAtOffset(x, y);
    cs.showText(v);
    cs.endText();
  }
}
