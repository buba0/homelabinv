package dev.homelabinv.desktop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.components.RackPanel;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FILTERS.md 7.2: the rack view's "Highlight matching" for the current Items filter. */
class RackHighlightGuiTest {
  static TestDb t;
  static Location rack;
  static Item web;
  static Item db;
  static Item ups;

  @BeforeAll
  static void start() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    t = TestDb.fresh("rackhighlight");
    LocationService ls = new LocationService(t.db);
    Location site =
        ls.create(
            t.editor,
            new LocationInput(
                "Hall", "HALL", LocationType.SITE, null, null, null, null, false, null));
    Location room =
        ls.create(
            t.editor,
            new LocationInput(
                "Room", "ROOM", LocationType.ROOM, site.id(), null, null, null, false, null));
    rack =
        ls.create(
            t.editor,
            new LocationInput(
                "Rack", "RK", LocationType.RACK, room.id(), 42, null, null, false, null));
    web = racked("Web node", 1);
    db = racked("Db node", 3);
    ups = racked("UPS", 10);
  }

  static Item racked(String name, int u) {
    ItemService is = new ItemService(t.db);
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Server");
    f.put("location_id", rack.id());
    Item i = is.create(t.editor, f, Map.of(), List.of());
    return is.setRackPosition(t.editor, i.id(), new ItemService.RackPos(u, 1, RackFace.FRONT));
  }

  @AfterAll
  static void stop() {
    Extensions.rackHighlight = false;
    if (t != null) {
      t.close();
    }
  }

  static AppContext ctx(Actor a) {
    return new AppContext(
        t.cfg,
        t.db,
        null,
        null,
        new AppUser(a.userId(), 0, a.username(), a.username(), a.role(), true, null, 0),
        new SchemaState(1, 1));
  }

  static <T> T eventually(Supplier<T> s, Predicate<T> ok) throws InterruptedException {
    long end = System.currentTimeMillis() + 20_000;
    T v = s.get();
    while (!ok.test(v) && System.currentTimeMillis() < end) {
      Thread.sleep(150);
      v = s.get();
    }
    return v;
  }

  static <T> T edt(Supplier<T> s) {
    return GuiActionRunner.execute(s::get);
  }

  static <T extends Component> T find(Container c, String name, Class<T> type) {
    for (Component k : c.getComponents()) {
      if ((name == null || name.equals(k.getName())) && type.isInstance(k)) {
        return type.cast(k);
      }
      if (k instanceof Container cc) {
        T x = find(cc, name, type);
        if (x != null) {
          return x;
        }
      }
    }
    return null;
  }

  @Test
  void highlightMatchingDimsTheItemsOutsideTheItemsFilter() throws Exception {
    FilterSpec[] filter = {new SearchService(t.db).parse("name:node")};
    var old = Extensions.itemsFilter;
    Extensions.itemsFilter = c -> filter[0];
    JFrame f = null;
    try {
      JComponent section = edt(() -> Extensions.rackSection(ctx(t.editor), rack, () -> {}));
      f =
          edt(
              () -> {
                JFrame fr = new JFrame("rack");
                fr.setContentPane(section);
                fr.setSize(900, 800);
                fr.setVisible(true);
                return fr;
              });
      RackPanel rp = edt(() -> find(section, null, RackPanel.class));
      eventually(() -> edt(() -> rp.occupants().size()), n -> n == 3);
      JCheckBox hl = edt(() -> find(section, "rackHighlight", JCheckBox.class));
      JLabel count = edt(() -> find(section, "rackHighlightCount", JLabel.class));
      assertThat(edt(rp::highlight)).isNull();
      GuiActionRunner.execute(
          () -> {
            hl.doClick();
            return null;
          });
      assertThat(eventually(() -> edt(rp::highlight), h -> h != null))
          .containsExactlyInAnyOrder(web.id(), db.id());
      assertThat(edt(count::getText)).isEqualTo("2 of 3 match the Items filter");
      assertThat(edt(() -> rp.dimmed(ups))).isTrue();
      assertThat(edt(() -> rp.dimmed(web))).isFalse();
      // it paints (no exception) with the highlight on
      assertThat(edt(rp::toImage)).isNotNull();
      // an empty Items filter: nothing to highlight
      filter[0] = FilterSpec.empty("items");
      GuiActionRunner.execute(
          () -> {
            hl.doClick();
            hl.doClick();
            return null;
          });
      assertThat(eventually(() -> edt(count::getText), s -> s.contains("no filter")))
          .isEqualTo("The Items list has no filter.");
      assertThat(edt(rp::highlight)).isNull();
      // off: normal drawing
      GuiActionRunner.execute(
          () -> {
            hl.doClick();
            return null;
          });
      assertThat(edt(hl::isSelected)).isFalse();
      assertThat(edt(rp::highlight)).isNull();
      assertThat(edt(() -> rp.dimmed(ups))).isFalse();
    } finally {
      Extensions.itemsFilter = old;
      if (f != null) {
        JFrame fr = f;
        GuiActionRunner.execute(
            () -> {
              fr.dispose();
              return null;
            });
      }
    }
  }
}
