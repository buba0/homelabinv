package dev.homelabinv.core.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** SPEC 16.3: every from → to pair checked against the table in 5.2 (written out again here). */
class StatusTransitionsTest {
  /** The 5.2 table, copied from the spec text, independent of the production table. */
  static Map<Status, Set<Status>> spec() {
    Map<Status, Set<Status>> m = new EnumMap<>(Status.class);
    m.put(Status.ORDERED, parse("received, lost"));
    m.put(Status.RECEIVED, parse("testing, in_stock, deployed, spare, rma"));
    m.put(Status.TESTING, parse("in_stock, spare, deployed, in_repair, rma, for_sale, disposed"));
    m.put(
        Status.IN_STOCK,
        parse("deployed, spare, testing, lent_out, in_repair, for_sale, retired, disposed, lost"));
    m.put(Status.SPARE, parse("deployed, in_stock, testing, lent_out, for_sale, retired, lost"));
    m.put(Status.DEPLOYED, parse("in_stock, spare, in_repair, rma, retired, lost"));
    m.put(
        Status.IN_REPAIR, parse("testing, in_stock, spare, deployed, retired, for_sale, disposed"));
    m.put(Status.RMA, parse("received, in_stock, disposed, lost"));
    m.put(Status.LENT_OUT, parse("in_stock, spare, deployed, lost"));
    m.put(Status.RETIRED, parse("in_stock, for_sale, sold, disposed"));
    m.put(Status.FOR_SALE, parse("sold, in_stock, retired, disposed"));
    m.put(Status.SOLD, EnumSet.noneOf(Status.class));
    m.put(Status.DISPOSED, EnumSet.noneOf(Status.class));
    m.put(Status.LOST, parse("in_stock, disposed"));
    return m;
  }

  static Set<Status> parse(String list) {
    Set<Status> s = EnumSet.noneOf(Status.class);
    for (String p : list.split(",\\s*")) {
      s.add(Status.parse(p));
    }
    return s;
  }

  @Test
  void everyPairMatchesSpec() {
    Map<Status, Set<Status>> spec = spec();
    int checked = 0;
    for (Status from : Status.values()) {
      for (Status to : Status.values()) {
        assertThat(StatusTransitions.isAllowed(from, to))
            .as("%s → %s", from, to)
            .isEqualTo(spec.get(from).contains(to));
        checked++;
      }
    }
    assertThat(checked).isEqualTo(14 * 14);
  }

  @Test
  void consumablesOnlyUseThreeStatuses() {
    assertThat(StatusTransitions.allowed(Status.IN_STOCK, true))
        .containsExactlyInAnyOrder(Status.RETIRED, Status.DISPOSED);
    assertThat(StatusTransitions.allowed(Status.RETIRED, true))
        .containsExactlyInAnyOrder(Status.IN_STOCK, Status.DISPOSED);
    assertThat(StatusTransitions.allowed(Status.DISPOSED, true)).isEmpty();
  }

  @Test
  void archivedStatuses() {
    assertThat(EnumSet.allOf(Status.class).stream().filter(Status::archived))
        .containsExactlyInAnyOrder(Status.SOLD, Status.DISPOSED, Status.LOST);
    assertThat(Status.LOST.owned()).isFalse();
    assertThat(Status.RETIRED.owned()).isTrue();
  }
}
