package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Streets above addresses (V13, DECISIONS.md): Elm → Elm 10A → Dom and Garaż, with rooms and racks
 * below each building as before.
 */
class LocationStreetsIT {
  static TestDb t;
  static LocationService ls;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("streets");
    ls = new LocationService(t.db);
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static LocationInput in(String name, String sc, LocationType type, Location parent) {
    return new LocationInput(
        name, sc, type, parent == null ? null : parent.id(), null, null, null, false, null);
  }

  static Location add(String name, String sc, LocationType type, Location parent) {
    return ls.create(t.editor, in(name, sc, type, parent));
  }

  @Test
  void streetAddressAndSeveralBuildings() {
    Location street =
        ls.create(
            t.editor,
            new LocationInput(
                "Elm", "ELM", LocationType.STREET, null, null, null, "Elm, Warszawa", false, null));
    Location address =
        ls.create(
            t.editor,
            new LocationInput(
                "Elm 10A",
                "10A",
                LocationType.SITE,
                street.id(),
                null,
                null,
                "Elm 10A, 00-001 Warszawa",
                false,
                null));
    Location dom = add("Dom", "DOM", LocationType.BUILDING, address);
    Location garage = add("Garaż", "GAR", LocationType.BUILDING, address);
    Location room = add("Piwnica", "PWN", LocationType.ROOM, dom);
    Location rack =
        ls.create(
            t.editor,
            new LocationInput(
                "Rack A", "RACKA", LocationType.RACK, room.id(), 24, null, null, false, null));
    Location shelf =
        add("Regał", "REG", LocationType.SHELF, add("Warsztat", "WRS", LocationType.ROOM, garage));

    assertThat(street.type()).isEqualTo(LocationType.STREET);
    assertThat(street.address()).isEqualTo("Elm, Warszawa");
    assertThat(street.depth()).isZero();
    assertThat(address.type()).isEqualTo(LocationType.SITE);
    assertThat(address.address()).isEqualTo("Elm 10A, 00-001 Warszawa");
    assertThat(address.code()).isEqualTo("ELM-10A");
    assertThat(dom.code()).isEqualTo("ELM-10A-DOM");
    assertThat(garage.code()).isEqualTo("ELM-10A-GAR");
    assertThat(rack.code()).isEqualTo("ELM-10A-DOM-PWN-RACKA");
    assertThat(rack.depth()).isEqualTo(4);
    assertThat(shelf.code()).isEqualTo("ELM-10A-GAR-WRS-REG");
    assertThat(ls.children(address.id()))
        .extracting(Location::name)
        .containsExactly("Dom", "Garaż");
    assertThat(ls.breadcrumb(rack.id()))
        .extracting(Location::name)
        .containsExactly("Elm", "Elm 10A", "Dom", "Piwnica", "Rack A");

    // stored for schema-12 clients as a site with kind = 'street'
    assertThat(
            t.count(
                "SELECT COUNT(*) FROM locations WHERE code = 'ELM' AND type = 'site'"
                    + " AND kind = 'street'"))
        .isEqualTo(1);
    assertThat(t.count("SELECT COUNT(*) FROM locations WHERE code = 'ELM-10A' AND kind IS NULL"))
        .isEqualTo(1);
    assertThat(ls.byCode("elm-10a-dom").id()).isEqualTo(dom.id());

    // editing keeps the street a street (the update writes kind too)
    Location renamed =
        ls.update(
            t.editor,
            street.id(),
            street.version(),
            new LocationInput(
                "ul. Elm", "ELM", null, null, null, null, street.address(), false, null));
    assertThat(renamed.type()).isEqualTo(LocationType.STREET);
    assertThat(renamed.name()).isEqualTo("ul. Elm");
  }

  @Test
  void parentTypeRules() {
    Location street = add("Senatorska", "SEN", LocationType.STREET, null);
    Location home = add("Home", "HOMEX", LocationType.SITE, null); // a site still works top level

    // a street only at the top level
    assertThatThrownBy(() -> add("Side", "SIDE", LocationType.STREET, street))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("top level");
    assertThatThrownBy(() -> add("Side", "SIDE", LocationType.STREET, home))
        .isInstanceOf(ValidationException.class);
    // buildings, rooms, racks and vehicles go under an address, not straight under the street
    for (LocationType ty :
        List.of(
            LocationType.BUILDING, LocationType.ROOM, LocationType.RACK, LocationType.VEHICLE)) {
      assertThatThrownBy(() -> add("X " + ty, "X" + ty.ordinal() + "A", ty, street))
          .isInstanceOf(ValidationException.class)
          .satisfies(
              e ->
                  assertThat(((ValidationException) e).code())
                      .isEqualTo("location_parent_type_invalid"));
    }
    // other is allowed anywhere with a parent
    assertThat(add("Skrzynka", "BOX", LocationType.OTHER, street).code()).isEqualTo("SEN-BOX");
    // a site can't sit in a building
    Location b = add("Main house", "MAIN", LocationType.BUILDING, home);
    assertThatThrownBy(() -> add("Nested", "NST", LocationType.SITE, b))
        .isInstanceOf(ValidationException.class);
    // only top-level types without a parent
    assertThatThrownBy(() -> add("Loose room", "LRM", LocationType.ROOM, null))
        .isInstanceOf(ValidationException.class);

    assertThat(LocationType.allowedUnder(null))
        .containsExactly(LocationType.STREET, LocationType.SITE);
    assertThat(LocationType.allowedUnder(LocationType.STREET))
        .containsExactly(LocationType.SITE, LocationType.OTHER);
    assertThat(LocationType.parse("address")).isEqualTo(LocationType.SITE);
    assertThat(LocationType.parse("street")).isEqualTo(LocationType.STREET);

    // a street can't become a site while it holds addresses (a site can't sit in a site)
    Location addr = add("Senatorska 5", "NR5", LocationType.SITE, street);
    assertThat(addr.code()).isEqualTo("SEN-NR5");
    Location fresh = ls.get(street.id());
    assertThatThrownBy(
            () ->
                ls.update(
                    t.editor,
                    fresh.id(),
                    fresh.version(),
                    in("Senatorska", "SEN", LocationType.SITE, null)))
        .isInstanceOf(ValidationException.class);
    // no address on a building
    Location dom = ls.create(t.editor, in("Dom", "DOM", LocationType.BUILDING, addr));
    Location dom2 =
        ls.update(
            t.editor,
            dom.id(),
            dom.version(),
            new LocationInput(
                "Dom", "DOM", null, addr.id(), null, null, "should be dropped", false, null));
    assertThat(dom2.address()).isNull();
  }

