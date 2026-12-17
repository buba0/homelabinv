package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CategoryType;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.search.ItemRow;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FIXES F-02: optional types inside a category. */
class CategoryTypesIT {
  static TestDb t;
  static CategoryService cats;
  static ItemService items;
  static Location room;
  static Category printer;
  static Map<String, CategoryType> types = new HashMap<>();

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("cattypes");
    cats = new CategoryService(t.db);
    items = new ItemService(t.db);
    LocationService ls = new LocationService(t.db);
    Location site =
        ls.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    room =
        ls.create(
            t.editor,
            new LocationInput(
                "Office", "OFF", LocationType.ROOM, site.id(), null, null, null, false, null));
    printer =
        cats.create(
            t.admin,
            new Category(
                null,
                "Printer F02",
                null,
                null,
                null,
                null,
                false,
                false,
                null,
                null,
                0,
                Map.of(),
                true,
                false));
    for (String n : List.of("Label", "Laser", "Inkjet")) {
      types.put(n, cats.addType(t.admin, printer.id(), n));
    }
    cats.addField(
        t.admin,
        new CustomFieldDef(
            null,
            printer.id(),
            "tape_width",
            "Tape width",
            FieldType.TEXT,
            "mm",
            List.of(),
            false,
            false,
            false,
            10,
            0,
            null,
            null,
            null,
            true,
            types.get("Label").id()));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item add(String name, String cat, Object types) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", cat);
    f.put("location_id", room.id());
    if (types != null) {
      f.put("types", types);
    }
    return items.create(t.editor, f, Map.of(), List.of());
  }

  @Test
  void typesAreRequiredOneOnlyAndFilterable() {
    assertThatThrownBy(() -> add("No type", "Printer F02", null))
        .hasMessageContaining("Pick a type");
    assertThatThrownBy(() -> add("Two", "Printer F02", List.of("Label", "Laser")))
        .hasMessageContaining("one type only");
    Item laser = add("LaserJet", "Printer F02", "Laser");
    Item dymo = add("DYMO 280", "Printer F02", List.of("label"));
    assertThat(items.types(laser.id())).containsExactly("Laser");
    assertThat(items.types(dymo.id())).containsExactly("Label");
    // type:Laser lists only laser printers; the column shows the type
    List<ItemRow> rows =
        new SearchService(t.db).page("type:Laser", Sort.parse("name"), null, 50).rows();
    assertThat(rows)
        .extracting(r -> r.item().name())
        .contains("LaserJet")
        .doesNotContain("DYMO 280");
    assertThat(rows).allMatch(r -> "Laser".equals(r.types()));
    // the type-specific field belongs to Label only
    assertThat(cats.fields(printer.id()))
        .filteredOn(d -> d.key().equals("tape_width"))
        .extracting(CustomFieldDef::typeId)
        .containsExactly(types.get("Label").id());
  }

  @Test
  void editorsAddNewTypesAndCategoryChangesDropThem() {
    Item ink = add("Inky", "Printer F02", "Sublimation");
    assertThat(items.types(ink.id())).containsExactly("Sublimation");
    assertThat(cats.types(printer.id())).extracting(CategoryType::name).contains("Sublimation");
    Item moved =
        items.update(t.editor, ink.id(), ink.version(), Map.of("category", "Tool"), Map.of());
    assertThat(items.types(moved.id())).isEmpty();
  }

  @Test
  void deletingAUsedTypeIsRefusedAndMergeMovesItems() {
    Item a = add("Ink 1", "Printer F02", "Inkjet");
    CategoryType ink = types.get("Inkjet");
    assertThatThrownBy(() -> cats.deleteType(t.admin, ink.id()))
        .hasMessageContaining("used by 1 item");
    int moved = cats.mergeType(t.admin, ink.id(), types.get("Laser").id());
    assertThat(moved).isEqualTo(1);
    assertThat(items.types(a.id())).containsExactly("Laser");
    assertThat(cats.types(printer.id())).extracting(CategoryType::name).doesNotContain("Inkjet");
  }

  @Test
  void aCategoryWithoutTypesTakesNone() {
    Item tool = add("Hammer F02", "Tool", null);
    assertThat(items.types(tool.id())).isEmpty();
  }
}
