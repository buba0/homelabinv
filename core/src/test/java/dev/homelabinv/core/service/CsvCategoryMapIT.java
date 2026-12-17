package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * SPEC-MENUS 9.1: the CSV mapping step lists the file's unknown categories and lets each one be
 * mapped to a category (picked or newly created) before the import.
 */
class CsvCategoryMapIT {
  static TestDb t;
  static Location room;
  static CsvService cs;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("csvcat");
    cs = new CsvService(t.db);
    LocationService locs = new LocationService(t.db);
    Location home =
        locs.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    room =
        locs.create(
            t.editor,
            new LocationInput(
                "Lab", "LAB", LocationType.ROOM, home.id(), null, null, null, false, null));
    CategoryService cats = new CategoryService(t.db);
    Category old =
        cats.create(
            t.admin,
            new Category(
                null, "Retired Gear", null, null, null, null, false, false, null, null, 0));
    cats.setHidden(t.admin, old.id(), true);
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  String csv(String... rows) {
    StringBuilder sb = new StringBuilder("name;category;location_code\n");
    for (String r : rows) {
      sb.append(r).append(';').append(room.code()).append('\n');
    }
    return sb.toString();
  }

  @Test
  void unknownCategoriesSkipKnownNamesInAnyCaseAndHiddenOnes() {
    String text =
        csv(
            "a;server",
            "b;Mini UPS",
            "c;Retired Gear",
            "d;mini ups",
            "e;",
            "f;Patch Panel Thing",
            "g;SERVER");
    assertThat(cs.unknownCategories(text, null)).containsExactly("Mini UPS", "Patch Panel Thing");
    // no column mapped to category: nothing to ask
    assertThat(
            cs.unknownCategories(
                text, Map.of("name", "name", "category", "", "location_code", "location_code")))
        .isEmpty();
  }

  @Test
  void aMappedValueImportsIntoThePickedCategory() {
    int before = t.count("SELECT COUNT(*) FROM items");
    String text = csv("UPS one;Mini UPS Map", "UPS two;mini ups map");

    // unmapped and no "create missing": the category column fails
    CsvService.Report bad = cs.importCsv(t.admin, text, null, false, true);
    assertThat(bad.ok()).isFalse();
    assertThat(bad.errors()).extracting(CsvService.RowError::column).containsOnly("category");

    // mapped (case-insensitive) to an existing category; a dry run still rolls back
    Map<String, String> map = Map.of("MINI UPS MAP", "Server");
    CsvService.Report dry = cs.importCsv(t.admin, text, null, map, false, true);
    assertThat(dry.errors()).isEmpty();
    assertThat(dry.created()).isEqualTo(2);
    assertThat(t.count("SELECT COUNT(*) FROM items")).isEqualTo(before);

    CsvService.Report real = cs.importCsv(t.admin, text, null, map, false, false);
    assertThat(real.ok()).isTrue();
    assertThat(t.count("SELECT COUNT(*) FROM items")).isEqualTo(before + 2);
    assertThat(
            t.count(
                "SELECT COUNT(*) FROM items i JOIN categories c ON c.id = i.category_id"
                    + " WHERE c.name = 'Server' AND i.name LIKE 'UPS %'"))
        .isEqualTo(2);
    assertThat(t.count("SELECT COUNT(*) FROM categories WHERE name = 'Mini UPS Map'")).isZero();
  }

  @Test
  void aBlankMappingLeavesTheValueAlone() {
    String text = csv("Blank map;Server");
    CsvService.Report r = cs.importCsv(t.admin, text, null, Map.of("Server", " "), false, true);
    assertThat(r.errors()).isEmpty();
    assertThat(r.created()).isEqualTo(1);
  }
}
