package dev.homelabinv.core.filter;

import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import dev.homelabinv.core.i18n.Labels;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.jdbi.v3.core.Handle;

/**
 * The Items field registry (FILTERS.md 3, 8.2): one list for filters, columns, sorting, the text
 * syntax and the CLI. The short names keep every key the old filter syntax had ({@code status},
 * {@code cond}, {@code cat}, {@code loc}, {@code type}, {@code tag}, {@code linked}, {@code link},
 * {@code separated}, {@code asset}, {@code mfr}, {@code parent}, {@code warranty}, {@code bought},
 * {@code price}, {@code code-history}, {@code label}, {@code archived}), so saved views and typed
 * filters keep working. Custom fields are added at runtime ({@link #withCustom}).
 *
 * <p>Every {@code expr} is fixed SQL text written here; user values only ever reach SQL as bind
 * parameters (FilterCompiler).
 */
public final class ItemFields {
  private ItemFields() {}

  /** The list screen's FROM clause the expressions are written against. */
  public static final String FROM =
      " FROM items i"
          + " LEFT JOIN categories c ON c.id = i.category_id"
          + " LEFT JOIN locations l ON l.id = i.location_id"
          + " LEFT JOIN manufacturers m ON m.id = i.manufacturer_id"
          + " LEFT JOIN items pi ON pi.id = i.parent_id";

  private static final String WARRANTY_END =
      "(SELECT MAX(pl.warranty_end) FROM purchase_lines pl WHERE pl.item_id = i.id"
          + " AND pl.deleted_at IS NULL)";
  private static final String BOUGHT =
      "(SELECT MIN(COALESCE(pu.order_date, pu.received_date)) FROM purchase_lines pl"
          + " JOIN purchases pu ON pu.id = pl.purchase_id WHERE pl.item_id = i.id"
          + " AND pl.deleted_at IS NULL AND pu.deleted_at IS NULL)";
  private static final String PRICE =
      "(SELECT MAX(pl.unit_price) FROM purchase_lines pl WHERE pl.item_id = i.id"
          + " AND pl.deleted_at IS NULL)";
  private static final String OPEN_LOAN =
      "(SELECT lo.%s FROM loans lo WHERE lo.item_id = i.id AND lo.returned_on IS NULL"
          + " AND lo.deleted_at IS NULL ORDER BY lo.loaned_on DESC LIMIT 1)";
  private static final String LAST_SEEN =
      "GREATEST(COALESCE((SELECT MAX(s.scanned_at) FROM audit_scans s WHERE s.item_id = i.id),"
          + " '1000-01-01'), COALESCE((SELECT MAX(he.occurred_at) FROM history_events he"
          + " WHERE he.entity_type = 'item' AND he.entity_id = i.id AND he.action = 'scan'),"
          + " '1000-01-01'))";
  private static final String NOTES =
      "FROM notes nt WHERE nt.item_id = i.id AND nt.deleted_at IS NULL";
  private static final String LINKS =
      "FROM item_links lk WHERE lk.deleted_at IS NULL AND (lk.a_item_id = i.id OR lk.b_item_id = i.id)";
  private static final String CONDITION =
      dev.homelabinv.core.repo.ConditionDao.effective("i.condition_id", "i.item_condition");

  /** The built-in fields, in field-list order. */
  public static List<Field> builtIn() {
    return BUILT_IN;
  }

  /** Built-in fields plus one per custom field definition (3.7). */
  public static FieldRegistry registry(Handle h) {
    return new FieldRegistry("items", withCustom(h));
  }

  /** The registry without database access (built-in fields only: parser tests, `filter fields`). */
  public static FieldRegistry builtInRegistry() {
    return new FieldRegistry("items", BUILT_IN);
  }

