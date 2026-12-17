package dev.homelabinv.core.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.HistoryEvent;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.scan.AuditService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LabelDraft;
import dev.homelabinv.core.service.LabelPoolService;
import dev.homelabinv.core.service.LabelPoolService.BatchRequest;
import dev.homelabinv.core.service.LabelPoolService.Label;
import dev.homelabinv.core.service.LoanService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * FILTERS.md 7.1 / 9.2: every list screen's registry against MySQL 8 — a few fields × operators,
 * "including inside", and injection strings that stay values. Date checks use "last 2 days":
 * DATETIME columns are UTC and dates resolve in the display zone (DECISIONS), so "today" is off
 * around midnight.
 */
class ListScreensIT {
  static final String EVIL = "x' OR 1=1 -- %_\\ \"^XA";

  static TestDb t;
  static ListFilterService lists;
  static LabelPoolService pool;
  static Location site;
  static Location room;
  static Location rackA;
  static Location rackB;
  static Location shelf;
  static UUID network;
  static UUID servers;
  static UUID cables = UUID.randomUUID();
  static Item core;
  static Item server;
  static List<String> waiting;
  static String notPrinted;

  @BeforeAll
  static void seed() {
    t = TestDb.fresh("lists");
    lists = new ListFilterService(t.db);
    pool = new LabelPoolService(t.db);
    LocationService ls = new LocationService(t.db);
    site = ls.create(t.editor, loc("Lab", "LAB", LocationType.SITE, null));
    room = ls.create(t.editor, loc("Server room", "SRV", LocationType.ROOM, site.id()));
    rackA = ls.create(t.editor, loc("Rack A", "RACKA", LocationType.RACK, room.id()));
    rackB = ls.create(t.editor, loc("Rack B", "RACKB", LocationType.RACK, room.id()));
    shelf = ls.create(t.editor, loc("Shelf 2", "SH2", LocationType.SHELF, rackA.id()));
    network = UUID.randomUUID();
    servers = UUID.randomUUID();
    t.db.useTransaction(
        h ->
            h.createUpdate(
                    "INSERT INTO categories (id, name, is_consumable) VALUES (:n, 'Network', FALSE),"
                        + " (:s, 'Servers', FALSE), (:c, 'Cables', TRUE)")
                .bind("n", network)
                .bind("s", servers)
                .bind("c", cables)
                .execute());
    core = item("Core switch", network, rackA);
    server = item("Big server", servers, rackB);
    t.sql("UPDATE items SET rack_u_start = 1, rack_u_height = 2 WHERE name = 'Core switch'");
    // labels: three printed (one with a draft), one not printed
    waiting =
        pool.reserve(t.editor, new BatchRequest(3, "HL", 1, null, null, null, "w", true)).codes();
    notPrinted =
        pool.reserve(t.editor, new BatchRequest(1, "HL", 1, null, null, null, "np", false))
            .codes()
            .get(0);
    pool.saveDraft(
        t.editor,
        waiting.get(0),
        LabelDraft.empty()
            .with(LabelDraft.LOCATION, shelf.id())
            .with(LabelDraft.CATEGORY, servers)
            .with(LabelDraft.NOTE, "PoE budget to check"),
        null);
    t.sql(
        "UPDATE tag_pool SET printed_at = UTC_TIMESTAMP(6) - INTERVAL 40 DAY"
            + " WHERE asset_tag = '"
            + waiting.get(2)
            + "'");
    // a loan, overdue
    new LoanService(t.db)
        .lend(
            t.editor,
            new ItemService(t.db).get(core.id()),
            "Alice",
            LocalDate.now().plusDays(5),
            null);
    t.sql("UPDATE loans SET due_on = UTC_DATE() - INTERVAL 3 DAY");
    // an audit of Rack A: the server scanned there (unexpected), a pending label (unused label),
    // the core switch not scanned (missing)
    AuditService audits = new AuditService(t.db);
    var s = audits.start(t.admin, rackA.id(), true);
    audits.scan(t.admin, s.id(), new ItemService(t.db).get(server.id()).assetTag());
    audits.scan(t.admin, s.id(), waiting.get(1));
    audits.finish(t.admin, s.id());
    // print jobs
    t.db.useTransaction(
        h -> {
          UUID printer = h.createQuery("SELECT id FROM printers LIMIT 1").mapTo(UUID.class).one();
          UUID tpl =
              h.createQuery("SELECT id FROM label_templates LIMIT 1").mapTo(UUID.class).one();
          for (String st : List.of("queued", "failed")) {
            h.createUpdate(
                    "INSERT INTO label_jobs (id, printer_id, template_id, target_ids, copies,"
                        + " payload, payload_kind, status, created_by) VALUES (:id, :p, :t,"
                        + " JSON_ARRAY('a'), 1, '', 'zpl', :s, :u)")
                .bind("id", UUID.randomUUID())
                .bind("p", printer)
                .bind("t", tpl)
                .bind("s", st)
                .bind("u", st.equals("failed") ? t.admin.userId() : t.editor.userId())
                .execute();
          }
        });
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

  static Item item(String name, UUID cat, Location where) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category_id", cat);
    f.put("location_id", where.id());
    return new ItemService(t.db).create(t.editor, f, Map.of(), List.of());
  }

