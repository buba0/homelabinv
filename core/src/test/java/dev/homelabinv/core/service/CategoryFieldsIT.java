package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.BuiltinField;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldMode;
import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FIXES F-01: the category decides the item form, with inheritance, defaults and Required. */
class CategoryFieldsIT {
  static TestDb t;
  static CategoryService cats;
  static ItemService items;
  static Location shelf;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("catfields");
    cats = new CategoryService(t.db);
    items = new ItemService(t.db);
    LocationService ls = new LocationService(t.db);
    Location site =
        ls.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    shelf =
        ls.create(
            t.editor,
            new LocationInput(
                "Den", "DEN", LocationType.ROOM, site.id(), null, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static CustomFieldDef field(
      Category c, String key, String label, FieldType type, boolean req, Object dflt, String grp) {
    return new CustomFieldDef(
        null,
        c.id(),
        key,
        label,
        type,
        null,
        List.of(),
        req,
        false,
        false,
        10,
        0,
        dflt,
        grp,
        "help for " + key,
        true);
  }

  static Map<String, Object> item(String name, String cat) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", cat);
    f.put("location_id", shelf.id());
    return f;
  }

  @Test
  void networkCableHidesSerialAndHostnameAndPrefillsItsDefault() {
    Category cable =
        cats.update(
            t.admin,
            cats.byName("Network cable")
                .withBuiltinFields(Map.of("serial_number", "hidden", "hostname", "hidden")));
    cableDefaults(cats, cable);
    CategoryForm f = cats.form(cable.id());
    assertThat(f.mode(BuiltinField.SERIAL_NUMBER)).isEqualTo(FieldMode.HIDDEN);
    assertThat(f.mode(BuiltinField.HOSTNAME)).isEqualTo(FieldMode.HIDDEN);
    assertThat(f.mode(BuiltinField.MODEL)).isEqualTo(FieldMode.SHOWN);
    assertThat(f.mode(BuiltinField.QUANTITY)).isEqualTo(FieldMode.HIDDEN);
    assertThat(f.fields()).extracting(CustomFieldDef::key).contains("length_m", "type", "color");
    CustomFieldDef type =
        f.fields().stream().filter(d -> d.key().equals("type")).findFirst().orElseThrow();
    assertThat(type.defaultValue()).isEqualTo("Cat6");
    assertThat(type.helpText()).isEqualTo("Copper or fibre");
    assertThat(type.showOnCreate()).isTrue();
    assertThat(f.fields())
        .filteredOn(d -> d.key().equals("length_m"))
        .allMatch(CustomFieldDef::required);
  }

  @Test
  void requiredBuiltinFieldsAreCheckedByTheServiceSoTheCliToo() {
    Category srv =
        cats.create(
            t.admin,
            new Category(
                null,
                "Strict server",
                null,
                null,
                null,
                null,
                false,
                false,
                null,
                null,
                0,
                Map.of("model", "required", "serial_number", "required")));
    // a required serial is also requires_serial, which older clients read
    assertThat(cats.get(srv.id()).requiresSerial()).isTrue();
    Map<String, Object> f = item("No model", "Strict server");
    f.put("serial", "SN1");
    assertThatThrownBy(() -> items.create(t.editor, f, Map.of(), List.of()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("Model is required for Strict server");
    f.put("model", "R730");
    f.remove("serial");
    assertThatThrownBy(() -> items.create(t.editor, f, Map.of(), List.of()))
        .hasMessageContaining("need a serial number");
    f.put("serial", "SN1");
    var it = items.create(t.editor, f, Map.of(), List.of());
    // editing another field of an item never fails on fields that were fine
    items.update(t.editor, it.id(), it.version(), Map.of("name", "Renamed"), Map.of());
    // clearing a required one is refused
    var again = items.get(it.id());
    assertThatThrownBy(
            () ->
                items.update(t.editor, again.id(), again.version(), mapOf("model", null), Map.of()))
        .hasMessageContaining("Model is required");
    // Required is only for fields with a column
    assertThatThrownBy(
            () ->
                cats.update(
                    t.admin,
                    cats.get(srv.id()).withBuiltinFields(Map.of("interfaces", "required"))))
        .hasMessageContaining("not required");
  }

  @Test
  void subCategoryInheritsOverridesAndResetsToItsParent() {
    Category printer =
        cats.create(
            t.admin,
            new Category(
                null,
                "Printer F01",
                null,
                null,
                null,
                null,
                false,
                false,
                null,
                null,
                0,
                Map.of("hostname", "hidden")));
    cats.addField(t.admin, field(printer, "dpi", "DPI", FieldType.INT, false, null, "Print"));
    Category label =
        cats.create(
            t.admin,
            new Category(
                null,
                "Label printer F01",
                printer.id(),
                null,
                null,
                null,
                false,
                false,
                null,
                null,
                0));
    CategoryForm f = cats.form(label.id());
    assertThat(f.mode(BuiltinField.HOSTNAME)).isEqualTo(FieldMode.HIDDEN);
    assertThat(f.inheritedModes()).contains(BuiltinField.HOSTNAME);
    assertThat(f.inherited("dpi")).isTrue();
    // override: the child's own dpi, then its own hostname choice
    cats.addField(t.admin, field(label, "dpi", "Resolution", FieldType.INT, false, 300, null));
    cats.update(t.admin, cats.get(label.id()).withBuiltinFields(Map.of("hostname", "shown")));
    f = cats.form(label.id());
    assertThat(f.inherited("dpi")).isFalse();
    assertThat(f.fields())
        .filteredOn(d -> d.key().equals("dpi"))
        .extracting(CustomFieldDef::label)
        .containsExactly("Resolution");
    assertThat(f.mode(BuiltinField.HOSTNAME)).isEqualTo(FieldMode.SHOWN);
    // Reset to parent
    cats.resetField(t.admin, label.id(), "dpi");
    cats.update(t.admin, cats.get(label.id()).withBuiltinFields(Map.of()));
    f = cats.form(label.id());
    assertThat(f.inherited("dpi")).isTrue();
    assertThat(f.mode(BuiltinField.HOSTNAME)).isEqualTo(FieldMode.HIDDEN);
    // a field the parent doesn't have can't be reset
    cats.addField(t.admin, field(label, "tape", "Tape width", FieldType.TEXT, false, null, null));
    assertThatThrownBy(() -> cats.resetField(t.admin, label.id(), "tape"))
        .hasMessageContaining("not inherited");
  }

  @Test
  void copyFieldsFromBringsFieldsDefaultsAndChoices() {
    Category src =
        cats.create(
            t.admin,
            new Category(
                null,
                "Disk F01",
                null,
                null,
                null,
                null,
                false,
                false,
                null,
                null,
                0,
                Map.of("hostname", "hidden")));
    cats.addField(
        t.admin,
        field(src, "form_factor", "Form factor", FieldType.TEXT, false, "3.5\"", "Storage"));
    Category dst =
        cats.create(
            t.admin,
            new Category(null, "SSD F01", null, null, null, null, false, false, null, null, 0));
    assertThat(cats.copyFields(t.admin, src.id(), dst.id())).isEqualTo(1);
    CategoryForm f = cats.form(dst.id());
    assertThat(f.mode(BuiltinField.HOSTNAME)).isEqualTo(FieldMode.HIDDEN);
    CustomFieldDef ff = f.fields().get(0);
    assertThat(ff.defaultValue()).isEqualTo("3.5\"");
    assertThat(ff.groupName()).isEqualTo("Storage");
    assertThat(f.inherited("form_factor")).isFalse();
  }

  @Test
  void anOlderClientTurningRequiresSerialOffWins() {
    Category c =
        cats.create(
            t.admin,
            new Category(
                null, "Old client cat", null, null, null, null, false, true, null, null, 0));
    assertThat(cats.form(c.id()).mode(BuiltinField.SERIAL_NUMBER)).isEqualTo(FieldMode.REQUIRED);
    // what a schema-3 client does: only requires_serial changes
    t.db
        .jdbi()
        .useHandle(
            h ->
                h.execute(
                    "UPDATE categories SET requires_serial = 0 WHERE name = ?", "Old client cat"));
    assertThat(cats.form(c.id()).mode(BuiltinField.SERIAL_NUMBER)).isEqualTo(FieldMode.SHOWN);
  }

  static Map<String, Object> mapOf(String k, Object v) {
    Map<String, Object> m = new HashMap<>();
    m.put(k, v);
    return m;
  }

  /** The FIXES F-01 check: Length required, Type defaults to Cat6 (seeded Network cable). */
  static void cableDefaults(CategoryService cats, Category cable) {
    for (CustomFieldDef d : cats.form(cable.id()).fields()) {
      if (d.key().equals("length_m") || d.key().equals("type")) {
        boolean type = d.key().equals("type");
        cats.updateField(
            t.admin,
            new CustomFieldDef(
                d.id(),
                d.categoryId(),
                d.key(),
                d.label(),
                d.type(),
                d.unit(),
                d.options(),
                !type || d.required(),
                d.showOnLabel(),
                d.showInList(),
                d.sortOrder(),
                d.version(),
                type ? "Cat6" : d.defaultValue(),
                d.groupName(),
                type ? "Copper or fibre" : null,
                true));
      }
    }
  }
}