  static List<Field> withCustom(Handle h) {
    List<Field> out = new ArrayList<>(BUILT_IN);
    // same key and type in several categories shows once (3.7)
    Map<String, Field> byKey = new LinkedHashMap<>();
    List<Map<String, Object>> defs =
        h.createQuery(
                "SELECT d.field_key, d.label, d.type, d.unit, c.name AS cat FROM custom_field_defs d"
                    + " LEFT JOIN categories c ON c.id = d.category_id WHERE d.deleted_at IS NULL"
                    + " ORDER BY d.label")
            .mapToMap()
            .list();
    Map<String, String> typeOfKey = new LinkedHashMap<>();
    for (Map<String, Object> d : defs) {
      String k = (String) d.get("field_key");
      String t = String.valueOf(d.get("type"));
      String prev = typeOfKey.putIfAbsent(k, t);
      if (prev != null && !prev.equals(t)) {
        typeOfKey.put(k, "mixed");
      }
    }
    for (Map<String, Object> d : defs) {
      String k = (String) d.get("field_key");
      if (byKey.containsKey(k) || !k.matches("[A-Za-z0-9_]{1,64}")) {
        continue;
      }
      String t = typeOfKey.get(k);
      String label = (String) d.get("label");
      if (d.get("unit") != null) {
        label += " (" + d.get("unit") + ")";
      }
      byKey.put(k, customField(k, label, t));
    }
    out.addAll(byKey.values());
    return out;
  }

  /** A custom field (stored in items.custom JSON by key) as a filter field. */
  static Field customField(String fieldKey, String label, String type) {
    String path = "'$.\"" + fieldKey + "\"'"; // fieldKey is [A-Za-z0-9_] only: safe as SQL text
    String raw = "JSON_EXTRACT(i.custom, " + path + ")";
    String text = "JSON_UNQUOTE(" + raw + ")";
    Type t =
        switch (type) {
          case "int", "decimal", "bytes" -> Type.NUMBER;
          case "date" -> Type.DATE;
          case "bool" -> Type.YESNO;
          case "multi_select" -> Type.TAGS;
          case "select" -> Type.CHOICE;
          default -> Type.TEXT;
        };
    String expr =
        switch (t) {
          case NUMBER ->
              "(CASE WHEN JSON_TYPE("
                  + raw
                  + ") IN ('INTEGER','DECIMAL','DOUBLE','UNSIGNED INTEGER')"
                  + " THEN CAST("
                  + raw
                  + " AS DECIMAL(30,3)) END)";
          case DATE -> "CAST(NULLIF(" + text + ", '') AS DATE)";
          case YESNO -> "(" + raw + " = TRUE OR " + text + " IN ('true','yes','1'))";
          default -> text;
        };
    Field.Builder b =
        Field.of("cf:" + fieldKey, "cf." + fieldKey, t, label).group("Custom fields").expr(expr);
    if (t == Type.CHOICE || t == Type.TAGS) {
      b.choices(
          h ->
              h
                  .createQuery(
                      "SELECT DISTINCT "
                          + text
                          + " AS v FROM items i WHERE "
                          + raw
                          + " IS NOT NULL AND JSON_TYPE("
                          + raw
                          + ") = 'STRING' ORDER BY v LIMIT 500")
                  .mapTo(String.class)
                  .list()
                  .stream()
                  .map(v -> new Choice(v, v))
                  .toList());
    }
    if (t == Type.TAGS) {
      b.custom((c, ctx) -> ctx.jsonArrayMembership(raw, c));
    }
    return b.build();
  }

