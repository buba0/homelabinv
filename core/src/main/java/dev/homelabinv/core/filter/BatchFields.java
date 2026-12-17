package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Batches tab fields (FILTERS.md 7.1, PENDING-LABELS 3.5): date, creator, prefix, counts. */
public final class BatchFields {
  private BatchFields() {}

  public static final String FROM =
      "tag_batches b LEFT JOIN app_users u ON u.id = b.created_by"
          + " LEFT JOIN printers pr ON pr.id = b.printer_id"
          + " LEFT JOIN label_templates lt ON lt.id = b.template_id";

  private static String count(String states) {
    return "(SELECT COUNT(*) FROM tag_pool tp WHERE tp.batch_id = b.id AND tp.state IN ("
        + states
        + "))";
  }

  private static final List<Field> FIELDS = build();

  public static final ListScreen SCREEN =
      new ListScreen(
          "batches",
          "pendingLabels",
          "Label batches",
          "batches",
          FROM,
          "TRUE",
          null,
          Set.of(),
          "b.id",
          "-created",
          List.of("created", "creator", "not_printed", "cancelled"),
          h -> FIELDS);

  private static List<Field> build() {
    List<Field> f = new ArrayList<>();
    f.add(
        Field.of("words", "words", Type.WORDS, "Text")
            .custom(
                (c, ctx) ->
                    ctx.wordsIn(
                        c,
                        List.of(
                            "b.prefix",
                            "b.first_tag",
                            "b.last_tag",
                            "b.note",
                            "u.username",
                            "pr.name",
                            "lt.name")))
            .filterOnly()
            .build());
    f.add(
        Field.of("created", "date", Type.DATE, "Date")
            .aliases("created")
            .expr("b.created_at")
            .build());
    f.add(
        Field.of("creator", "by", Type.REF, "Created by")
            .aliases("creator", "user")
            .ref(Ref.USER)
            .expr("b.created_by")
            .sort("COALESCE(u.username, '')")
            .build());
    f.add(Field.of("prefix", "prefix", Type.TEXT, "Prefix").expr("b.prefix").build());
    f.add(
        Field.of("first_tag", "first", Type.TEXT, "First code")
            .aliases("from")
            .expr("b.first_tag")
            .build());
    f.add(
        Field.of("last_tag", "last", Type.TEXT, "Last code")
            .aliases("to")
            .expr("b.last_tag")
            .build());
    f.add(
        Field.of("printer", "printer", Type.CHOICE, "Printer")
            .group("Printing")
            .expr("BIN_TO_UUID(b.printer_id)")
            .sort("COALESCE(pr.name, '')")
            .choices(PendingLabelFields::printers)
            .build());
    f.add(
        Field.of("template", "template", Type.REF, "Template")
            .group("Printing")
            .ref(Ref.TEMPLATE)
            .expr("b.template_id")
            .sort("COALESCE(lt.name, '')")
            .build());
    f.add(
        Field.of("copies", "copies", Type.NUMBER, "Copies")
            .group("Printing")
            .expr("b.copies")
            .build());
    f.add(
        Field.of("labels", "labels", Type.COUNT, "Labels")
            .aliases("count")
            .group("Counts")
            .expr("b.label_count")
            .build());
    f.add(
        Field.of("not_printed", "notprinted", Type.COUNT, "Not printed")
            .group("Counts")
            .expr(count("'reserved'"))
            .build());
    f.add(
        Field.of("waiting", "waiting", Type.COUNT, "Waiting to be filled")
            .group("Counts")
            .expr(count("'pending'"))
            .build());
    f.add(
        Field.of("filled", "filled", Type.COUNT, "Filled")
            .group("Counts")
            .expr(count("'filled'"))
            .build());
    f.add(
        Field.of("voided", "voided", Type.COUNT, "Voided")
            .group("Counts")
            .expr(count("'voided', 'retired'"))
            .build());
    f.add(
        Field.of("cancelled", "cancelled", Type.YESNO, "Cancelled")
            .expr("b.cancelled_at IS NOT NULL")
            .filterOnly()
            .build());
    f.add(Field.of("note", "note", Type.TEXT, "Note").expr("b.note").build());
    return f;
  }
}
