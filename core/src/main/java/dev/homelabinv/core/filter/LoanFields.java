package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Check-outs (loans) fields (FILTERS.md 7.1): item, borrower, out since, due, overdue. */
public final class LoanFields {
  private LoanFields() {}

  public static final String FROM = "loans lo JOIN items i ON i.id = lo.item_id";

  private static final String OVERDUE = "(lo.returned_on IS NULL AND lo.due_on < UTC_DATE())";

  private static final List<Field> FIELDS = build();

  public static final ListScreen SCREEN =
      new ListScreen(
          "loans",
          "loans",
          "Loans",
          "loans",
          FROM,
          "lo.deleted_at IS NULL",
          null,
          Set.of(),
          "lo.id",
          "-out_since",
          List.of("open", "overdue", "borrower", "due"),
          h -> FIELDS);

  private static List<Field> build() {
    List<Choice> conditions =
        List.of(
            new Choice("new", "New"),
            new Choice("like_new", "Like new"),
            new Choice("good", "Good"),
            new Choice("worn", "Worn"),
            new Choice("faulty", "Faulty"),
            new Choice("for_parts", "For parts"));
    List<Field> f = new ArrayList<>();
    f.add(
        Field.of("words", "words", Type.WORDS, "Text")
            .custom(
                (c, ctx) ->
                    ctx.wordsIn(
                        c,
                        List.of(
                            "i.asset_tag",
                            "i.name",
                            "lo.borrower_name",
                            "lo.borrower_contact",
                            "lo.notes")))
            .filterOnly()
            .build());
    f.add(
        Field.of("item", "item", Type.REF, "Item")
            .ref(Ref.ITEM)
            .expr("lo.item_id")
            .sort("i.asset_tag")
            .build());
    f.add(
        Field.of("borrower", "borrower", Type.TEXT, "Borrower")
            .aliases("to", "who")
            .expr("lo.borrower_name")
            .build());
    f.add(Field.of("contact", "contact", Type.TEXT, "Contact").expr("lo.borrower_contact").build());
    f.add(
        Field.of("out_since", "since", Type.DATE, "Out since")
            .aliases("out", "lent")
            .expr("lo.loaned_on")
            .build());
    f.add(Field.of("due", "due", Type.DATE, "Due back").future().expr("lo.due_on").build());
    f.add(Field.of("returned", "returned", Type.DATE, "Returned").expr("lo.returned_on").build());
    f.add(
        Field.of("open", "open", Type.YESNO, "Still out")
            .expr("lo.returned_on IS NULL")
            .filterOnly()
            .build());
    f.add(Field.of("overdue", "overdue", Type.YESNO, "Overdue").expr(OVERDUE).filterOnly().build());
    f.add(
        Field.of("days_overdue", "daysoverdue", Type.NUMBER, "Days overdue")
            .expr("(CASE WHEN " + OVERDUE + " THEN DATEDIFF(UTC_DATE(), lo.due_on) END)")
            .build());
    f.add(
        Field.of("condition_out", "condout", Type.CHOICE, "Condition out")
            .expr("CAST(lo.condition_out AS CHAR)")
            .choices(conditions)
            .build());
    f.add(
        Field.of("condition_in", "condin", Type.CHOICE, "Condition back")
            .expr("CAST(lo.condition_in AS CHAR)")
            .choices(conditions)
            .build());
    return f;
  }
}
