package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.HomelabInvException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.util.Csv;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * CSV export and import with the same columns (SPEC 13.5). An import runs in one transaction; a dry
 * run does the same work and rolls it back, so it reports exactly what the import would do. Updates
 * change only the cells whose value differs from the current one.
 */
public final class CsvService {
  public static final List<String> COLUMNS =
      List.of(
          "asset_tag",
          "name",
          "category",
          "manufacturer",
          "model",
          "part_number",
          "serial_number",
          "status",
          "condition",
          "location_code",
          "parent_tag",
          "slot",
          "hostname",
          "primary_ip",
          "tags",
          "types",
          "quantity",
          "unit",
          "purchase_date",
          "vendor",
          "price",
          "currency",
          "warranty_months",
          "description",
          "links");

  /**
   * LABEL-REASSIGN 6.7: optional export columns. Import reads {@code exported_at} for the
   * moved-code check and ignores {@code previous_codes}; neither is ever written to an item.
   */
  public static final List<String> EXTRA_COLUMNS = List.of("previous_codes", "exported_at");

  /** Which optional columns an export adds (LABEL-REASSIGN 6.7). */
  public record ExportOptions(boolean previousCodes, boolean exportedAt) {
    public static final ExportOptions NONE = new ExportOptions(false, false);
  }

  /**
   * LABEL-REASSIGN 6.7: the import's moved-code check. {@code exportedAt} is used for rows without
   * an {@code exported_at} cell (the date entered in the wizard; null = no check for those rows).
   * {@code matchCurrentOwner} = rows whose code changed owner after the export update the current
   * owner instead of being errors.
   */
  public record ImportCheck(java.time.Instant exportedAt, boolean matchCurrentOwner) {
    public static final ImportCheck NONE = new ImportCheck(null, false);
  }

  /** One problem, with its line (1 = header) and column. */
  public record RowError(int line, String column, String message) {}

  /** What an import did (or would do, for a dry run). */
  public record Report(
      int created,
      int updated,
      int unchanged,
      List<RowError> errors,
      boolean dryRun,
      List<String> ownerChanged) {
    public Report(int created, int updated, int unchanged, List<RowError> errors, boolean dryRun) {
      this(created, updated, unchanged, errors, dryRun, List.of());
    }

    public boolean ok() {
      return errors.isEmpty();
    }
  }

  private final Database db;

  public CsvService(Database db) {
    this.db = db;
  }

  // ---------- export ----------

  /** Export of every item matching a filter (the Items filter language). */
  public String export(Actor actor, String filter) {
    return export(actor, filter, ExportOptions.NONE);
  }

  /** As {@link #export(Actor, String)} with the optional columns (LABEL-REASSIGN 6.7). */
  public String export(Actor actor, String filter, ExportOptions opts) {
    Permissions.require(actor, Action.EXPORT_CSV);
    SearchService ss = new SearchService(db);
    List<ItemRow> rows = new ArrayList<>();
    var cursor = (dev.homelabinv.core.search.ItemSearchDao.Cursor) null;
    while (true) {
      var page = ss.page(filter == null ? "" : filter, Sort.parse("asset_tag"), cursor, 1000);
      rows.addAll(page.rows());
      if (page.next() == null || page.rows().isEmpty()) {
        break;
      }
      cursor = page.next();
    }
    return write(rows.stream().map(ItemRow::item).toList(), opts);
  }

  /**
   * FILTERS 7.2: every item of a filter, in the list's sort order (not asset-tag order), in the
   * import columns.
   */
  public String export(
      Actor actor,
      dev.homelabinv.core.filter.FilterSpec spec,
      dev.homelabinv.core.search.ItemSearchDao.Sort sort,
      ExportOptions opts) {
    Permissions.require(actor, Action.EXPORT_CSV);
    List<ItemRow> rows =
        new SearchService(db).all(spec, sort == null ? Sort.parse("asset_tag") : sort);
    return write(rows.stream().map(ItemRow::item).toList(), opts);
  }

  /**
   * FILTERS 7.2: the Items list as shown: the given headers (the visible columns) and cells (the
   * filtered rows in the list's sort), as CSV.
   */
  public String exportTable(Actor actor, List<String> headers, List<List<String>> rows) {
    Permissions.require(actor, Action.EXPORT_CSV);
    StringBuilder sb = new StringBuilder(Csv.line(headers));
    rows.forEach(r -> sb.append(Csv.line(r)));
    return sb.toString();
  }

  /** Export of the given items (the Items bulk action), in asset-tag order. */
  public String exportItems(Actor actor, List<Item> items) {
    return exportItems(actor, items, ExportOptions.NONE);
  }

  /** As {@link #exportItems(Actor, List)} with the optional columns (LABEL-REASSIGN 6.7). */
  public String exportItems(Actor actor, List<Item> items, ExportOptions opts) {
    Permissions.require(actor, Action.EXPORT_CSV);
    return write(
        items.stream().sorted(java.util.Comparator.comparing(Item::assetTag)).toList(), opts);
  }

