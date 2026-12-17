package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FIXES F-07: suggestion lists, most used first, narrowed where the spec says. */
class SuggestionIT {
  static TestDb t;
  static SuggestionService sugg;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("sugg");
    sugg = new SuggestionService(t.db);
    LocationService ls = new LocationService(t.db);
    Location site =
        ls.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    Location room =
        ls.create(
            t.editor,
            new LocationInput(
                "Den", "DEN", LocationType.ROOM, site.id(), null, null, null, false, null));
    ItemService items = new ItemService(t.db);
    String[][] rows = {
      {"Dell", "R730", "0X1", "Server"},
      {"Dell", "R730", "0X1", "Server"},
      {"Dell", "R630", "0X2", "Server"},
      {"HPE", "DL380", "P1", "Server"},
    };
    int n = 0;
    for (String[] r : rows) {
      Map<String, Object> f = new HashMap<>();
      f.put("name", "srv" + n++);
      f.put("category", r[3]);
      f.put("location_id", room.id());
      f.put("manufacturer", r[0]);
      f.put("model", r[1]);
      f.put("part_number", r[2]);
      f.put("serial", "S" + n);
      items.create(t.editor, f, Map.of(), List.of("rack" + (n % 2)));
    }
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  @Test
  void manufacturersAndModelsMostUsedFirst() {
    assertThat(sugg.manufacturers()).startsWith("Dell", "HPE");
    assertThat(sugg.column("model", null)).startsWith("R730");
    assertThat(sugg.column("model", "Dell")).containsExactly("R730", "R630");
    assertThat(sugg.column("model", "HPE")).containsExactly("DL380");
    assertThat(sugg.column("part_number", "R730")).containsExactly("0X1");
    assertThat(sugg.tags()).contains("rack0", "rack1");
  }
}
