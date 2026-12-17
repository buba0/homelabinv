package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** SPEC-MENUS 9: own categories, hide, merge, field type changes, deleted field values. */
class CategoryManageIT {
  static TestDb t;
  static CategoryService cats;
  static ItemService items;
  static Location room;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("catmanage");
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
                "Lab", "LAB", LocationType.ROOM, site.id(), null, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Category make(String name) {
    return cats.create(
        t.editor,
        new Category(null, name, null, "box", "#6b7280", null, false, false, null, null, 0));
  }

  static CustomFieldDef field(Category c, String key, FieldType type) {
    return cats.addField(
        t.editor,
        new CustomFieldDef(
            null, c.id(), key, key, type, null, List.of(), false, false, false, 0, 0));
  }

  static Item add(Category c, Map<String, Object> custom) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", "Thing in " + c.name());
    f.put("category_id", c.id());
    f.put("location_id", room.id());
    return items.create(t.editor, f, custom, List.of());
  }

  @Test
  void setDefaultDymoTemplateForAllCategories() {
    make("Patch Panel");
    var dymo =
        t
            .db
            .jdbi()
            .withExtension(
                dev.homelabinv.core.repo.LabelTemplateDao.class,
                dev.homelabinv.core.repo.LabelTemplateDao::list)
            .stream()
            .filter(dev.homelabinv.core.domain.LabelTemplate::dymo)
            .findFirst()
            .orElseThrow();
    int before = cats.list().size();
    Map<java.util.UUID, java.util.UUID> zebra = new HashMap<>();
    cats.list().forEach(c -> zebra.put(c.id(), c.defaultTemplateZebraId()));

    assertThat(cats.setDefaultTemplateForAll(t.editor, true, dymo.id())).isPositive();
    assertThat(cats.list()).hasSize(before);
    assertThat(cats.list())
        .allSatisfy(c -> assertThat(c.defaultTemplateDymoId()).isEqualTo(dymo.id()));
    // Zebra defaults are left alone
    assertThat(cats.list())
        .allSatisfy(c -> assertThat(c.defaultTemplateZebraId()).isEqualTo(zebra.get(c.id())));
    // again: nothing left to change
    assertThat(cats.setDefaultTemplateForAll(t.editor, true, dymo.id())).isZero();
    assertThatThrownBy(() -> cats.setDefaultTemplateForAll(t.viewer, true, null))
        .isInstanceOf(PermissionDeniedException.class);
    // back to Automatic
    cats.setDefaultTemplateForAll(t.editor, true, null);
    assertThat(cats.list()).allSatisfy(c -> assertThat(c.defaultTemplateDymoId()).isNull());
  }

  @Test
  void editorsCreateAndHideViewersCannot() {
    Category ups = make("Mini UPS");
    assertThatThrownBy(() -> make2(t.viewer)).isInstanceOf(PermissionDeniedException.class);
    cats.setHidden(t.editor, ups.id(), true);
    assertThat(cats.hidden()).contains(ups.id());
    cats.setHidden(t.editor, ups.id(), false);
    assertThat(cats.hidden()).doesNotContain(ups.id());
    // seeded categories come back with Restore default categories
    Category fire = cats.byName("Server");
    cats.setHidden(t.editor, fire.id(), true);
    assertThat(cats.restoreDefaults(t.admin)).isPositive();
    assertThat(cats.hidden()).doesNotContain(fire.id());
  }

  static Category make2(dev.homelabinv.core.service.Actor who) {
    return cats.create(
        who, new Category(null, "Nope", null, "box", "#6b7280", null, false, false, null, null, 0));
  }

  @Test
  void typeChangesOnlyWhenEveryValueConverts() {
    Category c = make("Typed things");
    CustomFieldDef runtime = field(c, "runtime", FieldType.TEXT);
    add(c, Map.of("runtime", "12"));
    CustomFieldDef asInt =
        new CustomFieldDef(
            runtime.id(),
            c.id(),
            "runtime",
            "runtime",
            FieldType.INT,
            null,
            List.of(),
            false,
            false,
            false,
            0,
            runtime.version());
    assertThatThrownBy(() -> cats.updateField(t.editor, asInt))
        .isInstanceOf(PermissionDeniedException.class);
    cats.updateField(t.admin, asInt);
    CustomFieldDef note = field(c, "note2", FieldType.TEXT);
    Item bad = add(c, Map.of("note2", "not a number"));
    CustomFieldDef noteInt =
        new CustomFieldDef(
            note.id(),
            c.id(),
            "note2",
            "note2",
            FieldType.INT,
            null,
            List.of(),
            false,
            false,
            false,
            0,
            note.version());
    assertThatThrownBy(() -> cats.updateField(t.admin, noteInt))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining(bad.assetTag());
    // deleting a field keeps its values under _removed
    cats.deleteField(t.admin, note.id());
    assertThat(items.get(bad.id()).custom()).doesNotContainKey("note2").containsKey("_removed");
  }

  @Test
  void mergeMovesItemsAndKeepsMatchingFields() {
    Category a = make("Old disks");
    Category b = make("New disks");
    field(a, "size_tb", FieldType.INT);
    field(a, "label_a", FieldType.TEXT);
    field(b, "size_tb", FieldType.INT);
    Item one = add(a, Map.of("size_tb", 8, "label_a", "x"));
    Item two = add(a, Map.of("size_tb", 4));
    assertThatThrownBy(() -> cats.merge(t.editor, a.id(), b.id()))
        .isInstanceOf(PermissionDeniedException.class);
    assertThat(cats.merge(t.admin, a.id(), b.id())).isEqualTo(2);
    Item m1 = items.get(one.id());
    assertThat(m1.categoryId()).isEqualTo(b.id());
    assertThat(m1.custom())
        .containsEntry("size_tb", 8L)
        .doesNotContainKey("label_a")
        .containsKey("_removed");
    assertThat(items.get(two.id()).categoryId()).isEqualTo(b.id());
    assertThat(cats.list()).extracting(Category::name).doesNotContain("Old disks");
  }
}
