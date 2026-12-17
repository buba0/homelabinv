package dev.homelabinv.desktop.screens;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.util.UiState;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.AbstractButton;
import javax.swing.JFrame;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FILTERS.md 7.1 on Locations: type a filter → rows, a quick chip, the last filter restored. */
class LocationsFilterGuiTest {
  static TestDb t;
  static Location rackA;
  static Location rackB;

  @BeforeAll
  static void start() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display: GUI test skipped");
    UiState.useFile(Files.createTempDirectory("locfilter").resolve("ui-state.json"));
    t = TestDb.fresh("locfiltergui");
    LocationService ls = new LocationService(t.db);
    Location site = ls.create(t.editor, loc("Lab", "LAB", LocationType.SITE, null));
    rackA = ls.create(t.editor, loc("Rack A", "RACKA", LocationType.RACK, site.id()));
    rackB = ls.create(t.editor, loc("Rack B", "RACKB", LocationType.RACK, site.id()));
    ls.create(t.editor, loc("Shelf 1", "SH1", LocationType.SHELF, rackA.id()));
    t.sql(
        "UPDATE locations SET photo_id = UNHEX(REPLACE(UUID(), '-', '')) WHERE short_code = 'RACKB'");
  }

  @AfterAll
  static void stop() {
    if (t != null) {
      t.close();
    }
  }

  static LocationInput loc(String name, String code, LocationType type, UUID parent) {
    return new LocationInput(
        name, code, type, parent, type == LocationType.RACK ? 42 : null, null, null, false, null);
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
      if (name.equals(k.getName()) && type.isInstance(k)) {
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

  LocationsScreen open(JFrame[] holder) throws InterruptedException {
    LocationsScreen s = edt(() -> new LocationsScreen(ctx(t.editor), l -> {}, () -> {}));
    holder[0] =
        edt(
            () -> {
              JFrame f = new JFrame("locations");
              f.setContentPane(s.component());
              f.setSize(1100, 700);
              f.setVisible(true);
              s.open(null);
              return f;
            });
    eventually(() -> edt(s::shown), n -> n > 0);
    return s;
  }

  @Test
  void typeAFilterUseAQuickChipAndComeBackToIt() throws Exception {
    new ViewService(t.db).saveLastState(t.editor, "locations", "{}");
    JFrame[] f = new JFrame[1];
    LocationsScreen s = open(f);
    try {
      assertThat(edt(s::shownCodes)).hasSize(4);
      // type a filter, Enter
      edt(
          () -> {
            s.filterBar().textField().setText("type:rack");
            s.filterBar().commit();
            return null;
          });
      assertThat(eventually(() -> edt(s::shownCodes), c -> c.size() == 2))
          .containsExactly(rackA.code(), rackB.code());
      assertThat(edt(() -> s.filterBar().chipLabels())).hasSize(1);
      assertThat(edt(() -> s.filterBar().countText())).contains("2 of 4 locations");
      // the "Has photo" quick chip applies at once
      AbstractButton photo =
          eventually(
              () ->
                  edt(
                      () ->
                          find((Container) s.component(), "quick:has_photo", AbstractButton.class)),
              java.util.Objects::nonNull);
      edt(
          () -> {
            photo.doClick();
            return null;
          });
      assertThat(eventually(() -> edt(s::shownCodes), c -> c.size() == 1))
          .containsExactly(rackB.code());
      // plain words
      edt(
          () -> {
            s.filterBar().clearAll();
            s.filterBar().textField().setText("shelf");
            s.filterBar().commit();
            return null;
          });
      assertThat(
              eventually(() -> edt(s::shownCodes), c -> c.size() == 1 && c.get(0).endsWith("SH1")))
          .hasSize(1);
      edt(
          () -> {
            s.filterBar().setSpec(FilterSpec.empty("locations"));
            s.filterBar().typeAndCommit("parent:LAB");
            return null;
          });
      List<String> inside = eventually(() -> edt(s::shownCodes), c -> c.size() == 3);
      assertThat(inside).hasSize(3).allSatisfy(c -> assertThat(c).startsWith("LAB-"));
      // the last filter is remembered per user and screen (7.3)
      eventually(
          () -> new ViewService(t.db).lastState(t.editor, "locations").orElse(""),
          j -> j.contains("parent"));
    } finally {
      edt(
          () -> {
            f[0].dispose();
            return null;
          });
    }
    JFrame[] g = new JFrame[1];
    LocationsScreen again = open(g);
    try {
      assertThat(eventually(() -> edt(again::shownCodes), c -> c.size() == 3)).hasSize(3);
      assertThat(edt(() -> again.filterBar().chipLabels())).hasSize(1);
    } finally {
      edt(
          () -> {
            g[0].dispose();
            return null;
          });
    }
  }

  /** FILTERS 7.3: the open view comes back with the last state on another list too. */
  @Test
  void theOpenViewComesBack() throws Exception {
    ViewService vs = new ViewService(t.db);
    vs.saveLastState(t.editor, "locations", "{}");
    ViewService.View v =
        vs.save(
            t.editor,
            new ViewService.Input(
                null,
                0,
                "locations",
                "Racks only",
                new dev.homelabinv.core.filter.ListFilterService(t.db)
                    .parse("locations", "type:rack"),
                null,
                null,
                null,
                false,
                false,
                false,
                null,
                false));
    JFrame[] f = new JFrame[1];
    LocationsScreen s = open(f);
    try {
      edt(
          () -> {
            s.filterBar().host().openView(v);
            return null;
          });
      assertThat(eventually(() -> edt(s::shownCodes), c -> c.size() == 2)).hasSize(2);
      eventually(
          () -> vs.lastState(t.editor, "locations").orElse(""), j -> j.contains(v.id().toString()));
    } finally {
      edt(
          () -> {
            f[0].dispose();
            return null;
          });
    }
    JFrame[] g = new JFrame[1];
    LocationsScreen again = open(g);
    try {
      ViewService.View back =
          eventually(() -> edt(() -> again.filterBar().host().openView()), x -> x != null);
      assertThat(back.id()).isEqualTo(v.id());
      assertThat(eventually(() -> edt(again::shownCodes), c -> c.size() == 2)).hasSize(2);
    } finally {
      edt(
          () -> {
            again.filterBar().clearAll();
            g[0].dispose();
            return null;
          });
      vs.delete(t.editor, v.id());
    }
  }
}
