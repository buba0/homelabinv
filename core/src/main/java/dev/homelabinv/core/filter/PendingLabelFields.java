package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jdbi.v3.core.Handle;

/**
 * Pending Labels fields (FILTERS.md 7.1, PENDING-LABELS 4.2): over {@code tag_pool} and its batch,
 * never item fields (pending labels are not items). The query is LabelPoolService's.
 */
public final class PendingLabelFields {
  private PendingLabelFields() {}

  public static final String FROM =
      "tag_pool p LEFT JOIN tag_batches b ON b.id = p.batch_id"
          + " LEFT JOIN locations l ON l.id = p.draft_location_id"
          + " LEFT JOIN items i ON i.id = p.claimed_item_id";

  /** Field keys that say which states to show; without them the list shows waiting labels. */
  public static final Set<String> STATE_KEYS = Set.of("state", "pending", "not_printed");

  private static final String DRAFT_CATEGORY =
      "(CASE WHEN JSON_UNQUOTE(JSON_EXTRACT(p.draft, '$.category_id')) REGEXP"
          + " '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$'"
          + " THEN UUID_TO_BIN(JSON_UNQUOTE(JSON_EXTRACT(p.draft, '$.category_id'))) END)";
  private static final Pattern NUMBER = Pattern.compile("^0*(\\d{1,9})$");

  private static final List<Field> FIELDS = build();

  public static final ListScreen SCREEN =
      new ListScreen(
          "pendingLabels",
          "pendingLabels",
          "Pending labels",
          "labels",
          FROM,
          "TRUE",
          "p.state = 'pending'",
          STATE_KEYS,
          "p.asset_tag",
          "asset_tag",
          List.of(
              "pending",
              "not_printed",
              "has_draft",
              "no_draft",
              "batch",
              "draft_location",
              "waiting_days"),
          h -> FIELDS);

  /** Batches as choices: id → "2026-12-12 10:30 · note (HL-000100 … HL-000149)". */
  static List<Choice> batches(Handle h) {
    return h.createQuery(
            "SELECT BIN_TO_UUID(id) AS k, CONCAT(DATE_FORMAT(created_at, '%Y-%m-%d %H:%i'),"
                + " IFNULL(CONCAT(' · ', note), ''), ' (', first_tag, ' … ', last_tag, ')') AS v"
                + " FROM tag_batches ORDER BY created_at DESC LIMIT 500")
        .map((rs, x) -> new Choice(rs.getString("k"), rs.getString("v")))
        .list();
  }

  /** Printers as choices: id → name. */
  static List<Choice> printers(Handle h) {
    return h.createQuery(
            "SELECT BIN_TO_UUID(id) AS k, name AS v FROM printers WHERE deleted_at IS NULL"
                + " ORDER BY name")
        .map((rs, x) -> new Choice(rs.getString("k"), rs.getString("v")))
        .list();
  }