  private String write(List<Item> items, ExportOptions opts) {
    ExportOptions o = opts == null ? ExportOptions.NONE : opts;
    return db.jdbi()
        .withHandle(
            h -> {
              Set<String> customKeys = new TreeSet<>();
              for (Item r : items) {
                if (r.custom() != null) {
                  r.custom().keySet().stream()
                      .filter(k -> !k.equals("_removed"))
                      .forEach(customKeys::add);
                }
              }
              List<String> header = new ArrayList<>(COLUMNS);
              customKeys.forEach(k -> header.add("custom." + k));
              if (o.previousCodes()) {
                header.add("previous_codes");
              }
              String exportedAt = null;
              if (o.exportedAt()) {
                header.add("exported_at");
                // database time: history is stamped by the database too
                exportedAt =
                    h.createQuery("SELECT UTC_TIMESTAMP(6)")
                        .map((rs, c) -> rs.getTimestamp(1).toInstant())
                        .one()
                        .toString();
              }
              StringBuilder sb = new StringBuilder(Csv.line(header));
              for (Item r : items) {
                Map<String, String> v = values(h, r);
                if (o.previousCodes()) {
                  v.put("previous_codes", previousCodes(h, r));
                }
                if (exportedAt != null) {
                  v.put("exported_at", exportedAt);
                }
                List<String> line = new ArrayList<>();
                for (String c : header) {
                  line.add(v.getOrDefault(c, ""));
                }
                sb.append(Csv.line(line));
              }
              return sb.toString();
            });
  }

  /** Codes the item had before its current one, newest first, ";"-separated (6.7). */
  static String previousCodes(Handle h, Item i) {
    LinkedHashSet<String> codes = new LinkedHashSet<>();
    for (var row : dev.homelabinv.core.repo.TagHistoryDao.forItem(h, i.id())) {
      if (!row.assetTag().equals(i.assetTag())) {
        codes.add(row.assetTag());
      }
    }
    return String.join(";", codes);
  }

  /** The export cells of one item (also used to see which cells an import changes). */
  static Map<String, String> values(Handle h, Item i) {
    Map<String, String> v = new LinkedHashMap<>();
    v.put("asset_tag", i.assetTag());
    v.put("name", s(i.name()));
    v.put(
        "category",
        h.createQuery("SELECT name FROM categories WHERE id = :c")
            .bind("c", i.categoryId())
            .mapTo(String.class)
            .findOne()
            .orElse(""));
    v.put(
        "manufacturer",
        i.manufacturerId() == null
            ? ""
            : h.createQuery("SELECT name FROM manufacturers WHERE id = :m")
                .bind("m", i.manufacturerId())
                .mapTo(String.class)
                .findOne()
                .orElse(""));
    v.put("model", s(i.model()));
    v.put("part_number", s(i.partNumber()));
    v.put("serial_number", s(i.serialNumber()));
    v.put("status", i.status().db());
    v.put("condition", i.condition() == null ? "" : i.condition().db());
    v.put(
        "location_code",
        i.locationId() == null
            ? ""
            : h.createQuery("SELECT code FROM locations WHERE id = :l")
                .bind("l", i.locationId())
                .mapTo(String.class)
                .findOne()
                .orElse(""));
    v.put(
        "parent_tag",
        i.parentId() == null
            ? ""
            : h.createQuery("SELECT asset_tag FROM items WHERE id = :p")
                .bind("p", i.parentId())
                .mapTo(String.class)
                .findOne()
                .orElse(""));
    v.put("slot", s(i.slot()));
    v.put("hostname", s(i.hostname()));
    v.put("primary_ip", s(i.primaryIp()));
    v.put(
        "tags",
        String.join(
            ";",
            h.createQuery(
                    "SELECT t.name FROM item_tags it JOIN tags t ON t.id = it.tag_id WHERE it.item_id = :i ORDER BY t.name")
                .bind("i", i.id())
                .mapTo(String.class)
                .list()));
    // FIXES F-02
    v.put(
        "types",
        String.join(
            ";",
            h.attach(dev.homelabinv.core.repo.CategoryTypeDao.class).ofItem(i.id()).stream()
                .map(dev.homelabinv.core.domain.CategoryType::name)
                .toList()));
    v.put("quantity", i.consumable() && i.quantity() != null ? plain(i.quantity()) : "");
    v.put("unit", s(i.unit()));
    var line =
        h.createQuery(
                "SELECT p.order_date, v.name, l.unit_price, p.currency, l.warranty_months FROM purchase_lines l JOIN purchases p ON p.id = l.purchase_id"
                    + " LEFT JOIN vendors v ON v.id = p.vendor_id WHERE l.item_id = :i AND l.deleted_at IS NULL AND p.deleted_at IS NULL"
                    + " ORDER BY p.order_date DESC LIMIT 1")
            .bind("i", i.id())
            .map(
                (rs, c) -> {
                  int wm = rs.getInt(5);
                  boolean wmNull = rs.wasNull();
                  return new String[] {
                    rs.getDate(1) == null ? "" : rs.getDate(1).toString(),
                    s(rs.getString(2)),
                    plain(rs.getBigDecimal(3)),
                    s(rs.getString(4)),
                    wmNull ? "" : String.valueOf(wm)
                  };
                })
            .findOne();
    String[] pl = line.orElse(new String[] {"", "", "", "", ""});
    v.put("purchase_date", pl[0]);
    v.put("vendor", pl[1]);
    v.put("price", pl[2]);
    v.put("currency", pl[3]);
    v.put("warranty_months", pl[4]);
    v.put("description", s(i.description()));
    v.put("links", LinkService.csv(LinkService.links(h, i.id()))); // FIXES F-04
    if (i.custom() != null) {
      i.custom()
          .forEach(
              (k, val) -> {
                if (!k.equals("_removed")) {
                  v.put("custom." + k, cell(val));
                }
              });
    }
    return v;
  }

