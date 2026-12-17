package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** LABEL-REASSIGN 10.2: two reassignments at once stay consistent and don't deadlock. */
class TagServiceConcurrencyIT {
  @Test
  void sameCodeTwiceAtOnceOneWinsAndOppositeOrderDoesNotDeadlock() throws Exception {
    try (TestDb t = TestDb.fresh("tagsconc")) {
      ItemService items = new ItemService(t.db);
      TagService tags = new TagService(t.db);
      Location home =
          new LocationService(t.db)
              .create(
                  t.editor,
                  new LocationInput(
                      "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
      List<Item> made = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        Map<String, Object> f = new HashMap<>();
        f.put("name", "Conc " + i);
        f.put("category", "Tool");
        f.put("location_id", home.id());
        made.add(items.create(t.editor, f, Map.of(), List.of()));
      }
      ExecutorService ex = Executors.newFixedThreadPool(2);
      // the same code to two different items at once
      CountDownLatch go = new CountDownLatch(1);
      String x = made.get(0).assetTag();
      Future<Object> f1 =
          ex.submit(
              () ->
                  attempt(
                      go,
                      () -> tags.reassign(t.editor, ReassignRequest.move(x, made.get(1).id()))));
      Future<Object> f2 =
          ex.submit(
              () ->
                  attempt(
                      go,
                      () -> tags.reassign(t.editor, ReassignRequest.move(x, made.get(2).id()))));
      go.countDown();
      Object r1 = f1.get(30, TimeUnit.SECONDS);
      Object r2 = f2.get(30, TimeUnit.SECONDS);
      long ok =
          List.of(r1, r2).stream().filter(r -> r instanceof TagService.ReassignResult).count();
      assertThat(ok).as("exactly one wins").isEqualTo(1);
      assertThat(List.of(r1, r2))
          .anySatisfy(
              r ->
                  assertThat(r)
                      .isInstanceOfAny(
                          ConflictException.class,
                          StaleDataException.class,
                          ValidationException.class));
      TagServiceIT.t = t;
      TagServiceIT.assertInvariants();

      // A↔B and B↔A swaps at once lock in the same order: both finish (one may conflict)
      Item a = made.get(3);
      Item b = items.get(made.get(1).id());
      CountDownLatch go2 = new CountDownLatch(1);
      Future<Object> s1 =
          ex.submit(
              () ->
                  attempt(
                      go2,
                      () ->
                          tags.reassign(
                              t.editor, ReassignRequest.swap(a.assetTag(), b.id(), true))));
      Future<Object> s2 =
          ex.submit(
              () ->
                  attempt(
                      go2,
                      () ->
                          tags.reassign(
                              t.editor, ReassignRequest.swap(b.assetTag(), a.id(), true))));
      go2.countDown();
      assertThat(s1.get(30, TimeUnit.SECONDS)).isNotNull();
      assertThat(s2.get(30, TimeUnit.SECONDS)).isNotNull();
      TagServiceIT.assertInvariants();
      ex.shutdownNow();
    }
  }

  interface Call {
    Object run() throws Exception;
  }

  static Object attempt(CountDownLatch go, Call c) throws Exception {
    go.await();
    try {
      return c.run();
    } catch (ConflictException | StaleDataException | ValidationException e) {
      return e;
    }
  }
}