  private static List<Field> build() {
    List<Field> f = new ArrayList<>();
    f.add(
        Field.of("words", "words", Type.WORDS, "Text")
            .custom(PendingLabelFields::words)
            .filterOnly()
            .build());
    f.add(
        Field.of("asset_tag", "code", Type.TEXT, "Code")
            .aliases("tag", "label")
            .expr("p.asset_tag")
            .build());
    f.add(
        Field.of("state", "state", Type.CHOICE, "State")
            .expr("p.state")
            .sort("FIELD(p.state, 'reserved', 'pending', 'filled', 'voided', 'retired')")
            .choices(
                List.of(
                    new Choice("pending", "Waiting to be filled"),
                    new Choice("reserved", "Not printed"),
                    new Choice("filled", "Filled"),
                    new Choice("voided", "Voided"),
                    new Choice("retired", "Retired")))
            .build());
    f.add(
        Field.of("pending", "pending", Type.YESNO, "Waiting to be filled")
            .expr("p.state = 'pending'")
            .filterOnly()
            .build());
    f.add(
        Field.of("not_printed", "notprinted", Type.YESNO, "Not printed")
            .expr("p.state = 'reserved'")
            .filterOnly()
            .build());
    f.add(
        Field.of("batch", "batch", Type.CHOICE, "Batch")
            .group("Printing")
            .expr("BIN_TO_UUID(p.batch_id)")
            .sort("b.created_at")
            .choices(PendingLabelFields::batches)
            .build());
    f.add(
        Field.of("printed", "printed", Type.DATE, "Printed")
            .group("Printing")
            .expr("p.printed_at")
            .build());
    f.add(
        Field.of("last_printed", "lastprinted", Type.DATE, "Last printed")
            .group("Printing")
            .expr("p.last_printed_at")
            .build());
    f.add(
        Field.of("template", "template", Type.REF, "Template")
            .group("Printing")
            .ref(Ref.TEMPLATE)
            .expr("p.template_id")
            .sort("(SELECT lt.name FROM label_templates lt WHERE lt.id = p.template_id)")
            .build());
    f.add(
        Field.of("printer", "printer", Type.CHOICE, "Printer")
            .group("Printing")
            .expr("BIN_TO_UUID(p.printer_id)")
            .sort("(SELECT pr.name FROM printers pr WHERE pr.id = p.printer_id)")
            .choices(PendingLabelFields::printers)
            .build());
    f.add(
        Field.of("print_count", "prints", Type.COUNT, "Print count")
            .group("Printing")
            .expr("p.print_count")
            .build());
    f.add(
        Field.of("waiting_days", "waiting", Type.NUMBER, "Waiting (days)")
            .aliases("days")
            .expr("TIMESTAMPDIFF(DAY, p.printed_at, UTC_TIMESTAMP(6))")
            .build());
    f.add(
        Field.of("has_draft", "hasdraft", Type.EXISTS, "Has draft")
            .group("Draft")
            .expr("(p.draft IS NOT NULL AND JSON_LENGTH(p.draft) > 0)")
            .build());
    f.add(
        Field.of("no_draft", "nodraft", Type.YESNO, "No draft")
            .group("Draft")
            .expr("(p.draft IS NULL OR JSON_LENGTH(p.draft) = 0)")
            .filterOnly()
            .build());
    f.add(
        Field.of("draft_category", "cat", Type.REF, "Draft category")
            .aliases("category")
            .group("Draft")
            .ref(Ref.CATEGORY)
            .expr(DRAFT_CATEGORY)
            .sort("(SELECT dc.name FROM categories dc WHERE dc.id = " + DRAFT_CATEGORY + ")")
            .build());
    f.add(
        Field.of("draft_location", "loc", Type.REF, "Draft location")
            .aliases("location", "at")
            .group("Draft")
            .ref(Ref.LOCATION)
            .expr("p.draft_location_id")
            .sort("COALESCE(l.code, '')")
            .build());
    f.add(
        Field.of("draft_text", "draft", Type.TEXT, "Draft text")
            .group("Draft")
            .custom((c, ctx) -> ctx.jsonText(c, "p.draft"))
            .filterOnly()
            .build());
    f.add(
        Field.of("created", "created", Type.DATE, "Created")
            .group("Dates")
            .expr("p.created_at")
            .build());
    return f;
  }

  /** Plain words: a code, just its number ("612"), or words in the draft's values (4.2). */
  private static String words(FilterNode.Cond c, FilterCompiler.Ctx ctx) {
    List<String> parts = new ArrayList<>();
    for (String w : FilterCompiler.strings(c.value())) {
      if (w.length() > FilterCompiler.MAX_TEXT) {
        throw new FilterException(
            "A word can be at most " + FilterCompiler.MAX_TEXT + " characters.");
      }
      Matcher n = NUMBER.matcher(w);
      if (n.matches()) {
        parts.add("p.asset_tag LIKE " + ctx.p("%-%" + n.group(1)));
        continue;
      }
      String like = "%" + FilterCompiler.escape(w) + "%";
      parts.add(
          "(p.asset_tag LIKE "
              + ctx.p(like)
              + " OR JSON_SEARCH(p.draft, 'one', "
              + ctx.p(like)
              + ") IS NOT NULL)");
    }
    return parts.isEmpty() ? "TRUE" : "(" + String.join(" AND ", parts) + ")";
  }
}