  @Test
  void existingSiteMovesUnderANewStreet() {
    Location site = add("Parents", "PAR", LocationType.SITE, null);
    Location garage = add("Garage", "GAR", LocationType.BUILDING, site);
    Location room = add("Loft", "LOFT", LocationType.ROOM, garage);
    Location street = add("Leśna", "LES", LocationType.STREET, null);

    Location moved = ls.move(t.editor, site.id(), street.id());
    assertThat(moved.code()).isEqualTo("LES-PAR");
    assertThat(moved.depth()).isEqualTo(1);
    assertThat(ls.get(room.id()).code()).isEqualTo("LES-PAR-GAR-LOFT");
    assertThat(ls.get(room.id()).depth()).isEqualTo(3);
    assertThat(ls.get(room.id()).path()).startsWith(street.path());

    // and back to the top level
    Location back = ls.move(t.editor, site.id(), null);
    assertThat(back.code()).isEqualTo("PAR");
    assertThat(ls.get(room.id()).code()).isEqualTo("PAR-GAR-LOFT");

    // a top-level street that still holds an address can't be deleted
    ls.move(t.editor, site.id(), street.id());
    Location st = ls.get(street.id());
    assertThatThrownBy(() -> ls.delete(t.editor, st.id(), st.version(), true))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  void rowsFromAnOlderClientStayReadableAndEditable() {
    Location street = add("Polna", "POL", LocationType.STREET, null);
    // a schema-12 client sees the street as a site and may put a building straight under it
    UUID b = UUID.fromString("0190f000-0000-7000-8000-00000000b001");
    t.sql(
        "INSERT INTO locations (id, name, short_code, code, type, parent_id, path, depth)"
            + " VALUES (UUID_TO_BIN('"
            + b
            + "'), 'Shed', 'SHED', 'POL-SHED', 'building', UUID_TO_BIN('"
            + street.id()
            + "'), CONCAT('"
            + street.path()
            + "', '"
            + LocationService.hex(b)
            + "/'), 1)");
    Location shed = ls.get(b);
    assertThat(shed.type()).isEqualTo(LocationType.BUILDING);
    // renaming it still works (type rules are checked only when the type or parent changes)
    Location renamed =
        ls.update(
            t.editor, b, shed.version(), in("Garden shed", "SHED", LocationType.BUILDING, street));
    assertThat(renamed.name()).isEqualTo("Garden shed");

    // an older client turned a street into a building: kind is left behind and ignored
    t.sql("UPDATE locations SET type = 'building' WHERE code = 'POL'");
    assertThat(ls.get(street.id()).type()).isEqualTo(LocationType.BUILDING);
    t.sql("UPDATE locations SET type = 'site' WHERE code = 'POL'");
    assertThat(ls.get(street.id()).type()).isEqualTo(LocationType.STREET);
  }

  @Test
  void powerReportAndDashboardGroupBySiteNotStreet() {
    Location street = add("Kwiatowa", "KWI", LocationType.STREET, null);
    Location addr = add("Kwiatowa 3", "NR3", LocationType.SITE, street);
    Location dom = add("Dom", "DOM", LocationType.BUILDING, addr);
    Location room = add("Biuro", "BIU", LocationType.ROOM, dom);
    Map<String, Object> f = new HashMap<>();
    f.put("name", "Street server");
    f.put("category", "Server");
    f.put("location_id", room.id());
    f.put("power_draw_w", 77);
    f.put("hostname", "kwi01");
    f.put("status", Status.DEPLOYED);
    Item it = new ItemService(t.db).create(t.editor, f, Map.of(), List.of());
    assertThat(it.locationId()).isEqualTo(room.id());

    var power = new ReportService(t.db).power();
    assertThat(power.rows()).anySatisfy(r -> assertThat(r).contains("site", "KWI-NR3", "77"));
    assertThat(power.rows()).noneSatisfy(r -> assertThat(r).contains("site", "KWI"));
    var value = new ReportService(t.db).value();
    // (the value report only counts items with purchase lines; this one has none)
    assertThat(value.rows()).noneSatisfy(r -> assertThat(r).contains("site", "KWI"));
    var insurance = new ReportService(t.db).insurance();
    assertThat(insurance.rows())
        .anySatisfy(r -> assertThat(r).startsWith("KWI-NR3", it.assetTag()));

    var audits = new DashboardService(t.db).load().audits();
    assertThat(audits).extracting(DashboardService.SiteAudit::site).contains("KWI-NR3");
    assertThat(audits).extracting(DashboardService.SiteAudit::site).doesNotContain("KWI");
  }
}
