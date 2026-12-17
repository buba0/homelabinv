package dev.homelabinv.core.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.testing.TestDb;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FILTERS.md 8.6: a superseded query is cancelled with Statement.cancel; the pool stays fine. */
class QueryCancelIT {
  static TestDb t;

  @BeforeAll
  static void start() {
    t = TestDb.fresh("querycancel");
  }

  @AfterAll
  static void stop() {
    if (t != null) {
      t.close();
    }
  }

  @Test
  void aSlowQueryIsCancelledAndTheNextQueriesWork() throws Exception {
    QueryCancel q = new QueryCancel();
    long t0 = System.nanoTime();
    CompletableFuture<Object> slow =
        CompletableFuture.supplyAsync(
            () -> {
              try {
                return q.run(
                    () ->
                        t.db
                            .jdbi()
                            .withHandle(
                                h -> h.createQuery("SELECT SLEEP(20)").mapTo(Integer.class).one()));
              } catch (Exception e) {
                return e;
              }
            });
    // wait until it really runs, then cancel it from this thread
    long end = System.currentTimeMillis() + 10_000;
    while (sleeping() == 0 && System.currentTimeMillis() < end) {
      Thread.sleep(50);
    }
    assertThat(sleeping()).isEqualTo(1);
    q.cancel();
    Object r = slow.get(5, TimeUnit.SECONDS);
    long ms = (System.nanoTime() - t0) / 1_000_000;
    assertThat(ms).as("cancelled long before SLEEP(20) ends").isLessThan(10_000);
    // MySQL either fails the statement or makes SLEEP return 1 at once; both are fine
    if (r instanceof Throwable e) {
      assertThat(QueryCancel.isCancel(e)).as(e.toString()).isTrue();
    } else {
      assertThat(r).isEqualTo(1);
    }
    assertThat(sleeping()).isZero();
    // the pool's connections are fine: a late KILL must not hit the next statements
    for (int i = 0; i < 30; i++) {
      int n = i;
      assertThat(
              (int)
                  t.db
                      .jdbi()
                      .withHandle(
                          h -> h.createQuery("SELECT :n").bind("n", n).mapTo(Integer.class).one()))
          .isEqualTo(n);
    }
    // later work of a cancelled token fails before it reaches the database
    assertThatThrownBy(() -> q.run(() -> 1)).isInstanceOf(QueryCancel.Cancelled.class);
    assertThatThrownBy(
            () -> {
              QueryCancel late = new QueryCancel();
              late.run(
                  () -> {
                    late.cancel();
                    return t.db
                        .jdbi()
                        .withHandle(h -> h.createQuery("SELECT 1").mapTo(Integer.class).one());
                  });
            })
        .satisfies(e -> assertThat(QueryCancel.isCancel(e)).isTrue());
    // a token that was never cancelled changes nothing
    Integer seven =
        new QueryCancel()
            .run(
                () ->
                    t.db
                        .jdbi()
                        .withHandle(h -> h.createQuery("SELECT 7").mapTo(Integer.class).one()));
    assertThat(seven).isEqualTo(7);
  }

  /** Statements of the app account sleeping now. */
  static int sleeping() {
    return t.db
        .jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT COUNT(*) FROM information_schema.processlist"
                            + " WHERE info LIKE 'SELECT SLEEP(20)%'")
                    .mapTo(Integer.class)
                    .one());
  }
}
