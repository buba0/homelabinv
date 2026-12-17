package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import dev.homelabinv.core.i18n.Labels;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Locations list fields (FILTERS.md 7.1): "racks with at least 4 free U". */
public final class LocationFields {
  private LocationFields() {}

  public static final String FROM = "locations lo LEFT JOIN locations lp ON lp.id = lo.parent_id";

  private static final String ITEMS_HERE =
      "(SELECT COUNT(*) FROM items i WHERE i.location_id = lo.id AND i.deleted_at IS NULL"
          + " AND i.archived = FALSE)";
  private static final String ITEMS_INSIDE =
      "(SELECT COUNT(*) FROM items i JOIN locations li ON li.id = i.location_id"
          + " WHERE li.path LIKE CONCAT(lo.path, '%') AND i.deleted_at IS NULL"
          + " AND i.archived = FALSE)";

  /** Free U of a rack: its height minus the U taken by rack-mounted items (any face). */
  private static final String FREE_U =
      "(CASE WHEN lo.rack_units IS NULL THEN NULL ELSE lo.rack_units - (SELECT"
          + " COALESCE(SUM(COALESCE(i.rack_u_height, 1)), 0) FROM items i WHERE i.location_id ="
          + " lo.id AND i.rack_u_start IS NOT NULL AND i.deleted_at IS NULL"
          + " AND i.archived = FALSE) END)";

  private static final List<Field> FIELDS = build();

  public static final ListScreen SCREEN =
      new ListScreen(
          "locations",
          "locations",
          "Locations",
          "locations",
          FROM,
          "lo.deleted_at IS NULL",
          null,
          Set.of(),
          "lo.id",
          "code",
          List.of("type", "parent", "free_u", "has_photo"),
          h -> FIELDS);

  private static List<Field> build() {
    List<Field> f = new ArrayList<>();
    f.add(
        Field.of("words", "words", Type.WORDS, "Text")
            .custom(
                (c, ctx) -> ctx.wordsIn(c, List.of("lo.name", "lo.code", "lo.address", "lo.notes")))
            .filterOnly()
            .build());
    f.add(Field.of("name", "name", Type.TEXT, "Name").expr("lo.name").build());
    f.add(Field.of("code", "code", Type.TEXT, "Code").expr("lo.code").build());
    f.add(
        Field.of("type", "type", Type.CHOICE, "Type")
            .expr("CAST(lo.type AS CHAR)")
            .choices(
                Arrays.stream(dev.homelabinv.core.domain.LocationType.values())
                    .map(t -> new Choice(t.db(), Labels.of(t)))
                    .toList())
            .build());
    f.add(
        Field.of("parent", "parent", Type.REF, "Parent")
            .aliases("in", "inside")
            .group("Place")
            .ref(Ref.LOCATION)
            .expr("lo.parent_id")
            .sort("COALESCE(lp.code, '')")
            .build());
    f.add(Field.of("depth", "depth", Type.NUMBER, "Depth").group("Place").expr("lo.depth").build());
    f.add(
        Field.of("items", "items", Type.COUNT, "Items here")
            .group("Items")
            .expr(ITEMS_HERE)
            .build());
    f.add(
        Field.of("items_total", "total", Type.COUNT, "Items in total")
            .group("Items")
            .expr(ITEMS_INSIDE)
            .build());
    f.add(
        Field.of("rack_units", "units", Type.NUMBER, "Rack height (U)")
            .group("Rack")
            .expr("lo.rack_units")
            .build());
    f.add(
        Field.of("free_u", "free", Type.NUMBER, "Free rack U").group("Rack").expr(FREE_U).build());
    f.add(
        Field.of("has_photo", "photo", Type.EXISTS, "Has photo")
            .expr(
                "(lo.photo_id IS NOT NULL OR EXISTS (SELECT 1 FROM attachments a WHERE"
                    + " a.owner_type = 'location' AND a.owner_id = lo.id AND a.deleted_at IS NULL"
                    + " AND a.kind = 'photo'))")
            .build());
    f.add(Field.of("offsite", "offsite", Type.YESNO, "Off-site").expr("lo.is_offsite").build());
    f.add(Field.of("address", "address", Type.TEXT, "Address").expr("lo.address").build());
    f.add(
        Field.of("created", "created", Type.DATE, "Created")
            .aliases("added")
            .group("Dates")
            .expr("lo.created_at")
            .build());
    return f;
  }
}
