package dev.homelabinv.desktop.components;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.filter.Cmp;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.testing.TestDb;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * FILTERS.md 8.6: when a newer filter starts, the Items list's running statement is cancelled
 * (Statement.cancel), not left to finish; the newer one still loads. The "slow query" is a real one
 * kept waiting by a table lock held from another connection.
 */
class PagedItemTableModelCancelTest {
  static TestDb t;

  @BeforeAll
  static void start() {
    t = TestDb.fresh("pagedcancel");
    ItemService s = new ItemService(t.db);
    java.util.UUID tool =
        new dev.homelabinv.core.service.CategoryService(t.db)
            .list().stream().filter(c -> c.name().equals("Tool")).findFirst().orElseThrow().id();
    var site =
        new dev.homelabinv.core.service.LocationService(t.db)
            .create(
                t.editor,
                new dev.homelabinv.core.service.LocationService.LocationInput(
                    "Lab",
                    "LAB",
                    dev.homelabinv.core.domain.LocationType.SITE,
                    null,
                    null,
                    null,
                    null,
                    false,
                    null));
    for (String n : List.of("alpha one", "bravo two")) {
      s.create(
          t.editor,
          Map.of("name", n, "category_id", tool, "location_id", site.id()),
          Map.of(),
          List.of());
    }
  }

  @AfterAll
  static void stop() {
    if (t != null) {
      t.close();
    }
  }

  static FilterSpec named(String w) {
    return FilterSpec.of("items", Cond.of("name", Cmp.CONTAINS, w));
  }

  @Test
  void aNewerFilterCancelsTheRunningQuery() throws Exception {
    PagedItemTableModel m = new PagedItemTableModel(new SearchService(t.db));
    List<Throwable> errors = new CopyOnWriteArrayList<>();
    m.onError(errors::add);
    SwingUtilities.invokeAndWait(() -> m.load(FilterSpec.empty("items"), Sort.parse("name")));
    eventually(() -> rows(m).size(), n -> n == 2);
    String url = TestDb.rootUrl().replace("/?", "/" + t.name + "?");
    try (Connection root =
            DriverManager.getConnection(url, "root", TestDb.container().getPassword());
        Statement st = root.createStatement()) {
      st.execute("LOCK TABLES items WRITE");
      try {
        SwingUtilities.invokeAndWait(() -> m.load(named("alpha"), Sort.parse("name")));
        long alpha = eventually(() -> waiting(st), ids -> ids.size() == 1).get(0);
        SwingUtilities.invokeAndWait(() -> m.load(named("bravo"), Sort.parse("name")));
        // the alpha query is killed while the lock is still held; bravo's waits instead
        List<Long> now =
            eventually(() -> waiting(st), ids -> !ids.contains(alpha) && ids.size() == 1);
        assertThat(now).doesNotContain(alpha).hasSize(1);
      } finally {
        st.execute("UNLOCK TABLES");
      }
    }
    assertThat(eventually(() -> rows(m), r -> r.equals(List.of("bravo two"))))
        .containsExactly("bravo two");
    assertThat(errors).as("a cancelled query is not an error").isEmpty();
    // and the list goes on working
    SwingUtilities.invokeAndWait(() -> m.load(FilterSpec.empty("items"), Sort.parse("name")));
    assertThat(eventually(() -> rows(m).size(), n -> n == 2)).isEqualTo(2);
    assertThat(errors).isEmpty();
  }

  /** Connection ids of the app's statements waiting for the lock. */
  static List<Long> waiting(Statement st) {
    List<Long> out = new ArrayList<>();
    try (ResultSet rs =
        st.executeQuery(
            "SELECT id FROM information_schema.processlist WHERE user = 'homelabinv_app'"
                + " AND state LIKE 'Waiting for table%'")) {
      while (rs.next()) {
        out.add(rs.getLong(1));
      }
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException(e);
    }
    return out;
  }

  static List<String> rows(PagedItemTableModel m) {
    List<String> out = new ArrayList<>();
    try {
      SwingUtilities.invokeAndWait(() -> m.rows().forEach(r -> out.add(r.item().name())));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    return out;
  }

  static <T> T eventually(Supplier<T> s, Predicate<T> ok) throws InterruptedException {
    long end = System.currentTimeMillis() + 20_000;
    T v = s.get();
    while (!ok.test(v) && System.currentTimeMillis() < end) {
      Thread.sleep(100);
      v = s.get();
    }
    return v;
  }
}
