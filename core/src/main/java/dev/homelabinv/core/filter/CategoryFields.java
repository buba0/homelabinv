package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Categories (admin) fields (FILTERS.md 7.1): name, type, item count. Quick chips only. */
public final class CategoryFields {
  private CategoryFields() {}

  public static final String FROM = "categories c LEFT JOIN categories cp ON cp.id = c.parent_id";

  private static final List<Field> FIELDS = build();

  public static final ListScreen SCREEN =
      new ListScreen(
          "categories",
          null,
          "Categories",
          "categories",
          FROM,
          "c.deleted_at IS NULL",
          null,
          Set.of(),
          "c.id",
          "name",
          List.of("kind", "empty", "has_types"),
          h -> FIELDS);

  private static List<Field> build() {
    String items =
        "(SELECT COUNT(*) FROM items i WHERE i.category_id = c.id AND i.deleted_at IS NULL"
            + " AND i.archived = FALSE)";
    List<Field> f = new ArrayList<>();
    f.add(
        Field.of("words", "words", Type.WORDS, "Text")
            .custom((c, ctx) -> ctx.wordsIn(c, List.of("c.name", "c.tag_prefix")))
            .filterOnly()
            .build());
    f.add(Field.of("name", "name", Type.TEXT, "Name").expr("c.name").build());
    f.add(
        Field.of("kind", "kind", Type.CHOICE, "Type")
            .aliases("type")
            .expr("IF(c.is_consumable, 'stock', 'single')")
            .choices(
                List.of(new Choice("single", "Single items"), new Choice("stock", "Stock items")))
            .build());
    f.add(
        Field.of("parent", "parent", Type.REF, "Parent")
            .ref(Ref.CATEGORY)
            .expr("c.parent_id")
            .sort("COALESCE(cp.name, '')")
            .build());
    f.add(Field.of("items", "items", Type.COUNT, "Items").expr(items).build());
    f.add(
        Field.of("empty", "empty", Type.YESNO, "No items")
            .expr(items + " = 0")
            .filterOnly()
            .build());
    f.add(
        Field.of("has_types", "types", Type.EXISTS, "Has types")
            .expr("EXISTS (SELECT 1 FROM category_types ct WHERE ct.category_id = c.id)")
            .build());
    f.add(Field.of("prefix", "prefix", Type.TEXT, "Tag prefix").expr("c.tag_prefix").build());
    f.add(Field.of("created", "created", Type.DATE, "Created").expr("c.created_at").build());
    return f;
  }
}
