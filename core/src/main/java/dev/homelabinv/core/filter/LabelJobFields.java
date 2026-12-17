package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Labels print queue / jobs fields (FILTERS.md 7.1): printer, state, created, user, template. */
public final class LabelJobFields {
  private LabelJobFields() {}

  public static final String FROM =
      "label_jobs j LEFT JOIN printers pr ON pr.id = j.printer_id"
          + " LEFT JOIN label_templates lt ON lt.id = j.template_id"
          + " LEFT JOIN app_users u ON u.id = j.created_by";

  private static final List<Field> FIELDS = build();

  public static final ListScreen SCREEN =
      new ListScreen(
          "labelJobs",
          "labels",
          "Print queue",
          "jobs",
          FROM,
          "TRUE",
          null,
          Set.of(),
          "j.id",
          "-created",
          List.of("state", "printer", "user"),
          h -> FIELDS);

  private static List<Field> build() {
    List<Field> f = new ArrayList<>();
    f.add(
        Field.of("words", "words", Type.WORDS, "Text")
            .custom(
                (c, ctx) ->
                    ctx.wordsIn(c, List.of("pr.name", "lt.name", "j.error", "j.claimed_by")))
            .filterOnly()
            .build());
    f.add(
        Field.of("printer", "printer", Type.CHOICE, "Printer")
            .expr("BIN_TO_UUID(j.printer_id)")
            .sort("COALESCE(pr.name, '')")
            .choices(PendingLabelFields::printers)
            .build());
    f.add(
        Field.of("state", "state", Type.CHOICE, "State")
            .aliases("status")
            .expr("CAST(j.status AS CHAR)")
            .choices(
                List.of(
                    new Choice("queued", "Queued"),
                    new Choice("claimed", "Printing"),
                    new Choice("printed", "Printed"),
                    new Choice("failed", "Failed"),
                    new Choice("cancelled", "Cancelled")))
            .build());
    f.add(Field.of("created", "created", Type.DATE, "Created").expr("j.created_at").build());
    f.add(Field.of("finished", "finished", Type.DATE, "Finished").expr("j.finished_at").build());
    f.add(
        Field.of("user", "user", Type.REF, "User")
            .aliases("by")
            .ref(Ref.USER)
            .expr("j.created_by")
            .sort("COALESCE(u.username, '')")
            .build());
    f.add(
        Field.of("template", "template", Type.REF, "Template")
            .ref(Ref.TEMPLATE)
            .expr("j.template_id")
            .sort("COALESCE(lt.name, '')")
            .build());
    f.add(Field.of("copies", "copies", Type.NUMBER, "Copies").expr("j.copies").build());
    f.add(
        Field.of("labels", "labels", Type.COUNT, "Labels")
            .expr("JSON_LENGTH(j.target_ids)")
            .build());
    f.add(Field.of("agent", "agent", Type.TEXT, "Agent").expr("j.claimed_by").build());
    f.add(Field.of("error", "error", Type.TEXT, "Error").expr("j.error").build());
    return f;
  }
}
