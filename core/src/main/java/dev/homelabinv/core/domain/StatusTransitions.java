package dev.homelabinv.core.domain;

import static dev.homelabinv.core.domain.Status.DEPLOYED;
import static dev.homelabinv.core.domain.Status.DISPOSED;
import static dev.homelabinv.core.domain.Status.FOR_SALE;
import static dev.homelabinv.core.domain.Status.IN_REPAIR;
import static dev.homelabinv.core.domain.Status.IN_STOCK;
import static dev.homelabinv.core.domain.Status.LENT_OUT;
import static dev.homelabinv.core.domain.Status.LOST;
import static dev.homelabinv.core.domain.Status.ORDERED;
import static dev.homelabinv.core.domain.Status.RECEIVED;
import static dev.homelabinv.core.domain.Status.RETIRED;
import static dev.homelabinv.core.domain.Status.RMA;
import static dev.homelabinv.core.domain.Status.SOLD;
import static dev.homelabinv.core.domain.Status.SPARE;
import static dev.homelabinv.core.domain.Status.TESTING;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** The status state machine (SPEC 5.2) and the consumable subset (5.5). */
public final class StatusTransitions {
  private static final Map<Status, Set<Status>> ALLOWED = new EnumMap<>(Status.class);

  /** Consumables only use these (SPEC 5.5). */
  public static final Set<Status> CONSUMABLE =
      Collections.unmodifiableSet(EnumSet.of(IN_STOCK, RETIRED, DISPOSED));

  static {
    ALLOWED.put(ORDERED, EnumSet.of(RECEIVED, LOST));
    ALLOWED.put(RECEIVED, EnumSet.of(TESTING, IN_STOCK, DEPLOYED, SPARE, RMA));
    ALLOWED.put(TESTING, EnumSet.of(IN_STOCK, SPARE, DEPLOYED, IN_REPAIR, RMA, FOR_SALE, DISPOSED));
    ALLOWED.put(
        IN_STOCK,
        EnumSet.of(
            DEPLOYED, SPARE, TESTING, LENT_OUT, IN_REPAIR, FOR_SALE, RETIRED, DISPOSED, LOST));
    ALLOWED.put(SPARE, EnumSet.of(DEPLOYED, IN_STOCK, TESTING, LENT_OUT, FOR_SALE, RETIRED, LOST));
    ALLOWED.put(DEPLOYED, EnumSet.of(IN_STOCK, SPARE, IN_REPAIR, RMA, RETIRED, LOST));
    ALLOWED.put(
        IN_REPAIR, EnumSet.of(TESTING, IN_STOCK, SPARE, DEPLOYED, RETIRED, FOR_SALE, DISPOSED));
    ALLOWED.put(RMA, EnumSet.of(RECEIVED, IN_STOCK, DISPOSED, LOST));
    ALLOWED.put(LENT_OUT, EnumSet.of(IN_STOCK, SPARE, DEPLOYED, LOST));
    ALLOWED.put(RETIRED, EnumSet.of(IN_STOCK, FOR_SALE, SOLD, DISPOSED));
    ALLOWED.put(FOR_SALE, EnumSet.of(SOLD, IN_STOCK, RETIRED, DISPOSED));
    ALLOWED.put(SOLD, EnumSet.noneOf(Status.class));
    ALLOWED.put(DISPOSED, EnumSet.noneOf(Status.class));
    ALLOWED.put(LOST, EnumSet.of(IN_STOCK, DISPOSED));
  }

  private StatusTransitions() {}

  /** Targets allowed from {@code from} without an admin override. */
  public static Set<Status> allowed(Status from) {
    return Collections.unmodifiableSet(ALLOWED.get(from));
  }

  /** Targets for an item: consumables are limited to in_stock / retired / disposed. */
  public static Set<Status> allowed(Status from, boolean consumable) {
    Set<Status> s = EnumSet.noneOf(Status.class);
    s.addAll(ALLOWED.get(from));
    if (consumable) {
      s.retainAll(CONSUMABLE);
    }
    return s;
  }

  public static boolean isAllowed(Status from, Status to) {
    return ALLOWED.get(from).contains(to);
  }
}