  static String s(String x) {
    return x == null ? "" : x;
  }

  static String plain(BigDecimal b) {
    return b == null ? "" : b.stripTrailingZeros().toPlainString();
  }

  static String cell(Object o) {
    if (o == null) {
      return "";
    }
    if (o instanceof Collection<?> c) {
      return String.join(";", c.stream().map(String::valueOf).toList());
    }
    if (o instanceof BigDecimal b) {
      return plain(b);
    }
    return o.toString();
  }

  // ---------- import ----------

  /** Thrown to roll back a dry run or an import with errors. */
  static final class Rollback extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final Report report;

    Rollback(Report r) {
      super("rollback", null, false, false);
      report = r;
    }
  }

  /** The CSV's header row and its suggested column mapping (auto-matched by name). */
  public static Map<String, String> suggestMapping(List<String> header) {
    Map<String, String> m = new LinkedHashMap<>();
    Map<String, String> synonyms =
        Map.ofEntries(
            Map.entry("tag", "asset_tag"),
            Map.entry("asset", "asset_tag"),
            Map.entry("asset tag", "asset_tag"),
            Map.entry("serial", "serial_number"),
            Map.entry("serial number", "serial_number"),
            Map.entry("sn", "serial_number"),
            Map.entry("location", "location_code"),
            Map.entry("loc", "location_code"),
            Map.entry("ip", "primary_ip"),
            Map.entry("ip address", "primary_ip"),
            Map.entry("labels", "tags"),
            Map.entry("notes", "description"),
            Map.entry("purchase price", "price"),
            Map.entry("purchase cost", "price"),
            Map.entry("purchased", "purchase_date"),
            Map.entry("purchase date", "purchase_date"),
            Map.entry("supplier", "vendor"),
            Map.entry("qty", "quantity"),
            Map.entry("model number", "model"),
            Map.entry("model no.", "model"),
            Map.entry("warranty", "warranty_months"));
    for (String h0 : header) {
      String h = h0.trim();
      String low = h.toLowerCase(Locale.ROOT);
      if (COLUMNS.contains(low) || EXTRA_COLUMNS.contains(low) || low.startsWith("custom.")) {
        m.put(h0, low);
      } else if (synonyms.containsKey(low)) {
        m.put(h0, synonyms.get(low));
      } else if (COLUMNS.contains(low.replace(' ', '_'))) {
        m.put(h0, low.replace(' ', '_'));
      } else {
        m.put(h0, "");
      }
    }
    return m;
  }

  /**
   * Imports CSV text. {@code mapping} maps CSV headers to columns ("" = ignore); null = auto. With
   * {@code dryRun} everything is checked and rolled back.
   */
  public Report importCsv(
      Actor actor,
      String text,
      Map<String, String> mapping,
      boolean createMissing,
      boolean dryRun) {
    return importCsv(actor, text, mapping, Map.of(), createMissing, dryRun);
  }

  /**
   * As above; {@code categoryMap} replaces category cells (file value, case-insensitive → the name
   * of the category to use instead), as picked in the desktop's mapping step (SPEC-MENUS 9.1).
   */
  public Report importCsv(
      Actor actor,
      String text,
      Map<String, String> mapping,
      Map<String, String> categoryMap,
      boolean createMissing,
      boolean dryRun) {
    return importCsv(actor, text, mapping, categoryMap, createMissing, dryRun, ImportCheck.NONE);
  }

  /**
   * As above, with the moved-code check (LABEL-REASSIGN 6.7): a row whose code changed owner after
   * the file was exported (its {@code exported_at} cell, else {@code check.exportedAt()}) is an
   * error "HL-000123 changed owner on 2026-12-09, after this file was exported." unless {@code
   * check.matchCurrentOwner()}.
   */
  public Report importCsv(
      Actor actor,
      String text,
      Map<String, String> mapping,
      Map<String, String> categoryMap,
      boolean createMissing,
      boolean dryRun,
      ImportCheck check) {
    Permissions.require(actor, Action.IMPORT_CSV);
    ImportCheck chk = check == null ? ImportCheck.NONE : check;
    Map<String, String> catMap = new java.util.HashMap<>();
    if (categoryMap != null) {
      categoryMap.forEach(
          (k, v) -> {
            if (k != null && v != null && !v.isBlank()) {
              catMap.put(k.trim().toLowerCase(Locale.ROOT), v.trim());
            }
          });
    }
    char delim = Csv.detect(text);
    List<List<String>> rows = Csv.parse(text, delim);
    if (rows.isEmpty()) {
      throw new ValidationException("csv_empty", "file", "The file is empty.");
    }
    List<String> header = rows.get(0);
    Map<String, String> map = mapping != null ? mapping : suggestMapping(header);
    List<String> cols = new ArrayList<>();
    List<RowError> headerErrors = new ArrayList<>();
    for (String h : header) {
      String c = map.getOrDefault(h, "");
      if (!c.isEmpty()
          && !COLUMNS.contains(c)
          && !EXTRA_COLUMNS.contains(c)
          && !c.startsWith("custom.")) {
        headerErrors.add(new RowError(1, h, "Unknown column " + h));
        c = "";
      }
      cols.add(c);
    }
    if (!headerErrors.isEmpty()) {
      return new Report(0, 0, 0, headerErrors, dryRun);
    }
    try {
      return db.tx(
          h -> {
            int[] counts = new int[3];
            List<RowError> errors = new ArrayList<>();
            List<String> moved = new ArrayList<>();
            UUID req = dev.homelabinv.core.repo.Ids.newId();
            for (int n = 1; n < rows.size(); n++) {
              List<String> r = rows.get(n);
              if (r.stream().allMatch(String::isBlank)) {
                continue;
              }
              Map<String, String> in = new LinkedHashMap<>();
              for (int c = 0; c < cols.size(); c++) {
                if (!cols.get(c).isEmpty()) {
                  in.put(cols.get(c), c < r.size() ? r.get(c).trim() : "");
                }
              }
              String catCell = in.get("category");
              if (catCell != null && catMap.containsKey(catCell.toLowerCase(Locale.ROOT))) {
                in.put("category", catMap.get(catCell.toLowerCase(Locale.ROOT)));
              }
              int line = n + 1;
              in.remove("previous_codes");
              String exportedCell = in.remove("exported_at");
              // LABEL-REASSIGN 6.7: did the row's code change owner after the export?
              String movedMsg;
              try {
                movedMsg = movedSince(h, in.getOrDefault("asset_tag", ""), exportedCell, chk);
              } catch (RowFailure f) {
                errors.add(new RowError(line, f.column, f.getMessage()));
                continue;
              }
              if (movedMsg != null) {
                moved.add(movedMsg.substring(0, movedMsg.indexOf(' ')));
                if (!chk.matchCurrentOwner()) {
                  errors.add(new RowError(line, "asset_tag", movedMsg));
                  continue;
                }
              }
              String linkSpec = in.remove("links"); // FIXES F-04: resolved after all rows
              try {
                lastCreated = null;
                int what = row(h, actor, in, createMissing, req);
                counts[what]++;
                if (linkSpec != null && !linkSpec.isBlank()) {
                  Item self =
                      lastCreated != null
                          ? lastCreated
                          : ItemService.find(h, in.getOrDefault("asset_tag", "")).orElse(null);
                  if (self != null) {
                    pendingLinks.add(new Object[] {line, self.id(), linkSpec});
                  }
                }
              } catch (RowFailure f) {
                errors.add(new RowError(line, f.column, f.getMessage()));
              } catch (HomelabInvException e) {
                String col =
                    e instanceof ValidationException v && v.field() != null ? v.field() : "";
                errors.add(new RowError(line, col, e.getMessage()));
              }
            }
            for (Object[] pl : pendingLinks) {
              try {
                links(h, actor, (UUID) pl[1], (String) pl[2]);
              } catch (RowFailure f) {
                errors.add(new RowError((Integer) pl[0], "links", f.getMessage()));
              } catch (HomelabInvException e) {
                errors.add(new RowError((Integer) pl[0], "links", e.getMessage()));
              }
            }
            pendingLinks.clear();
            Report rep =
                new Report(counts[0], counts[1], counts[2], errors, dryRun, List.copyOf(moved));
            if (dryRun || !errors.isEmpty()) {
              throw new Rollback(rep);
            }
            return rep;
          });
    } catch (Rollback rb) {
      return rb.report;
    }
  }

  /**
   * SPEC-MENUS 9.1: the distinct values of the column mapped to {@code category} that name no
   * category, in the order they first appear. Hidden categories count as existing (the import
   * accepts them); names compare without case, as the database does.
   */
  public List<String> unknownCategories(String text, Map<String, String> mapping) {
    List<List<String>> rows = Csv.parse(text, Csv.detect(text));
    if (rows.isEmpty()) {
      return List.of();
    }
    List<String> header = rows.get(0);
    Map<String, String> map = mapping != null ? mapping : suggestMapping(header);
    List<Integer> idx = new ArrayList<>();
    for (int c = 0; c < header.size(); c++) {
      if ("category".equals(map.getOrDefault(header.get(c), ""))) {
        idx.add(c);
      }
    }
    if (idx.isEmpty()) {
      return List.of();
    }
    Map<String, String> seen = new LinkedHashMap<>();
    for (int n = 1; n < rows.size(); n++) {
      List<String> r = rows.get(n);
      for (int c : idx) {
        String v = c < r.size() ? r.get(c).trim() : "";
        if (!v.isEmpty()) {
          seen.putIfAbsent(v.toLowerCase(Locale.ROOT), v);
        }
      }
    }
    // the same lookup as ensureCategory, so the collation decides what matches
    return db.jdbi()
        .withHandle(
            h ->
                seen.values().stream()
                    .filter(
                        v ->
                            h.createQuery(
                                        "SELECT COUNT(*) FROM categories"
                                            + " WHERE name = :n AND deleted_at IS NULL")
                                    .bind("n", v)
                                    .mapTo(Integer.class)
                                    .one()
                                == 0)
                    .toList());
  }

  /**
   * The moved-code message for a row, or null: the code changed owner after the export time (the
   * row's {@code exported_at} cell, else the wizard's date).
   */
  static String movedSince(Handle h, String rawTag, String exportedCell, ImportCheck chk) {
    if (rawTag == null || rawTag.isBlank()) {
      return null;
    }
    java.time.Instant since = chk.exportedAt();
    if (exportedCell != null && !exportedCell.isBlank()) {
      since = parseInstant(exportedCell.strip());
    }
    if (since == null) {
      return null;
    }
    String tag =
        dev.homelabinv.core.util.AssetTags.normalise(rawTag, ItemService.tagDigits(h))
            .orElse(rawTag.strip());
    return dev.homelabinv.core.repo.TagHistoryDao.changedOwnerAfter(h, tag, since)
        .map(
            when ->
                tag
                    + " changed owner on "
                    + java.time.LocalDate.ofInstant(when, java.time.ZoneOffset.UTC)
                    + ", after this file was exported.")
        .orElse(null);
  }

  /** {@code 2026-12-09T10:15:30Z}, {@code 2026-12-09 10:15:30} (UTC) or {@code 2026-12-09}. */
  static java.time.Instant parseInstant(String v) {
    try {
      return java.time.Instant.parse(v);
    } catch (java.time.format.DateTimeParseException e) {
      // try the next form
    }
    try {
      return java.time.LocalDateTime.parse(v.replace(' ', 'T')).toInstant(java.time.ZoneOffset.UTC);
    } catch (java.time.format.DateTimeParseException e) {
      // try the next form
    }
    try {
      return LocalDate.parse(v).atStartOfDay(java.time.ZoneOffset.UTC).toInstant();
    } catch (java.time.format.DateTimeParseException e) {
      throw new RowFailure("exported_at", "exported_at: not a date and time (" + v + ").");
    }
  }

  private final List<Object[]> pendingLinks = new ArrayList<>();

  /**
   * FIXES F-04: the {@code links} cell, "paired_with:HL-000231;accessory_of:HL-000100". Links that
   * already exist are kept; missing ones are created.
   */
  static void links(Handle h, Actor actor, UUID self, String spec) {
    List<LinkService.LinkView> have = LinkService.links(h, self);
    for (String part : spec.split(";")) {
      String p = part.strip();
      if (p.isEmpty()) {
        continue;
      }
      int colon = p.indexOf(':');
      if (colon <= 0) {
        throw new RowFailure("links", "Links: type:TAG, separated by ';' (got '" + p + "').");
      }
      String type = p.substring(0, colon).strip();
      String tag = p.substring(colon + 1).strip();
      Item other =
          ItemService.find(h, tag)
              .orElseThrow(() -> new RowFailure("links", "No item " + tag + " to link to."));
      boolean exists =
          have.stream()
              .anyMatch(
                  l -> l.other().id().equals(other.id()) && l.type().code().equalsIgnoreCase(type));
      if (!exists) {
        LinkService.link(h, actor, self, other.id(), type, null);
      }
    }
  }

  static UUID locationId(Handle h, String code) {
    try {
      return LocationService.byCode(h, code).id();
    } catch (dev.homelabinv.core.error.NotFoundException e) {
      throw new RowFailure("location_code", "No location " + code + ".");
    }
  }

  /** A row error tied to a column. */
  static final class RowFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final String column;

    RowFailure(String column, String msg) {
      super(msg, null, false, false);
      this.column = column;
    }
  }

  private Item lastCreated;

  /** 0 = created, 1 = updated, 2 = unchanged. */
  int row(Handle h, Actor actor, Map<String, String> in, boolean createMissing, UUID req) {
    ItemService items = new ItemService(db);
    String tag = in.getOrDefault("asset_tag", "");
    if (tag.isEmpty()) {
      return create(h, actor, in, createMissing, items) ? 0 : 2;
    }
    java.util.Optional<Item> found = ItemService.find(h, tag);
    if (found.isEmpty()) {
      // PENDING-LABELS 7.1: a pending label's code fills that label ("filled by import")
      String code =
          dev.homelabinv.core.util.AssetTags.normalise(
                  tag.toUpperCase(java.util.Locale.ROOT), ItemService.tagDigits(h))
              .orElse(tag);
      var label = LabelPoolService.find(h, code, false);
      if (label.isPresent() && label.get().state() == LabelPoolService.State.PENDING) {
        Map<String, String> withTag = new LinkedHashMap<>(in);
        withTag.put("asset_tag", code);
        create(h, actor, withTag, createMissing, items);
        h.createUpdate(
                "UPDATE tag_pool_events SET reason = 'import' WHERE asset_tag = :c"
                    + " AND to_state = 'filled' ORDER BY occurred_at DESC LIMIT 1")
            .bind("c", code)
            .execute();
        return 0;
      }
      if (label.isPresent() && label.get().state() != LabelPoolService.State.FILLED) {
        throw new RowFailure(
            "asset_tag",
            switch (label.get().state()) {
              case RESERVED -> code + " isn't recorded as printed: mark it printed or fill it.";
              case VOIDED -> code + " was thrown away and can't be used.";
              default -> code + " is retired and can't be used.";
            });
      }
      throw new RowFailure("asset_tag", "No item " + tag + " (leave asset_tag empty to create).");
    }
    Item cur = found.get();
    Map<String, String> now = values(h, cur);
    Map<String, String> diff = new LinkedHashMap<>();
    in.forEach(
        (k, v) -> {
          if (!"asset_tag".equals(k) && !Objects.equals(now.getOrDefault(k, ""), v)) {
            diff.put(k, v);
          }
        });
    if (diff.isEmpty()) {
      return 2;
    }
    apply(h, actor, cur, diff, createMissing, items);
    return 1;
  }

  boolean create(
      Handle h, Actor actor, Map<String, String> in, boolean createMissing, ItemService items) {
    if (in.getOrDefault("name", "").isEmpty()) {
      throw new RowFailure("name", "Name is required.");
    }
    String cat = in.getOrDefault("category", "");
    if (cat.isEmpty()) {
      throw new RowFailure("category", "Category is required.");
    }
    ensureCategory(h, actor, cat, createMissing);
    Map<String, Object> f = new LinkedHashMap<>();
    f.put("name", in.get("name"));
    f.put("category_id", cat);
    putIf(f, "asset_tag", in.get("asset_tag")); // only a pending label's code gets here

    putIf(f, "model", in.get("model"));
    putIf(f, "part_number", in.get("part_number"));
    putIf(f, "serial_number", in.get("serial_number"));
    putIf(f, "status", in.get("status"));
    putIf(f, "item_condition", in.get("condition"));
    putIf(f, "types", in.get("types"));
    putIf(f, "slot", in.get("slot"));
    putIf(f, "hostname", in.get("hostname"));
    putIf(f, "primary_ip", in.get("primary_ip"));
    putIf(f, "unit", in.get("unit"));
    putIf(f, "description", in.get("description"));
    putIf(f, "quantity", in.get("quantity"));
    String mfr = in.getOrDefault("manufacturer", "");
    if (!mfr.isEmpty()) {
      ensureManufacturer(h, mfr, createMissing);
      f.put("manufacturer_id", mfr);
    }
    String loc = in.getOrDefault("location_code", "");
    if (!loc.isEmpty()) {
      f.put("location_id", locationId(h, loc));
    }
    String parent = in.getOrDefault("parent_tag", "");
    if (!parent.isEmpty()) {
      f.put("parent_id", parent);
    }
    List<String> tags = splitTags(in.get("tags"));
    ensureTags(h, tags, createMissing);
    Map<String, Object> custom = new LinkedHashMap<>();
    in.forEach(
        (k, v) -> {
          if (k.startsWith("custom.") && !v.isEmpty()) {
            custom.put(k.substring(7), v);
          }
        });
    Item it = items.createIn(h, actor, f, custom, tags);
    lastCreated = it;
    purchase(h, actor, it, in, Map.of(), createMissing);
    return true;
  }

  void apply(
      Handle h,
      Actor actor,
      Item cur,
      Map<String, String> diff,
      boolean createMissing,
      ItemService items) {
    Map<String, Object> fields = new LinkedHashMap<>();
    Map<String, Object> custom = new LinkedHashMap<>();
    for (var e : diff.entrySet()) {
      String k = e.getKey();
      String v = e.getValue();
      switch (k) {
        case "name",
            "model",
            "part_number",
            "serial_number",
            "slot",
            "hostname",
            "primary_ip",
            "unit",
            "description" ->
            fields.put(k, v.isEmpty() ? null : v);
        case "condition" -> fields.put("item_condition", v.isEmpty() ? null : v);
        case "types" -> fields.put("types", v); // FIXES F-02: "Label;Laser"
        case "category" -> {
          ensureCategory(h, actor, v, createMissing);
          fields.put("category_id", v);
        }
        case "manufacturer" -> {
          if (!v.isEmpty()) {
            ensureManufacturer(h, v, createMissing);
          }
          fields.put("manufacturer_id", v.isEmpty() ? null : v);
        }
        default -> {
          if (k.startsWith("custom.")) {
            custom.put(k.substring(7), v.isEmpty() ? null : v);
          }
        }
      }
    }
    Item it = cur;
    if (!fields.isEmpty() || !custom.isEmpty()) {
      it = items.update(actor, it.id(), it.version(), fields, custom);
    }
    if (diff.containsKey("location_code")
        && !diff.get("location_code").isEmpty()
        && !diff.containsKey("parent_tag")) {
      String loc = diff.get("location_code");
      UUID lid = locationId(h, loc);
      it = items.move(actor, List.of(it.id()), lid, null).get(0);
    }
    if (diff.containsKey("parent_tag")) {
      String p = diff.get("parent_tag");
      if (p.isEmpty()) {
        it = items.takeOut(actor, it.id(), null);
      } else {
        Item parent =
            ItemService.find(h, p)
                .orElseThrow(() -> new RowFailure("parent_tag", "No item " + p + "."));
        it = items.putInto(actor, parent.id(), List.of(it.id()), it.slot()).get(0);
      }
    }
    if (diff.containsKey("tags")) {
      List<String> want = splitTags(diff.get("tags"));
      ensureTags(h, want, createMissing);
      List<String> have = items.tags(it.id());
      List<String> add = want.stream().filter(t -> !have.contains(t)).toList();
      List<String> rm = have.stream().filter(t -> !want.contains(t)).toList();
      if (!add.isEmpty()) {
        items.addTags(actor, it.id(), add);
      }
      if (!rm.isEmpty()) {
        items.removeTags(actor, it.id(), rm);
      }
    }
    if (diff.containsKey("quantity") && !diff.get("quantity").isEmpty()) {
      BigDecimal want;
      try {
        want = new BigDecimal(diff.get("quantity").replace(',', '.'));
      } catch (NumberFormatException e) {
        throw new RowFailure("quantity", "Quantity: a number.");
      }
      BigDecimal have = it.quantity() == null ? BigDecimal.ZERO : it.quantity();
      if (want.compareTo(have) != 0) {
        it = StockService.move(h, actor, it.id(), want.subtract(have), "adjustment", "CSV import");
      }
    }
    if (diff.containsKey("status")) {
      Status target;
      try {
        target = Status.parse(diff.get("status"));
      } catch (RuntimeException e) {
        throw new RowFailure("status", "Unknown status " + diff.get("status") + ".");
      }
      Item fresh = items.get(it.id());
      new StatusService(db)
          .change(
              actor,
              new StatusService.Change(
                  fresh.id(), fresh.version(), target, Map.of(), false, "CSV import", null));
    }
    purchase(h, actor, items.get(it.id()), diff, Map.of(), createMissing);
  }

  /** Creates or updates the item's purchase line from the purchase columns present. */
  void purchase(
      Handle h,
      Actor actor,
      Item it,
      Map<String, String> in,
      Map<String, String> unused,
      boolean createMissing) {
    boolean any = false;
    for (String c : List.of("purchase_date", "vendor", "price", "currency", "warranty_months")) {
      any |= in.containsKey(c) && !in.get(c).isEmpty();
    }
    if (!any) {
      return;
    }
    LocalDate date = null;
    BigDecimal price = null;
    Integer months = null;
    try {
      date =
          in.getOrDefault("purchase_date", "").isEmpty()
              ? null
              : LocalDate.parse(in.get("purchase_date"));
    } catch (java.time.format.DateTimeParseException e) {
      throw new RowFailure("purchase_date", "Date: YYYY-MM-DD.");
    }
    try {
      price =
          in.getOrDefault("price", "").isEmpty()
              ? null
              : new BigDecimal(in.get("price").replace(',', '.'));
    } catch (NumberFormatException e) {
      throw new RowFailure("price", "Price: a number.");
    }
    try {
      months =
          in.getOrDefault("warranty_months", "").isEmpty()
              ? null
              : Integer.valueOf(in.get("warranty_months"));
    } catch (NumberFormatException e) {
      throw new RowFailure("warranty_months", "Warranty months: a whole number.");
    }
    String vendor = in.getOrDefault("vendor", "");
    if (!vendor.isEmpty()
        && !createMissing
        && h.createQuery("SELECT COUNT(*) FROM vendors WHERE name = :n AND deleted_at IS NULL")
                .bind("n", vendor)
                .mapTo(Integer.class)
                .one()
            == 0) {
      throw new RowFailure("vendor", "Unknown vendor " + vendor + " (use --create-missing).");
    }
    var line =
        h.createQuery(
                "SELECT l.id, p.id, p.order_date FROM purchase_lines l JOIN purchases p ON p.id = l.purchase_id"
                    + " WHERE l.item_id = :i AND l.deleted_at IS NULL AND p.deleted_at IS NULL ORDER BY p.order_date DESC LIMIT 1")
            .bind("i", it.id())
            .map(
                (rs, c) ->
                    new Object[] {
                      dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                      dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(rs.getBytes(2)),
                      rs.getDate(3)
                    })
            .findOne();
    if (line.isEmpty()) {
      new PurchaseService(db)
          .create(
              actor,
              new PurchaseService.PurchaseInput(
                  vendor.isEmpty() ? null : vendor,
                  null,
                  date,
                  null,
                  in.get("currency"),
                  null,
                  null,
                  "CSV import"),
              List.of(new PurchaseService.ExistingLine(it.id(), price, months, null)),
              List.of());
      return;
    }
    UUID lineId = (UUID) line.get()[0];
    UUID purchaseId = (UUID) line.get()[1];
    LocalDate base =
        date != null
            ? date
            : ((java.sql.Date) line.get()[2]) == null
                ? LocalDate.now()
                : ((java.sql.Date) line.get()[2]).toLocalDate();
    Map<String, Object> ch = new LinkedHashMap<>();
    if (price != null) {
      h.createUpdate(
              "UPDATE purchase_lines SET unit_price = :p, version = version + 1 WHERE id = :id")
          .bind("p", price)
          .bind("id", lineId)
          .execute();
      ch.put("unit_price", price.toPlainString());
    }
    if (in.containsKey("warranty_months") || date != null) {
      Integer m = months;
      if (m == null) {
        m =
            h.createQuery("SELECT warranty_months FROM purchase_lines WHERE id = :id")
                .bind("id", lineId)
                .mapTo(Integer.class)
                .findOne()
                .orElse(null);
      }
      h.createUpdate(
              "UPDATE purchase_lines SET warranty_months = :m, warranty_end = :e, version = version + 1 WHERE id = :id")
          .bind("m", m)
          .bind("e", m == null || m <= 0 ? null : base.plusMonths(m))
          .bind("id", lineId)
          .execute();
      ch.put("warranty_months", m);
    }
    if (date != null) {
      h.createUpdate("UPDATE purchases SET order_date = :d, version = version + 1 WHERE id = :id")
          .bind("d", date)
          .bind("id", purchaseId)
          .execute();
      ch.put("purchase_date", date.toString());
    }
    if (!vendor.isEmpty()) {
      UUID vid = PurchaseService.vendor(h, actor, vendor);
      h.createUpdate("UPDATE purchases SET vendor_id = :v, version = version + 1 WHERE id = :id")
          .bind("v", vid)
          .bind("id", purchaseId)
          .execute();
      ch.put("vendor", vendor);
    }
    if (in.containsKey("currency") && !in.get("currency").isEmpty()) {
      h.createUpdate("UPDATE purchases SET currency = :c, version = version + 1 WHERE id = :id")
          .bind("c", in.get("currency").toUpperCase(Locale.ROOT))
          .bind("id", purchaseId)
          .execute();
      ch.put("currency", in.get("currency"));
    }
    if (!ch.isEmpty()) {
      HistoryRecorder.record(h, actor, "item", it.id(), "update", ch);
    }
  }

  static void putIf(Map<String, Object> f, String k, String v) {
    if (v != null && !v.isEmpty()) {
      f.put(k, v);
    }
  }

  static List<String> splitTags(String s) {
    if (s == null || s.isBlank()) {
      return List.of();
    }
    LinkedHashSet<String> out = new LinkedHashSet<>();
    for (String t : s.split(";")) {
      if (!t.isBlank()) {
        out.add(t.trim().toLowerCase(Locale.ROOT));
      }
    }
    return List.copyOf(out);
  }

  void ensureCategory(Handle h, Actor actor, String name, boolean createMissing) {
    boolean exists =
        h.createQuery("SELECT COUNT(*) FROM categories WHERE name = :n AND deleted_at IS NULL")
                .bind("n", name)
                .mapTo(Integer.class)
                .one()
            > 0;
    if (exists) {
      return;
    }
    if (!createMissing) {
      throw new RowFailure("category", "Unknown category " + name + " (use --create-missing).");
    }
    new CategoryService(db)
        .create(
            actor, new Category(null, name, null, null, null, null, false, false, null, null, 0));
  }

  static void ensureManufacturer(Handle h, String name, boolean createMissing) {
    boolean exists =
        h.createQuery("SELECT COUNT(*) FROM manufacturers WHERE name = :n AND deleted_at IS NULL")
                .bind("n", name)
                .mapTo(Integer.class)
                .one()
            > 0;
    if (!exists && !createMissing) {
      throw new RowFailure(
          "manufacturer", "Unknown manufacturer " + name + " (use --create-missing).");
    }
  }

  static void ensureTags(Handle h, List<String> tags, boolean createMissing) {
    if (createMissing) {
      return;
    }
    for (String t : tags) {
      if (h.createQuery("SELECT COUNT(*) FROM tags WHERE name = :n")
              .bind("n", t)
              .mapTo(Integer.class)
              .one()
          == 0) {
        throw new RowFailure("tags", "Unknown tag " + t + " (use --create-missing).");
      }
    }
  }

  /** Custom field keys for the mapping combos. */
  public List<String> customKeys() {
    TreeSet<String> out = new TreeSet<>();
    for (CustomFieldDef d : new CategoryService(db).allFields()) {
      out.add("custom." + d.key());
    }
    return List.copyOf(out);
  }
}