  private static List<Field> build() {
    List<Field> f = new ArrayList<>();
    // ---- 3.2 Basics
    f.add(Field.of("words", "words", Type.WORDS, "Text").filterOnly().build());
    f.add(
        Field.of("asset_tag", "code", Type.TEXT, "Tag code")
            .aliases("asset", "tag_code")
            .expr("i.asset_tag")
            .build());
    f.add(Field.of("name", "name", Type.TEXT, "Name").expr("i.name").build());
    f.add(
        Field.of("category", "cat", Type.REF, "Category")
            .aliases("category")
            .ref(Ref.CATEGORY)
            .expr("i.category_id")
            .sort("COALESCE(c.name, '')")
            .build());
    f.add(
        Field.of("category_type", "type", Type.CHOICE, "Category type")
            .custom(
                (c, ctx) ->
                    ctx.membership(
                        c,
                        "EXISTS (SELECT 1 FROM item_types ity JOIN category_types cty"
                            + " ON cty.id = ity.type_id AND cty.category_id = i.category_id"
                            + " WHERE ity.item_id = i.id AND LOWER(cty.name) IN (%s))",
                        true))
            .choices(
                h ->
                    h
                        .createQuery("SELECT DISTINCT name FROM category_types ORDER BY name")
                        .mapTo(String.class)
                        .list()
                        .stream()
                        .map(n -> new Choice(n.toLowerCase(Locale.ROOT), n))
                        .toList())
            .filterOnly()
            .build());
    f.add(
        Field.of("manufacturer", "mfr", Type.TEXT, "Manufacturer")
            .aliases("manufacturer")
            .expr("m.name")
            .sort("COALESCE(m.name, '')")
            .build());
    f.add(
        Field.of("model", "model", Type.TEXT, "Model")
            .expr("i.model")
            .sort("COALESCE(i.model, '')")
            .build());
    f.add(Field.of("part_number", "part", Type.TEXT, "Part number").expr("i.part_number").build());
    f.add(
        Field.of("serial_number", "serial", Type.TEXT, "Serial number")
            .aliases("sn")
            .expr("i.serial_number")
            .sort("COALESCE(i.serial_number, '')")
            .build());
    f.add(
        Field.of("hostname", "host", Type.TEXT, "Hostname")
            .aliases("hostname")
            .expr("i.hostname")
            .sort("COALESCE(i.hostname, '')")
            .build());
    f.add(Field.of("primary_ip", "ip", Type.TEXT, "IP address").expr("i.primary_ip").build());
    f.add(
        Field.of("description", "desc", Type.TEXT, "Description")
            .aliases("description")
            .expr("i.description")
            .build());
    f.add(
        Field.of("quantity", "qty", Type.NUMBER, "Quantity")
            .aliases("quantity", "stock")
            .expr("i.quantity")
            .build());
    f.add(
        Field.of("low_stock", "low", Type.YESNO, "Low stock")
            .expr("(i.min_quantity IS NOT NULL AND i.quantity <= i.min_quantity)")
            .filterOnly()
            .build());
    f.add(
        Field.of("item_kind", "kind", Type.CHOICE, "Item kind")
            .expr("IF(i.is_consumable, 'stock', 'single')")
            .choices(
                List.of(new Choice("single", "Single item"), new Choice("stock", "Stock item")))
            .build());
    f.add(
        // archived:yes shows archived items too (as before); archived:no hides them (3.2)
        Field.of("archived", "archived", Type.YESNO, "Show archived")
            .custom((c, ctx) -> c.cmp() == Cmp.YES ? "TRUE" : "i.archived = FALSE")
            .filterOnly()
            .build());
    f.add(
        Field.of("tags", "tag", Type.TAGS, "Tags")
            .aliases("tags")
            .custom(
                (c, ctx) ->
                    ctx.tagMembership(
                        c,
                        "EXISTS (SELECT 1 FROM item_tags it JOIN tags t ON t.id = it.tag_id"
                            + " WHERE it.item_id = i.id%s)",
                        "t.name"))
            .choices(
                h ->
                    h
                        .createQuery("SELECT name FROM tags ORDER BY name")
                        .mapTo(String.class)
                        .list()
                        .stream()
                        .map(n -> new Choice(n, n))
                        .toList())
            .filterOnly()
            .build());
    // ---- 3.3 Place
    f.add(
        Field.of("location", "loc", Type.REF, "Location")
            .aliases("location")
            .group("Place")
            .ref(Ref.LOCATION)
            .expr("i.location_id")
            .sort("COALESCE(l.code, '')")
            .build());
    f.add(
        Field.of("location_type", "loctype", Type.CHOICE, "Location type")
            .group("Place")
            .expr("CAST(l.type AS CHAR)")
            .choices(
                Arrays.stream(dev.homelabinv.core.domain.LocationType.values())
                    .map(t -> new Choice(t.db(), Labels.of(t)))
                    .toList())
            .build());
    f.add(
        Field.of("site", "site", Type.REF, "Site")
            .group("Place")
            .ref(Ref.LOCATION)
            .custom((c, ctx) -> ctx.siteCondition(c))
            .filterOnly()
            .build());
    f.add(
        Field.of("rack_u", "u", Type.NUMBER, "Rack U")
            .group("Place")
            .expr("i.rack_u_start")
            .build());
    f.add(
        Field.of("rack_face", "face", Type.CHOICE, "Rack face")
            .group("Place")
            .expr("CAST(i.rack_face AS CHAR)")
            .choices(
                List.of(
                    new Choice("front", "Front"),
                    new Choice("rear", "Rear"),
                    new Choice("both", "Both")))
            .build());
    f.add(
        Field.of("rack_height", "height", Type.NUMBER, "Rack height (U)")
            .group("Place")
            .expr("i.rack_u_height")
            .build());
    f.add(
        Field.of("parent", "parent", Type.REF, "Parent item")
            .group("Place")
            .ref(Ref.ITEM)
            .expr("i.parent_id")
            .sort("COALESCE(pi.asset_tag, '')")
            .build());
    f.add(
        Field.of("children", "children", Type.COUNT, "Number of children")
            .group("Place")
            .expr(
                "(SELECT COUNT(*) FROM items ch WHERE ch.parent_id = i.id AND ch.deleted_at IS NULL)")
            .build());
    // ---- 3.4 Status and use
    f.add(
        Field.of("status", "status", Type.CHOICE, "Status")
            .group("Status")
            .expr("CAST(i.status AS CHAR)")
            .sort("CAST(i.status AS CHAR)")
            .choices(
                Arrays.stream(Status.values()).map(s -> new Choice(s.db(), Labels.of(s))).toList())
            .build());
    f.add(
        Field.of("condition", "cond", Type.CHOICE, "Condition")
            .aliases("condition")
            .group("Status")
            .expr(CONDITION)
            .custom((c, ctx) -> ctx.conditionCondition(c, CONDITION))
            .choices(
                h ->
                    h.attach(dev.homelabinv.core.repo.ConditionDao.class).list().stream()
                        .map(d -> new Choice(d.code(), d.label()))
                        .toList())
            .build());
    f.add(
        Field.of("checked_out", "out", Type.YESNO, "Checked out")
            .group("Status")
            .expr(
                "EXISTS (SELECT 1 FROM loans lo WHERE lo.item_id = i.id AND lo.returned_on IS NULL"
                    + " AND lo.deleted_at IS NULL)")
            .filterOnly()
            .build());
    f.add(
        Field.of("borrower", "borrower", Type.TEXT, "Checked out to")
            .group("Status")
            .expr(String.format(Locale.ROOT, OPEN_LOAN, "borrower_name"))
            .build());
    f.add(
        Field.of("loaned_on", "outsince", Type.DATE, "Checked out since")
            .group("Status")
            .expr(String.format(Locale.ROOT, OPEN_LOAN, "loaned_on"))
            .build());
    f.add(
        Field.of("due_on", "due", Type.DATE, "Due back")
            .group("Status")
            .future()
            .expr(String.format(Locale.ROOT, OPEN_LOAN, "due_on"))
            .build());
    f.add(
        Field.of("created_by", "createdby", Type.REF, "Created by")
            .group("Status")
            .ref(Ref.USER)
            .expr("i.created_by")
            .build());
    f.add(
        Field.of("updated_by", "changedby", Type.REF, "Last changed by")
            .group("Status")
            .ref(Ref.USER)
            .expr("i.updated_by")
            .build());
    // ---- 3.5 Dates, money, power
    f.add(
        Field.of("purchase_date", "bought", Type.DATE, "Purchase date")
            .group("Dates")
            .expr(BOUGHT)
            .build());
    f.add(
        Field.of("created_at", "added", Type.DATE, "Created")
            .aliases("created")
            .group("Dates")
            .expr("i.created_at")
            .build());
    f.add(
        Field.of("updated_at", "changed", Type.DATE, "Last changed")
            .group("Dates")
            .expr("i.updated_at")
            .build());
    f.add(
        Field.of("last_seen", "seen", Type.DATE, "Last seen")
            .group("Dates")
            .expr("NULLIF(" + LAST_SEEN + ", '1000-01-01')")
            .build());
    f.add(
        Field.of("warranty_end", "warranty", Type.DATE, "Warranty end")
            .group("Dates")
            .future()
            .expr(WARRANTY_END)
            .build());
    f.add(
        Field.of("next_maintenance", "maint", Type.DATE, "Next maintenance")
            .group("Dates")
            .future()
            .expr(
                "(SELECT MIN(mp.next_due) FROM maintenance_plans mp WHERE mp.active"
                    + " AND (mp.item_id = i.id OR (mp.item_id IS NULL AND mp.category_id = i.category_id)))")
            .build());
    f.add(
        Field.of("price", "price", Type.MONEY, "Purchase price")
            .group("Money")
            .expr(PRICE)
            .build());
    f.add(
        Field.of("supplier", "supplier", Type.TEXT, "Supplier")
            .aliases("shop", "vendor")
            .group("Money")
            .expr(
                "(SELECT MIN(v.name) FROM purchase_lines pl JOIN purchases pu ON pu.id = pl.purchase_id"
                    + " JOIN vendors v ON v.id = pu.vendor_id WHERE pl.item_id = i.id)")
            .build());
    f.add(
        Field.of("order_number", "order", Type.TEXT, "Order number")
            .group("Money")
            .expr(
                "(SELECT MIN(pu.order_number) FROM purchase_lines pl JOIN purchases pu"
                    + " ON pu.id = pl.purchase_id WHERE pl.item_id = i.id)")
            .build());
    f.add(
        Field.of("power_draw_w", "power", Type.NUMBER, "Power draw (W)")
            .group("Money")
            .expr("i.power_draw_w")
            .build());
    // ---- 3.6 Labels, links, notes, files
    f.add(
        Field.of("label_state", "label", Type.CHOICE, "Label state")
            .group("Labels")
            .expr("CAST(i.label_state AS CHAR)")
            .custom((c, ctx) -> ctx.labelCondition(c))
            .choices(
                List.of(
                    new Choice("none", Labels.of("label_state", "none")),
                    new Choice("printed", Labels.of("label_state", "printed")),
                    new Choice("outdated", Labels.of("label_state", "outdated")),
                    new Choice("needed", "Needs a label")))
            .build());
    f.add(
        Field.of("label_printed_at", "labelprinted", Type.DATE, "Label printed on")
            .group("Labels")
            .expr("i.label_printed_at")
            .build());
    f.add(
        Field.of("label_template", "labeltpl", Type.REF, "Label template")
            .group("Labels")
            .ref(Ref.TEMPLATE)
            .expr("i.label_template_id")
            .build());
    f.add(
        Field.of("had_code", "code-history", Type.TEXT, "Had code")
            .aliases("hadcode")
            .group("Labels")
            .custom((c, ctx) -> ctx.hadCode(c))
            .filterOnly()
            .build());
    f.add(
        Field.of("code_changed", "codechanged", Type.DATE, "Code changed")
            .group("Labels")
            .expr(
                "(SELECT MAX(r.created_at) FROM tag_reassignments r WHERE r.to_item_id = i.id OR r.from_item_id = i.id)")
            .build());
    f.add(
        Field.of("links", "links", Type.COUNT, "Number of links")
            .group("Links")
            .expr("(SELECT COUNT(*) " + LINKS + ")")
            .build());
    f.add(
        Field.of("linked", "linked", Type.REF, "Linked to")
            .group("Links")
            .ref(Ref.ITEM)
            .custom((c, ctx) -> ctx.linkedTo(c, LINKS))
            .filterOnly()
            .build());
    f.add(
        Field.of("link_type", "link", Type.CHOICE, "Link type")
            .aliases("linktype")
            .group("Links")
            .custom(
                (c, ctx) ->
                    ctx.membership(
                        c,
                        "EXISTS (SELECT 1 FROM item_links lk JOIN link_types lt ON lt.id = lk.type_id"
                            + " WHERE lk.deleted_at IS NULL AND (lk.a_item_id = i.id OR lk.b_item_id = i.id)"
                            + " AND lt.code IN (%s))",
                        true))
            .choices(
                h ->
                    h.createQuery("SELECT code, name_forward FROM link_types ORDER BY name_forward")
                        .map((rs, x) -> new Choice(rs.getString(1), rs.getString(2)))
                        .list())
            .filterOnly()
            .build());
    f.add(
        Field.of("separated", "separated", Type.YESNO, "Separated from its pair")
            .group("Links")
            .expr(
                "EXISTS (SELECT 1 FROM item_links lk JOIN link_types lt ON lt.id = lk.type_id"
                    + " JOIN items o ON o.id = IF(lk.a_item_id = i.id, lk.b_item_id, lk.a_item_id)"
                    + " WHERE lk.deleted_at IS NULL AND (lk.a_item_id = i.id OR lk.b_item_id = i.id)"
                    + " AND lt.move_together IN ('ask_on','always') AND o.deleted_at IS NULL"
                    + " AND i.status <> 'deployed' AND o.status <> 'deployed'"
                    + " AND i.location_id IS NOT NULL AND o.location_id IS NOT NULL"
                    + " AND i.location_id <> o.location_id)")
            .filterOnly()
            .build());
    f.add(
        Field.of("missing_partner", "partnermissing", Type.EXISTS, "Missing link partner")
            .group("Links")
            .expr(
                "EXISTS (SELECT 1 FROM item_links lk JOIN items o"
                    + " ON o.id = IF(lk.a_item_id = i.id, lk.b_item_id, lk.a_item_id)"
                    + " WHERE lk.deleted_at IS NULL AND (lk.a_item_id = i.id OR lk.b_item_id = i.id)"
                    + " AND (o.archived OR o.status = 'lost' OR o.deleted_at IS NOT NULL))")
            .build());
    f.add(
        Field.of("notes", "notes", Type.TEXT, "Notes")
            .aliases("note")
            .group("Notes")
            .custom(
                (c, ctx) -> ctx.existsText(c, "EXISTS (SELECT 1 " + NOTES + " AND %s)", "nt.body"))
            .filterOnly()
            .build());
    f.add(
        Field.of("notes_count", "notecount", Type.COUNT, "Number of notes")
            .group("Notes")
            .expr("(SELECT COUNT(*) " + NOTES + ")")
            .build());
    f.add(
        Field.of("last_note", "lastnote", Type.DATE, "Last note")
            .group("Notes")
            .expr("(SELECT MAX(nt.created_at) " + NOTES + ")")
            .build());
    f.add(
        Field.of("attachment_name", "file", Type.TEXT, "Attachment name")
            .group("Notes")
            .custom(
                (c, ctx) ->
                    ctx.existsText(
                        c,
                        "EXISTS (SELECT 1 FROM attachments a WHERE a.owner_type = 'item'"
                            + " AND a.owner_id = i.id AND a.deleted_at IS NULL AND %s)",
                        "a.filename"))
            .filterOnly()
            .build());
    // has:/no: (6.1) — the names the old has: filter knew, plus label, links and files
    for (String[] h : HAS) {
      f.add(Field.of("has_" + h[0], h[0], Type.EXISTS, h[1]).group("Has").expr(h[2]).build());
    }
    // ---- 3.8 History
    f.add(
        Field.of("moved", "moved", Type.DATE, "Last moved")
            .group("History")
            .expr(
                "(SELECT MAX(he.occurred_at) FROM history_events he WHERE he.entity_type = 'item'"
                    + " AND he.entity_id = i.id AND he.action = 'move')")
            .build());
    f.add(
        Field.of("status_changed", "statuschanged", Type.DATE, "Status changed")
            .group("History")
            .expr(
                "(SELECT MAX(he.occurred_at) FROM history_events he WHERE he.entity_type = 'item'"
                    + " AND he.entity_id = i.id AND he.action = 'status_change')")
            .build());
    f.add(
        Field.of("changed_by", "by", Type.REF, "Changed by")
            .group("History")
            .ref(Ref.USER)
            .custom(
                (c, ctx) ->
                    ctx.refMembership(
                        c,
                        "EXISTS (SELECT 1 FROM history_events he WHERE he.entity_type = 'item'"
                            + " AND he.entity_id = i.id AND he.actor_id IN (%s))"))
            .filterOnly()
            .build());
    // ---- 3.9 Computed
    f.add(
        Field.of("age_days", "age", Type.NUMBER, "Age (days)")
            .group("Computed")
            .expr("DATEDIFF(CURRENT_DATE, " + BOUGHT + ")")
            .build());
    f.add(
        Field.of("warranty_days", "warrantydays", Type.NUMBER, "Days until warranty end")
            .group("Computed")
            .expr("DATEDIFF(" + WARRANTY_END + ", CURRENT_DATE)")
            .build());
    f.add(
        Field.of("overdue_days", "overdue", Type.NUMBER, "Days overdue")
            .group("Computed")
            .expr(
                "GREATEST(DATEDIFF(CURRENT_DATE, "
                    + String.format(Locale.ROOT, OPEN_LOAN, "due_on")
                    + "), 0)")
            .build());
    f.add(
        Field.of("seen_days", "seendays", Type.NUMBER, "Days since last seen")
            .group("Computed")
            .expr("DATEDIFF(CURRENT_DATE, NULLIF(" + LAST_SEEN + ", '1000-01-01'))")
            .build());
    f.add(
        Field.of("total_value", "value", Type.MONEY, "Total value")
            .group("Computed")
            .expr("(" + PRICE + " * i.quantity)")
            .build());
    return List.copyOf(f);
  }