  static List<Object> keys(String screen, String text) {
    return lists.keys(screen, lists.parse(screen, text), null, 1000);
  }

  static List<Object> keys(String screen, FilterSpec spec) {
    return lists.keys(screen, spec, null, 1000);
  }

  // ------------------------------------------------------------------ locations

  @Test
  void locations() {
    assertThat(keys("locations", "type:rack")).containsExactly(rackA.id(), rackB.id());
    // parent including inside: everything under the server room
    assertThat(keys("locations", "parent:SRV"))
        .containsExactlyInAnyOrder(rackA.id(), rackB.id(), shelf.id());
    // exactly that parent
    assertThat(keys("locations", "parent=SRV")).containsExactlyInAnyOrder(rackA.id(), rackB.id());
    // "racks with at least 41 free U": Rack A has a 2U switch
    assertThat(keys("locations", "free>=41")).containsExactly(rackB.id());
    assertThat(keys("locations", "free:40")).containsExactly(rackA.id());
    assertThat(keys("locations", "items>=1")).containsExactlyInAnyOrder(rackA.id(), rackB.id());
    assertThat(keys("locations", "total:2")).containsExactlyInAnyOrder(site.id(), room.id());
    assertThat(keys("locations", "no:photo")).hasSize(5);
    assertThat(keys("locations", "created:last2d")).hasSize(5);
    assertThat(keys("locations", "rack"))
        .containsExactly(rackA.id(), shelf.id(), rackB.id()); // LAB-SRV-RACKA-SH2 too
    assertThat(keys("locations", "name:\"" + EVIL + "\"")).isEmpty();
    assertThat(lists.count("locations", FilterSpec.empty("locations"))).isEqualTo(5);
    // sort by an allowed field only
    assertThat(lists.keys("locations", FilterSpec.empty("locations"), "-name", 10).get(0))
        .isEqualTo(shelf.id());
    assertThatThrownBy(
            () -> lists.keys("locations", FilterSpec.empty("locations"), "name; DROP", 10))
        .isInstanceOf(FilterException.class);
    List<Map<String, Object>> rows =
        lists.rows("locations", lists.parse("locations", "code:RACKB"), null, 0, 10);
    assertThat(rows).hasSize(1);
    assertThat(String.valueOf(rows.get(0).get("free_u"))).isEqualTo("42");
  }

  // ------------------------------------------------------------------ pending labels

