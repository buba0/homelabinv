package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.i18n.Labels;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Activity fields (FILTERS.md 7.1): history events and label transitions, as {@code HistoryDao}
 * reads them. "Item matches" takes an Items filter ("changes to network gear").
 */
public final class ActivityFields {
  private ActivityFields() {}

  public static final String FROM = "(" + dev.homelabinv.core.repo.HistoryDao.ACTIVITY + ") h";

  /** The actions the Activity screen offers (history and label transitions). */
  public static final List<String> ACTIONS =
      List.of(
          "create",
          "update",
          "delete",
          "restore",
          "move",
          "status_change",
          "print",
          "scan",
          "checkout",
          "checkin",
          "code_reassigned",
          "code_reassign_undone",
          "batch",
          "printed",
          "marked_printed",
          "marked_not_printed",
          "tagged",
          "draft",
          "draft_cleared",
          "fill",
          "claimed",
          "import",
          "void",
          "bring_back",
          "fill_undone");

  public static final List<String> TYPES =
      List.of(
          "item",
          "location",
          "category",
          "purchase",
          "loan",
          "note",
          "attachment",
          "app_user",
          "saved_view",
          "label_job",
          "label");

  private static final List<Field> FIELDS = build();

  public static final ListScreen SCREEN =
      new ListScreen(
          "activity",
          "activity",
          "Activity",
          "events",
          FROM,
          "TRUE",
          null,
          Set.of(),
          "h.id",
          "-when",
          List.of("when", "user", "action", "type", "item_matches"),
          h -> FIELDS);

  private static List<Choice> choices(String kind, List<String> codes) {
    return codes.stream().map(c -> new Choice(c, label(kind, c))).toList();
  }

  private static String label(String kind, String code) {
    try {
      return Labels.of(kind, code);
    } catch (RuntimeException e) {
      return code;
    }
  }

  private static List<Field> build() {
    List<Field> f = new ArrayList<>();
    f.add(
        Field.of("words", "words", Type.WORDS, "Text")
            .custom(
                (c, ctx) ->
                    ctx.wordsIn(c, List.of("h.actor_name", "h.action", "h.changes", "h.host")))
            .filterOnly()
            .build());
    f.add(
        Field.of("when", "when", Type.DATE, "When")
            .aliases("date", "at")
            .expr("h.occurred_at")
            .build());
    f.add(
        Field.of("user", "user", Type.REF, "User")
            .aliases("by")
            .ref(Ref.USER)
            .expr("h.actor_id")
            .sort("COALESCE(h.actor_name, '')")
            .build());
    f.add(
        Field.of("action", "action", Type.CHOICE, "Action")
            .expr("h.action")
            .choices(choices("history_action", ACTIONS))
            .build());
    f.add(
        Field.of("type", "type", Type.CHOICE, "Type")
            .expr("h.entity_type")
            .choices(choices("entity_type", TYPES))
            .build());
    f.add(
        Field.of("source", "source", Type.CHOICE, "Source")
            .expr("CAST(h.source AS CHAR)")
            .choices(
                List.of(
                    new Choice("desktop", "Desktop"),
                    new Choice("cli", "CLI"),
                    new Choice("agent", "Agent"),
                    new Choice("import", "Import"),
                    new Choice("system", "System")))
            .build());
    f.add(
        Field.of("item", "item", Type.REF, "Item")
            .group("Item")
            .ref(Ref.ITEM)
            .expr("IF(h.entity_type = 'item', h.entity_id, NULL)")
            .sort(
                "(SELECT ai.asset_tag FROM items ai WHERE h.entity_type = 'item'"
                    + " AND ai.id = h.entity_id)")
            .build());
    f.add(
        Field.of("item_matches", "items", Type.TEXT, "Item matches (Items filter)")
            .aliases("matches")
            .group("Item")
            .custom(ActivityFields::itemMatches)
            .filterOnly()
            .build());
    f.add(
        Field.of("field_changed", "changed", Type.TEXT, "Field changed")
            .aliases("field")
            .custom((c, ctx) -> ctx.jsonText(c, "JSON_KEYS(CAST(h.changes AS JSON))"))
            .filterOnly()
            .build());
    f.add(Field.of("host", "host", Type.TEXT, "Computer").expr("h.host").build());
    return f;
  }

  /**
   * Events of items matching an Items filter, typed as text ({@code items:"cat:network"}). The text
   * is parsed when the query runs; "doesn't contain" / "is not" mean "not such an item".
   */
  private static String itemMatches(Cond c, FilterCompiler.Ctx ctx) {
    if (c.cmp() == Cmp.EMPTY || c.cmp() == Cmp.NOT_EMPTY) {
      String items = "h.entity_type = 'item'";
      return c.cmp() == Cmp.EMPTY ? "NOT (" + items + ")" : items;
    }
    if (c.cmp() == Cmp.ANY_OF) {
      throw new FilterException("Item matches takes one Items filter.");
    }
    String text = FilterCompiler.str(c.value());
    FilterSpec sub = ctx.resolver().parse(Screens.ITEMS, text);
    FieldRegistry items =
        ctx.resolver().registry(Screens.ITEMS).orElse(ItemFields.builtInRegistry());
    String where = ctx.sub(items, sub.root());
    String sql =
        "(h.entity_type = 'item' AND h.entity_id IN (SELECT i.id"
            + ItemFields.FROM
            + " WHERE i.deleted_at IS NULL AND "
            + where
            + "))";
    return c.cmp() == Cmp.NOT_CONTAINS || c.cmp() == Cmp.IS_NOT
        ? "NOT COALESCE(" + sql + ", FALSE)"
        : sql;
  }
}
