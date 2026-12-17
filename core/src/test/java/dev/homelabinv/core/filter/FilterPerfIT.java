package dev.homelabinv.core.filter;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.testing.TestDb;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * FILTERS.md 8.6, run by hand: {@code HLINV_PERF=1 ./gradlew :core:test --tests '*FilterPerfIT'}.
 * 50 000 items in 4 sites × 5 rooms × 5 racks; prints median page and count times per filter.
 */
class FilterPerfIT {
  static final String[] FILTERS = {
    "",
    "status:deployed",
    "loc:S1 cat:\"Server\"",
    "warranty:next90d",
    "status:deployed,spare cond:good loc:S2 -cat:\"Server\" name:node added:last30d",
    "seen:>180d",
    "seen:>180d OR (seen:none added:>180d)",
    "out:yes",
    "label:needed",
    "has:notes",
    "node 42",
    "status:deployed cond:good loc:S1 cat:\"Server\" -status:sold added:last365d name:node"
        + " model:x qty:1 archived:no",
  };

  @Test
  void fiftyThousandItems() {
    assumeTrue(System.getenv("HLINV_PERF") != null, "set HLINV_PERF=1 to run");
    try (TestDb t = TestDb.fresh("perf")) {
      t.db.useTransaction(
          h -> {
            List<UUID> cats =
                h.createQuery("SELECT id FROM categories ORDER BY name LIMIT 6")
                    .mapTo(UUID.class)
                    .list();
            List<UUID> racks = new ArrayList<>();
            for (int s = 1; s <= 4; s++) {
              UUID site = UUID.randomUUID();
              h.createUpdate(
                      "INSERT INTO locations (id, name, short_code, code, type, path, depth)"
                          + " VALUES (:i, :n, :c, :c, 'site', CONCAT('/', LOWER(HEX(:i)), '/'), 0)")
                  .bind("i", site)
                  .bind("n", "Site " + s)
                  .bind("c", "S" + s)
                  .execute();
              for (int r = 1; r <= 5; r++) {
                for (int k = 1; k <= 5; k++) {
                  UUID rack = UUID.randomUUID();
                  String code = "S" + s + "-R" + r + "-K" + k;
                  h.createUpdate(
                          "INSERT INTO locations (id, name, short_code, code, type, parent_id, path,"
                              + " depth, rack_units) VALUES (:i, :n, :sc, :c, 'rack', :p,"
                              + " CONCAT('/', LOWER(HEX(:p)), '/', LOWER(HEX(:i)), '/'), 1, 42)")
                      .bind("i", rack)
                      .bind("n", "Rack " + code)
                      .bind("sc", "R" + r + "K" + k)
                      .bind("c", code)
                      .bind("p", site)
                      .execute();
                  racks.add(rack);
                }
              }
            }
            h.execute("SET SESSION cte_max_recursion_depth = 100000");
            for (int i = 0; i < racks.size(); i++) {
              h.createUpdate(
                      "INSERT INTO items (id, asset_tag, name, category_id, model, status,"
                          + " item_condition, location_id, created_at)"
                          + " WITH RECURSIVE n(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM n"
                          + " WHERE x < 500)"
                          + " SELECT UUID_TO_BIN(UUID()), CONCAT('HL-', LPAD(:base + x, 6, '0')),"
                          + " CONCAT('node ', :base + x), ELT(1 + MOD(x, :nc), :c0, :c1, :c2, :c3,"
                          + " :c4, :c5), CONCAT('model x', MOD(x, 50)),"
                          + " ELT(1 + MOD(x, 5), 'deployed', 'spare', 'in_stock', 'in_repair',"
                          + " 'sold'), ELT(1 + MOD(x, 3), 'good', 'worn', 'faulty'), :rack,"
                          + " UTC_TIMESTAMP(6) - INTERVAL MOD(x, 700) DAY FROM n")
                  .bind("base", i * 500)
                  .bind("nc", cats.size())
                  .bind("c0", cats.get(0))
                  .bind("c1", cats.get(1 % cats.size()))
                  .bind("c2", cats.get(2 % cats.size()))
                  .bind("c3", cats.get(3 % cats.size()))
                  .bind("c4", cats.get(4 % cats.size()))
                  .bind("c5", cats.get(5 % cats.size()))
                  .bind("rack", racks.get(i))
                  .execute();
            }
            h.execute("ANALYZE TABLE items, locations, categories");
          });
      SearchService s = new SearchService(t.db);
      System.out.println("PERF items=" + s.count("archived:yes"));
      for (String f : FILTERS) {
        FilterSpec spec = s.parse(f);
        long[] page = new long[7];
        long[] count = new long[7];
        for (int k = 0; k < 7; k++) {
          long a = System.nanoTime();
          s.page(spec, Sort.parse("name"), null, 200);
          long b = System.nanoTime();
          s.count(spec);
          long c = System.nanoTime();
          page[k] = (b - a) / 1_000_000;
          count[k] = (c - b) / 1_000_000;
        }
        java.util.Arrays.sort(page);
        java.util.Arrays.sort(count);
        System.out.printf(
            "PERF page=%4d ms count=%4d ms rows=%6d  %s%n", page[3], count[3], s.count(spec), f);
      }
    }
  }
}