  @Test
  void pendingLabels() {
    // no state condition: waiting to be filled only
    assertThat(keys("pendingLabels", "")).containsExactlyElementsOf(waiting);
    assertThat(keys("pendingLabels", "state:reserved")).containsExactly(notPrinted);
    assertThat(keys("pendingLabels", "notprinted:yes")).containsExactly(notPrinted);
    assertThat(keys("pendingLabels", "state:pending,reserved")).hasSize(4);
    assertThat(keys("pendingLabels", "has:draft")).containsExactly(waiting.get(0));
    assertThat(keys("pendingLabels", "nodraft:yes"))
        .containsExactly(waiting.get(1), waiting.get(2));
    // draft location including inside: Rack A contains Shelf 2
    assertThat(keys("pendingLabels", "loc:RACKA")).containsExactly(waiting.get(0));
    assertThat(keys("pendingLabels", "loc=RACKA")).isEmpty();
    assertThat(keys("pendingLabels", "cat:Servers")).containsExactly(waiting.get(0));
    assertThat(keys("pendingLabels", "draft:PoE")).containsExactly(waiting.get(0));
    assertThat(keys("pendingLabels", "PoE")).containsExactly(waiting.get(0));
    assertThat(keys("pendingLabels", "waiting>30")).containsExactly(waiting.get(2));
    assertThat(keys("pendingLabels", "printed:last2d")).hasSize(2);
    String number = waiting.get(1).replaceAll("^.*-0*", "");
    assertThat(keys("pendingLabels", number)).containsExactly(waiting.get(1));
    assertThat(keys("pendingLabels", "code:" + waiting.get(1))).containsExactly(waiting.get(1));
    assertThat(keys("pendingLabels", "draft:\"" + EVIL + "\"")).isEmpty();
    assertThat(keys("pendingLabels", "\"" + EVIL + "\"")).isEmpty();
    // the batch by id; the domain service returns full label rows
    UUID batch = pool.find(waiting.get(0)).orElseThrow().batchId();
    FilterSpec byBatch =
        FilterSpec.of("pendingLabels", Cond.of("batch", Cmp.ANY_OF, List.of(batch.toString())));
    assertThat(pool.list(byBatch, "-asset_tag", 100).stream().map(Label::code).toList())
        .containsExactly(waiting.get(2), waiting.get(1), waiting.get(0));
    assertThat(pool.count(byBatch)).isEqualTo(3);
    // never item fields
    assertThat(lists.registry("pendingLabels").byKey("status")).isEmpty();
  }

  @Test
  void batches() {
    assertThat(keys("batches", "notprinted>=1")).hasSize(1);
    assertThat(keys("batches", "labels:3 waiting:3")).hasSize(1);
    assertThat(keys("batches", "date:last2d by:" + t.editor.username())).hasSize(2);
    assertThat(keys("batches", "prefix:HL")).hasSize(2);
    assertThat(keys("batches", "note:np")).hasSize(1);
    assertThat(keys("batches", "note:\"" + EVIL + "\"")).isEmpty();
  }

  // ------------------------------------------------------------------ activity

  @Test
  void activity() {
    List<Object> all = keys("activity", "");
    assertThat(all).isNotEmpty();
    // label transitions come with the history
    assertThat(keys("activity", "type:label")).isNotEmpty();
    // "changes to network gear": an Items filter as a sub-filter
    List<HistoryEvent> net =
        lists.activity(lists.parse("activity", "items:\"cat:Network\""), null, 100);
    assertThat(net).isNotEmpty().allSatisfy(e -> assertThat(e.entityId()).isEqualTo(core.id()));
    List<HistoryEvent> both =
        lists.activity(
            lists.parse("activity", "items:\"cat:Network\" action:create when:last2d"), null, 100);
    assertThat(both).hasSize(1);
    assertThat(keys("activity", "item:" + new ItemService(t.db).get(server.id()).assetTag()))
        .isNotEmpty();
    assertThat(keys("activity", "user:" + t.editor.username())).isNotEmpty();
    assertThat(keys("activity", "changed:status")).isNotEmpty();
    assertThat(keys("activity", "items:\"name:x'--%_\\\"")).isEmpty();
    assertThat(keys("activity", "changed:\"" + EVIL + "\"")).isEmpty();
  }

  // ------------------------------------------------------------------ audits

  @Test
  void audits() {
    assertThat(keys("audits", "result:missing")).hasSize(1);
    assertThat(keys("audits", "result:unexpected")).hasSize(1);
    assertThat(keys("audits", "result:unused_label")).hasSize(1);
    // location including inside: the audit was of Rack A, inside the server room
    assertThat(keys("audits", "loc:SRV")).hasSize(3);
    assertThat(keys("audits", "loc=SRV")).isEmpty();
    assertThat(lists.rows("audits", lists.parse("audits", "result:missing"), null, 0, 10).get(0))
        .containsEntry("item", new ItemService(t.db).get(core.id()).assetTag());
    assertThat(keys("audits", "code:\"" + EVIL + "\"")).isEmpty();
  }

  // ------------------------------------------------------------------ loans

