package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FIXES F-13 (every field for Copy ▸) and SPEC-MENUS 6.4 (undoing an edit). */
class CopyAndUndoIT {
  static TestDb t;
  static ItemService items;
  static Location room;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("copyundo");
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

  static Item add(String name, String serial) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Tool");
    f.put("location_id", room.id());
    f.put("serial_number", serial);
    f.put("model", "X1");
    return items.create(t.editor, f, Map.of(), List.of("blue"));
  }

  @Test
  void factsListEveryFieldInOrderWithReadableValues() {
    Item i = add("Copy drill", "CN0X1234");
    ItemFacts.Facts f = new ItemFacts(t.db).of(i.id());
    assertThat(f.facts().stream().map(ItemFacts.Fact::label).toList())
        .startsWith(
            "Asset tag",
            "Name",
            "Serial number",
            "Model",
            "Manufacturer",
            "Part number",
            "Hostname",
            "IP",
            "Location code",
            "Location path",
            "Status",
            "Condition",
            "Category and type",
            "Purchase date",
            "Price",
            "Warranty end");
    assertThat(f.get("serial_number").display()).isEqualTo("CN0X1234");
    assertThat(f.get("location_path").display()).isEqualTo("Home › Lab");
    assertThat(f.get("hostname").empty()).isTrue();
    assertThat(f.get("tags").display()).isEqualTo("blue");
    assertThat(f.asText())
        .contains("Serial number: CN0X1234")
        .contains("Location code: HOME-LAB")
        .doesNotContain("Hostname:");
    assertThat(f.asJson()).contains("\"serial_number\":\"CN0X1234\"").contains("\"status\":");
    assertThat(new ItemFacts(t.db).of(List.of(i.id(), i.id()))).hasSize(2);
  }

  @Test
  void revertPutsBackTheOldValuesUnlessChangedSince() {
    Item before = add("Undo drill", "SN-1");
    Item edited =
        items.update(
            t.editor,
            before.id(),
            before.version(),
            Map.of("name", "Renamed drill", "serial_number", "SN-2"),
            Map.of());
    Item back = items.revert(t.editor, before, edited.version());
    assertThat(back.name()).isEqualTo("Undo drill");
    assertThat(back.serialNumber()).isEqualTo("SN-1");
    // someone else changed it after the edit: refused
    Item e2 = items.update(t.editor, back.id(), back.version(), Map.of("model", "X2"), Map.of());
    items.update(t.editor, e2.id(), e2.version(), Map.of("model", "X3"), Map.of());
    assertThatThrownBy(() -> items.revert(t.editor, back, e2.version()))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("Changed by someone else since");
  }
}
