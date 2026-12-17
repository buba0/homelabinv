package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jdbi.v3.core.Handle;

/**
 * Audit results (FILTERS.md 7.1): one row per scan (found, unexpected = scanned but belongs
 * elsewhere, unknown, duplicate, unused label = a pending label's code) plus one per expected item
 * that wasn't scanned (missing; expected = what is in the place now, as AuditService counts it).
 */
public final class AuditFields {
  private AuditFields() {}

  private static final String RESULTS =
      "(SELECT CONCAT('s', HEX(sc.id)) AS row_key, sc.session_id, sc.item_id,"
          + " sc.raw_code AS code, CASE WHEN sc.result = 'unknown' AND EXISTS (SELECT 1"
          + " FROM tag_pool tp WHERE tp.asset_tag = sc.raw_code AND tp.state IN"
          + " ('pending', 'reserved')) THEN 'unused_label' WHEN sc.result = 'misplaced'"
          + " THEN 'unexpected' ELSE CAST(sc.result AS CHAR) END AS result, sc.scanned_at"
          + " FROM audit_scans sc"
          + " UNION ALL SELECT CONCAT('m', HEX(a.id), HEX(i.id)), a.id, i.id, i.asset_tag,"
          + " 'missing', NULL FROM audit_sessions a JOIN locations al ON al.id = a.location_id"
          + " JOIN locations il ON (il.id = al.id OR (a.include_children"
          + " AND il.path LIKE CONCAT(al.path, '%')))"
          + " JOIN items i ON i.location_id = il.id AND i.deleted_at IS NULL"
          + " AND i.archived = FALSE"
          + " WHERE a.status <> 'cancelled' AND NOT EXISTS (SELECT 1 FROM audit_scans s2"
          + " WHERE s2.session_id = a.id AND s2.item_id = i.id"
          + " AND s2.result IN ('found', 'misplaced'))) ar";

  public static final String FROM =
      RESULTS
          + " JOIN audit_sessions a ON a.id = ar.session_id"
          + " JOIN locations al ON al.id = a.location_id"
          + " LEFT JOIN items ai ON ai.id = ar.item_id"
          + " LEFT JOIN app_users u ON u.id = a.started_by";

  private static final List<Field> FIELDS = build();

  public static final ListScreen SCREEN =
      new ListScreen(
          "audits",
          null,
          "Audit results",
          "results",
          FROM,
          "TRUE",
          null,
          Set.of(),
          "ar.row_key",
          "-started",
          List.of("audit", "location", "result"),
          h -> FIELDS);

  /** Audits as choices: id → "LAB-RACKA · 2026-12-01 10:00 (finished)". */
  static List<Choice> audits(Handle h) {
    return h.createQuery(
            "SELECT BIN_TO_UUID(a.id) AS k, CONCAT(l.code, ' · ', DATE_FORMAT(a.started_at,"
                + " '%Y-%m-%d %H:%i'), ' (', a.status, ')') AS v FROM audit_sessions a"
                + " JOIN locations l ON l.id = a.location_id ORDER BY a.started_at DESC LIMIT 500")
        .map((rs, x) -> new Choice(rs.getString("k"), rs.getString("v")))
        .list();
  }

  private static List<Field> build() {
    List<Field> f = new ArrayList<>();
    f.add(
        Field.of("words", "words", Type.WORDS, "Text")
            .custom((c, ctx) -> ctx.wordsIn(c, List.of("ar.code", "ai.name", "al.code")))
            .filterOnly()
            .build());
    f.add(
        Field.of("audit", "audit", Type.CHOICE, "Audit")
            .expr("BIN_TO_UUID(a.id)")
            .sort("a.started_at")
            .choices(AuditFields::audits)
            .build());
    f.add(
        Field.of("location", "loc", Type.REF, "Location")
            .aliases("location")
            .ref(Ref.LOCATION)
            .expr("a.location_id")
            .sort("al.code")
            .build());
    f.add(
        Field.of("result", "result", Type.CHOICE, "Result")
            .expr("ar.result")
            .choices(
                List.of(
                    new Choice("found", "Found"),
                    new Choice("missing", "Missing"),
                    new Choice("unexpected", "Unexpected"),
                    new Choice("unused_label", "Unused label"),
                    new Choice("unknown", "Unknown code"),
                    new Choice("duplicate", "Scanned twice")))
            .build());
    f.add(
        Field.of("item", "item", Type.REF, "Item")
            .ref(Ref.ITEM)
            .expr("ar.item_id")
            .sort("COALESCE(ai.asset_tag, '')")
            .build());
    f.add(Field.of("code", "code", Type.TEXT, "Scanned code").expr("ar.code").build());
    f.add(
        Field.of("scanned", "scanned", Type.DATE, "Scanned")
            .group("Dates")
            .expr("ar.scanned_at")
            .build());
    f.add(
        Field.of("started", "started", Type.DATE, "Audit started")
            .group("Dates")
            .expr("a.started_at")
            .build());
    f.add(
        Field.of("status", "status", Type.CHOICE, "Audit status")
            .expr("CAST(a.status AS CHAR)")
            .choices(
                List.of(
                    new Choice("open", "Open"),
                    new Choice("finished", "Finished"),
                    new Choice("cancelled", "Cancelled")))
            .build());
    f.add(
        Field.of("user", "by", Type.REF, "Started by")
            .aliases("user")
            .ref(Ref.USER)
            .expr("a.started_by")
            .sort("COALESCE(u.username, '')")
            .build());
    return f;
  }
}