  @Test
  void loans() {
    assertThat(keys("loans", "overdue:yes")).hasSize(1);
    assertThat(keys("loans", "borrower:ali open:yes")).hasSize(1);
    assertThat(keys("loans", "due:<today")).hasSize(1);
    assertThat(keys("loans", "daysoverdue>=3")).hasSize(1);
    assertThat(keys("loans", "since:today")).hasSize(1);
    assertThat(keys("loans", "returned:none")).hasSize(1);
    assertThat(keys("loans", "borrower:\"" + EVIL + "\"")).isEmpty();
  }

  // ------------------------------------------------------------------ print jobs

  @Test
  void labelJobs() {
    assertThat(keys("labelJobs", "state:failed")).hasSize(1);
    assertThat(keys("labelJobs", "state:queued,failed created:last2d")).hasSize(2);
    assertThat(keys("labelJobs", "user:" + t.admin.username())).hasSize(1);
    assertThat(keys("labelJobs", "-state:failed")).hasSize(1);
    assertThat(keys("labelJobs", "error:\"" + EVIL + "\"")).isEmpty();
  }

  // ------------------------------------------------------------------ admin lists

  @Test
  void categoriesAndUsers() {
    assertThat(keys("categories", "kind:stock")).contains(cables).doesNotContain(network);
    assertThat(keys("categories", "items:1")).containsExactlyInAnyOrder(network, servers);
    assertThat(keys("categories", "empty:yes")).contains(cables).doesNotContain(servers);
    assertThat(keys("categories", "name:\"" + EVIL + "\"")).isEmpty();
    assertThat(keys("users", "role:admin")).contains(t.admin.userId());
    assertThat(keys("users", "role:viewer")).containsExactly(t.viewer.userId());
    assertThat(keys("users", "active:yes"))
        .hasSize(lists.count("users", FilterSpec.empty("users")));
    assertThat(keys("users", "name:\"" + EVIL + "\"")).isEmpty();
  }

  // ------------------------------------------------------------------ registry of registries

  @Test
  void everyScreenHasWordsAndItsKeys() {
    assertThat(Screens.keys())
        .containsExactly(
            "items",
            "locations",
            "pendingLabels",
            "batches",
            "activity",
            "audits",
            "loans",
            "labelJobs",
            "categories",
            "users");
    assertThat(Screens.key("pending-labels")).contains("pendingLabels");
    for (ListScreen s : Screens.lists()) {
      FieldRegistry r = Screens.builtInRegistry(s.key());
      assertThat(r.byKey("words")).as(s.key()).isPresent();
      for (String q : s.quickChips()) {
        assertThat(r.byKey(q)).as(s.key() + " quick chip " + q).isPresent();
      }
      String sortKey =
          s.defaultSort().startsWith("-") ? s.defaultSort().substring(1) : s.defaultSort();
      assertThat(r.sortExpr(sortKey)).as(s.key() + " sort").isPresent();
      // every field compiles with its default operator and runs
      for (Field f : r.fields()) {
        Object v =
            switch (f.type()) {
              case TEXT, WORDS -> "zz";
              case NUMBER, MONEY, COUNT -> "1";
              case DATE -> "2026-01-01";
              case CHOICE, TAGS -> List.of("zz");
              case REF -> UUID.randomUUID().toString();
              default -> null;
            };
        Cmp cmp = f.type() == Field.Type.WORDS ? Cmp.CONTAINS : f.type().dflt;
        if (f.key().equals("item_matches")) {
          v = "name:zz";
        }
        assertThat(lists.count(s.key(), FilterSpec.of(s.key(), Cond.of(f.key(), cmp, v))))
            .as(s.key() + "." + f.key())
            .isGreaterThanOrEqualTo(0);
      }
    }
    // a view on another screen saves and reads back
    ViewService vs = new ViewService(t.db);
    ViewService.View v =
        vs.save(
            t.editor,
            new ViewService.Input(
                null,
                0,
                "locations",
                "Racks",
                lists.parse("locations", "type:rack"),
                "-name",
                null,
                null,
                false,
                false,
                false,
                null,
                false));
    assertThat(keys("locations", vs.spec(v))).containsExactly(rackA.id(), rackB.id());
    assertThat(vs.quickChips(t.editor, "pendingLabels")).contains("pending", "not_printed");
  }
}
