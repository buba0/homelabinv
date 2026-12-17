package dev.homelabinv.desktop.dialogs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackNumbering;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** New Location dialog type choices with streets (V13, SPEC 4.1). */
class LocationDialogTypesTest {
  static Location loc(LocationType t) {
    return new Location(
        UUID.randomUUID(),
        "x",
        "XX",
        "XX",
        t,
        null,
        "/",
        0,
        null,
        RackNumbering.BOTTOM_UP,
        null,
        false,
        null,
        null,
        0,
        null);
  }

  @Test
  void topLevelOffersStreetAndSite() {
    assertThat(LocationDialog.typesFor(null))
        .containsExactly(LocationType.STREET, LocationType.SITE);
    assertThat(LocationDialog.guessType(null)).isEqualTo(LocationType.SITE);
  }

  @Test
  void underAStreetOffersAddressesFirst() {
    assertThat(LocationDialog.typesFor(loc(LocationType.STREET)))
        .containsExactly(LocationType.SITE, LocationType.OTHER);
    assertThat(LocationDialog.guessType(LocationType.STREET)).isEqualTo(LocationType.SITE);
  }

  @Test
  void underAnAddressSeveralBuildingsAsBefore() {
    assertThat(LocationDialog.typesFor(loc(LocationType.SITE)))
        .contains(LocationType.BUILDING, LocationType.ROOM, LocationType.RACK)
        .doesNotContain(LocationType.STREET, LocationType.SITE);
    assertThat(LocationDialog.guessType(LocationType.SITE)).isEqualTo(LocationType.ROOM);
  }
}
