package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.service.ItemService.PlaceScope;
import dev.homelabinv.core.service.ItemService.RackPos;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FIXES F-14 (placing panel candidates) and F-15 (copy front to rear). */
class RackPlacingIT {
  static TestDb t;
  static ItemService items;
  static Location room;
  static Location otherRoom;
  static Location rack;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("rackplace");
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
    otherRoom =
        ls.create(
            t.editor,
            new LocationInput(
                "Office", "OFF", LocationType.ROOM, site.id(), null, null, null, false, null));
    rack =
        ls.create(
            t.editor,
            new LocationInput(
                "Rack A", "RACKA", LocationType.RACK, room.id(), 12, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item add(String name, Location where, Integer u, RackFace face) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Server");
    f.put("location_id", where.id());
    f.put("model", "R730");
    if (u != null) {
      f.put("rack_u_start", u);
      f.put("rack_u_height", 2);
      f.put("rack_face", face);
    }
    return items.create(t.editor, f, Map.of(), List.of());
  }

  static List<String> names(List<Item> l) {
    return l.stream().map(Item::name).toList();
  }

  @Test
  void candidatesFollowTheScope() {
    add("Room server", room, null, null);
    add("Office server", otherRoom, null, null);
    add("Unracked here", rack, null, null);
    add("Mounted", rack, 10, RackFace.FRONT);
    assertThat(names(items.rackCandidates(rack.id(), PlaceScope.ROOM, null, null, 50)))
        .contains("Room server", "Unracked here")
        .doesNotContain("Office server", "Mounted");
    assertThat(names(items.rackCandidates(rack.id(), PlaceScope.ANY, "server", null, 50)))
        .contains("Room server", "Office server");
    assertThat(names(items.rackCandidates(rack.id(), PlaceScope.UNRACKED, null, null, 50)))
        .containsExactly("Unracked here");
  }

  @Test
  void copyFrontToRearFullDepthOrNewItemsSkippingTakenPositions() {
    Item a = add("Front A", rack, 1, RackFace.FRONT);
    Item b = add("Front B", rack, 3, RackFace.FRONT);
    Item c = add("Front C", rack, 5, RackFace.FRONT);
    add("Rear blocker", rack, 5, RackFace.REAR);
    var full = items.copySide(t.editor, rack.id(), List.of(a.id(), c.id()), RackFace.REAR, true);
    assertThat(full.done())
        .singleElement()
        .satisfies(i -> assertThat(i.rackFace()).isEqualTo(RackFace.BOTH));
    assertThat(full.skipped().values()).singleElement().asString().contains("Rear blocker");
    // the rear overlap rule now counts the full-depth item
    assertThat(items.rackFree(rack.id(), null, new RackPos(1, 1, RackFace.REAR))).isFalse();
    var copies = items.copySide(t.editor, rack.id(), List.of(b.id()), RackFace.REAR, false);
    assertThat(copies.done())
        .singleElement()
        .satisfies(
            i -> {
              assertThat(i.name()).isEqualTo("Front B");
              assertThat(i.rackFace()).isEqualTo(RackFace.REAR);
              assertThat(i.rackUStart()).isEqualTo(3);
              assertThat(i.assetTag()).isNotEqualTo(b.assetTag());
            });
  }
}