  private static final String[][] HAS = {
    {"photo", "Has a photo", "i.photo_id IS NOT NULL"},
    {
      "photos",
      "Has photos or files",
      "EXISTS (SELECT 1 FROM attachments a WHERE a.owner_type = 'item' AND a.owner_id = i.id AND a.deleted_at IS NULL)"
    },
    {"serial", "Has a serial number", "(i.serial_number IS NOT NULL AND i.serial_number <> '')"},
    {"location", "Has a location", "i.location_id IS NOT NULL"},
    {"parent", "Is inside another item", "i.parent_id IS NOT NULL"},
    {"hostname", "Has a hostname", "(i.hostname IS NOT NULL AND i.hostname <> '')"},
    {"ip", "Has an IP address", "(i.primary_ip IS NOT NULL AND i.primary_ip <> '')"},
    {"tags", "Has tags", "EXISTS (SELECT 1 FROM item_tags it WHERE it.item_id = i.id)"},
    {
      "purchase",
      "Has a purchase",
      "EXISTS (SELECT 1 FROM purchase_lines pl WHERE pl.item_id = i.id)"
    },
    {
      "warranty",
      "Has a warranty",
      "EXISTS (SELECT 1 FROM purchase_lines pl WHERE pl.item_id = i.id AND pl.warranty_end IS NOT NULL)"
    },
    {
      "invoice",
      "Has an invoice",
      "EXISTS (SELECT 1 FROM purchase_lines pl JOIN purchases pu ON pu.id = pl.purchase_id WHERE pl.item_id = i.id AND pu.invoice_attachment_id IS NOT NULL)"
    },
    {"notes", "Has notes", "EXISTS (SELECT 1 " + NOTES + ")"},
    {
      "children",
      "Has children",
      "EXISTS (SELECT 1 FROM items ch WHERE ch.parent_id = i.id AND ch.deleted_at IS NULL)"
    },
    {"rack", "Is in a rack", "i.rack_u_start IS NOT NULL"},
    {"label", "Has a printed label", "i.label_state = 'printed'"},
    {"links", "Has links", "EXISTS (SELECT 1 " + LINKS + ")"},
  };

  /** The field for a {@code has:}/{@code no:} name, if there is one. */
  public static Optional<String> hasField(String name) {
    String n = name.toLowerCase(Locale.ROOT);
    if (n.equals("note")) {
      n = "notes";
    } else if (n.equals("tag")) {
      n = "tags";
    } else if (n.equals("link")) {
      n = "links";
    } else if (n.equals("files") || n.equals("attachments")) {
      n = "photos";
    }
    for (String[] h : HAS) {
      if (h[0].equals(n)) {
        return Optional.of("has_" + h[0]);
      }
    }
    return Optional.empty();
  }

  // last: build() reads HAS and the other constants above
  private static final List<Field> BUILT_IN = build();
}
