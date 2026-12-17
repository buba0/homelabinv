package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.LabelPoolService.BatchRequest;
import dev.homelabinv.core.service.LabelPoolService.State;
import dev.homelabinv.core.service.LabelPoolService.VoidReason;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** PENDING-LABELS.md 10.2: reserve, print, fill, undo fill, void, drafts and the invariants. */
class LabelPoolServiceIT {
  static TestDb t;
  static LabelPoolService pool;
  static ItemService items;
  static Location home;
  static Location rack;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("pool");
    pool = new LabelPoolService(t.db);
    items = new ItemService(t.db);
    LocationService ls = new LocationService(t.db);
    home =
        ls.create(
            t.editor,
            new LocationInput(
                "Lab", "LAB", LocationType.SITE, null, null, null, null, false, null));
    rack =
        ls.create(
            t.editor,
            new LocationInput(
                "Rack A", "RACKA", LocationType.ROOM, home.id(), null, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static List<String> batch(int n, boolean printed) {
    return pool.reserve(t.editor, new BatchRequest(n, null, 1, null, null, null, null, printed))
        .codes();
  }

  static Map<String, Object> fields(String name) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Tool");
    f.put("location_id", home.id());
    return f;
  }

  static int count(String sql, UUID id) {
    return t.db.jdbi().withHandle(h -> h.createQuery(sql).bind("i", id).mapTo(Integer.class).one());
  }

  static State state(String code) {
    return pool.find(code).orElseThrow().state();
  }

  /** 10.2 invariants 1, 2 and 4, plus "state agrees with the flags" (it is generated from them). */
  static void assertInvariants() {
    t.db
        .jdbi()
        .useHandle(
            h -> {
              assertThat(
                      h.createQuery(
                              "SELECT COUNT(*) FROM items i JOIN tag_pool p ON p.asset_tag = i.asset_tag"
                                  + " WHERE p.state <> 'filled'")
                          .mapTo(Integer.class)
                          .one())
                  .as("a code is an item's tag and a non-filled label")
                  .isZero();
              assertThat(
                      h.createQuery(
                              "SELECT COUNT(*) FROM tag_pool p LEFT JOIN items i ON i.id = p.claimed_item_id"
                                  + " WHERE p.state = 'filled' AND (i.id IS NULL OR i.asset_tag <> p.asset_tag)")
                          .mapTo(Integer.class)
                          .one())
                  .as("filled rows point at the item with that code")
                  .isZero();
              long next =
                  h.createQuery("SELECT next_val FROM sequences WHERE name = 'asset_tag'")
                      .mapTo(Long.class)
                      .one();
              List<String> codes =
                  h.createQuery("SELECT asset_tag FROM tag_pool").mapTo(String.class).list();
              for (String c : codes) {
                assertThat(next)
                    .as("sequence past %s", c)
                    .isGreaterThan(dev.homelabinv.core.util.AssetTags.number(c));
              }
            });
  }

  @Test
  void reserveSkipsUsedCodesAndAddItemNeverTakesAPendingNumber() {
    List<String> a = batch(5, false);
    assertThat(a).hasSize(5).doesNotHaveDuplicates();
    assertThat(a).allSatisfy(c -> assertThat(state(c)).isEqualTo(State.RESERVED));
    Item i = items.create(t.editor, fields("Plain item"), Map.of(), List.of());
    assertThat(a).doesNotContain(i.assetTag());
    // a code from history is skipped too
    String next =
        t.db.tx(
            h -> {
              String c = ItemService.nextTag(h, "HL");
              dev.homelabinv.core.repo.TagHistoryDao.insertOpen(h, c, i.id(), "x", "created", null);
              h.createUpdate(
                      "UPDATE sequences SET next_val = next_val - 1 WHERE name = 'asset_tag'")
                  .execute();
              return c;
            });
    List<String> b = batch(2, true);
    assertThat(b).doesNotContain(next);
    t.db.useTransaction(
        h ->
            h.createUpdate("DELETE FROM asset_tag_history WHERE asset_tag = :c")
                .bind("c", next)
                .execute());
    assertThat(b).allSatisfy(c -> assertThat(state(c)).isEqualTo(State.PENDING));
    assertInvariants();
  }

  @Test
  void previewChangesNothing() {
    long before = seq();
    LabelPoolService.Reserved r =
        pool.preview(t.editor, new BatchRequest(3, null, 1, null, null, null, null, false));
    assertThat(r.codes()).hasSize(3);
    assertThat(seq()).isEqualTo(before);
    assertThat(pool.find(r.codes().get(0))).isEmpty();
  }

  static long seq() {
    return t.db
        .jdbi()
        .withHandle(
            h ->
                h.createQuery("SELECT next_val FROM sequences WHERE name = 'asset_tag'")
                    .mapTo(Long.class)
                    .one());
  }

  @Test
  void printedAndNotPrinted() {
    String c = batch(1, false).get(0);
    t.db.useTransaction(h -> LabelPoolService.printed(h, List.of(c), null, null));
    assertThat(state(c)).isEqualTo(State.PENDING);
    assertThat(pool.find(c).orElseThrow().printCount()).isEqualTo(1);
    pool.markNotPrinted(t.editor, List.of(c));
    assertThat(state(c)).isEqualTo(State.RESERVED);
    pool.markPrinted(t.editor, List.of(c));
    assertThat(state(c)).isEqualTo(State.PENDING);
    assertThat(pool.find(c).orElseThrow().printCount()).isEqualTo(2);
  }

  @Test
  void aFinishedJobMakesItsLabelsPending() {
    List<String> codes = batch(2, false);
    UUID job = UUID.randomUUID();
    t.db.useTransaction(
        h -> {
          UUID printer = h.createQuery("SELECT id FROM printers LIMIT 1").mapTo(UUID.class).one();
          UUID tpl =
              h.createQuery("SELECT id FROM label_templates LIMIT 1").mapTo(UUID.class).one();
          h.createUpdate(
                  "INSERT INTO label_jobs (id, printer_id, template_id, target_ids, copies, payload,"
                      + " payload_kind, status, finished_at) VALUES (:id, :p, :t, JSON_ARRAY(:a, :b), 1, '',"
                      + " 'zpl', 'printed', UTC_TIMESTAMP(6))")
              .bind("id", job)
              .bind("p", printer)
              .bind("t", tpl)
              .bind("a", codes.get(0))
              .bind("b", codes.get(1))
              .execute();
          TagService.jobPrinted(h, job);
        });
    assertThat(codes).allSatisfy(c -> assertThat(state(c)).isEqualTo(State.PENDING));
    assertThat(pool.find(codes.get(0)).orElseThrow().templateId()).isNotNull();
  }

  @Test
  void fillMakesAnItemFromTheDraftAndUndoGivesItBack() {
    String c = batch(1, true).get(0);
    LabelDraft d =
        LabelDraft.empty()
            .with(LabelDraft.LOCATION, rack.id())
            .with(LabelDraft.NOTE, "PoE budget to check")
            .with(LabelDraft.SERIAL, "FOC1234")
            .with("future_key", "kept");
    pool.saveDraft(t.editor, c, d, null);
    assertThat(pool.taggedAt(rack.id())).isEqualTo(1);
    new AttachmentService(t.db)
        .add(
            t.editor,
            "pending_label",
            LabelPoolService.labelOwnerId(c),
            "box.txt",
            "photo".getBytes(StandardCharsets.UTF_8),
            "other",
            null);
    LabelDraft got = pool.find(c).orElseThrow().draft();
    Map<String, Object> f = new HashMap<>(got.itemFields());
    f.put("name", "Core switch");
    f.put("category", "Tool");
    LabelPoolService.Filled filled = pool.fill(t.editor, c, f, Map.of(), List.of(), false);
    Item item = filled.item();
    assertThat(item.assetTag()).isEqualTo(c);
    assertThat(item.locationId()).isEqualTo(rack.id());
    assertThat(item.serialNumber()).isEqualTo("FOC1234");
    assertThat(state(c)).isEqualTo(State.FILLED);
    assertThat(pool.find(c).orElseThrow().filledItemId()).isEqualTo(item.id());
    assertThat(new TagService(t.db).labelInfo(item.id()).state())
        .isEqualTo(TagService.LabelState.PRINTED);
    assertThat(new AttachmentService(t.db).list("item", item.id())).hasSize(1);
    assertThat(count("SELECT COUNT(*) FROM notes WHERE item_id = :i", item.id())).isEqualTo(1);
    assertThat(new TagService(t.db).history(c).get(0).howAssigned()).isEqualTo("claimed");
    assertThat(pool.taggedAt(rack.id())).isZero();
    assertInvariants();

    // a second fill of the same label is a conflict naming who filled it
    assertThatThrownBy(() -> pool.fill(t.editor, c, fields("Again"), Map.of(), List.of(), false))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("as Core switch");

    LabelPoolService.Label back = pool.undoFill(t.editor, c);
    assertThat(back.state()).isEqualTo(State.PENDING);
    assertThat(back.draft().text(LabelDraft.NAME)).isEqualTo("Core switch");
    assertThat(back.draft().text(LabelDraft.SERIAL)).isEqualTo("FOC1234");
    assertThat(back.draft().text(LabelDraft.NOTE)).isEqualTo("PoE budget to check");
    assertThat(back.draft().text("future_key")).isEqualTo("kept");
    assertThat(new AttachmentService(t.db).list("pending_label", LabelPoolService.labelOwnerId(c)))
        .hasSize(1);
    assertThat(count("SELECT COUNT(*) FROM items WHERE id = :i", item.id())).isZero();
    assertThat(pool.events(c).get(0).reason()).isEqualTo("undo_fill");
    assertInvariants();
  }

  @Test
  void undoFillIsRefusedOnceTheItemWasUsed() {
    String c = batch(1, true).get(0);
    Item item = pool.fill(t.editor, c, fields("Used"), Map.of(), List.of(), false).item();
    new NoteService(t.db).add(t.editor, item.id(), null, "note", "later note", false);
    assertThatThrownBy(() -> pool.undoFill(t.editor, c))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("1 note");
    String c2 = batch(1, true).get(0);
    Item i2 = pool.fill(t.editor, c2, fields("Moved"), Map.of(), List.of(), false).item();
    items.move(t.editor, List.of(i2.id()), rack.id(), null);
    assertThat(pool.touched(c2)).get().asString().contains("1 move");
    // someone else's fill: admins only
    String c3 = batch(1, true).get(0);
    pool.fill(t.admin, c3, fields("Admin's"), Map.of(), List.of(), false);
    assertThatThrownBy(() -> pool.undoFill(t.editor, c3))
        .isInstanceOf(PermissionDeniedException.class);
    pool.undoFill(t.admin, c3);
    assertThat(state(c3)).isEqualTo(State.PENDING);
  }

  @Test
  void twoFillsAtOnceOneWins() throws Exception {
    String c = batch(1, true).get(0);
    ExecutorService ex = Executors.newFixedThreadPool(2);
    CountDownLatch go = new CountDownLatch(1);
    List<Future<Object>> fs = new ArrayList<>();
    for (String n : List.of("A", "B")) {
      fs.add(
          ex.submit(
              () -> {
                go.await();
                try {
                  return pool.fill(t.editor, c, fields("Racer " + n), Map.of(), List.of(), false);
                } catch (ConflictException e) {
                  return e;
                }
              }));
    }
    go.countDown();
    List<Object> r = new ArrayList<>();
    for (Future<Object> f : fs) {
      r.add(f.get(30, TimeUnit.SECONDS));
    }
    ex.shutdownNow();
    assertThat(r.stream().filter(o -> o instanceof LabelPoolService.Filled).count()).isEqualTo(1);
    assertThat(r).anySatisfy(o -> assertThat(o).isInstanceOf(ConflictException.class));
    assertInvariants();
  }

  @Test
  void notPrintedLabelsAreFilledOnlyOnPurposeAndAddItemFillsAPendingCode() {
    String reserved = batch(1, false).get(0);
    Map<String, Object> f = fields("Typed reserved");
    f.put("asset_tag", reserved);
    assertThatThrownBy(() -> items.create(t.editor, f, Map.of(), List.of()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("isn't recorded as printed");
    assertThatThrownBy(() -> pool.fill(t.editor, reserved, fields("x"), Map.of(), List.of(), false))
        .hasMessageContaining("Fill it anyway");
    pool.fill(t.editor, reserved, fields("Anyway"), Map.of(), List.of(), true);
    assertThat(state(reserved)).isEqualTo(State.FILLED);

    String pending = batch(1, true).get(0);
    Map<String, Object> g = fields("Typed pending");
    g.put("asset_tag", pending);
    Item i = items.create(t.editor, g, Map.of(), List.of());
    assertThat(state(pending)).isEqualTo(State.FILLED);
    assertThat(pool.find(pending).orElseThrow().filledItemId()).isEqualTo(i.id());
    assertThat(pool.events(pending).get(0).reason()).isEqualTo("claimed");
  }

  @Test
  void voidBringBackAndCancelBatch() {
    List<String> codes = batch(3, true);
    assertThatThrownBy(
            () -> pool.voidLabels(t.editor, List.of(codes.get(0)), VoidReason.OTHER, " "))
        .isInstanceOf(ValidationException.class);
    pool.voidLabels(t.editor, List.of(codes.get(0)), VoidReason.MISPRINTED, null);
    assertThat(state(codes.get(0))).isEqualTo(State.VOIDED);
    assertThat(pool.find(codes.get(0)).orElseThrow().voidedReason()).isEqualTo("misprinted");
    assertThatThrownBy(() -> pool.bringBack(t.editor, List.of(codes.get(0))))
        .isInstanceOf(PermissionDeniedException.class);
    pool.bringBack(t.admin, List.of(codes.get(0)));
    assertThat(state(codes.get(0))).isEqualTo(State.PENDING);
    Map<String, Object> f = fields("Voided tag");
    f.put("asset_tag", codes.get(1));
    pool.voidLabels(t.editor, List.of(codes.get(1)), VoidReason.LOST, null);
    assertThatThrownBy(() -> items.create(t.editor, f, Map.of(), List.of()))
        .isInstanceOf(ValidationException.class);

    pool.saveDraft(
        t.editor, codes.get(2), LabelDraft.empty().with(LabelDraft.NOTE, "keep me"), null);
    UUID batchId = pool.find(codes.get(0)).orElseThrow().batchId();
    List<String> kept = pool.cancelBatch(t.editor, batchId);
    assertThat(kept).containsExactly(codes.get(2));
    assertThat(state(codes.get(0))).isEqualTo(State.VOIDED);
    assertThat(state(codes.get(2))).isEqualTo(State.PENDING);
    assertThat(pool.batch(batchId).orElseThrow().cancelledAt()).isNotNull();
  }

  @Test
  void draftsCheckIdsLockOptimisticallyAndMerge() {
    List<String> codes = batch(2, true);
    assertThatThrownBy(
            () ->
                pool.saveDraft(
                    t.editor,
                    codes.get(0),
                    LabelDraft.empty().with(LabelDraft.LOCATION, UUID.randomUUID()),
                    null))
        .isInstanceOf(ValidationException.class);
    LabelPoolService.Label l =
        pool.saveDraft(
            t.editor, codes.get(0), LabelDraft.empty().with(LabelDraft.NAME, "one"), null);
    java.time.Instant loaded = l.draftUpdatedAt().minusSeconds(5);
    assertThatThrownBy(
            () ->
                pool.saveDraft(
                    t.admin, codes.get(0), LabelDraft.empty().with(LabelDraft.NAME, "two"), loaded))
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("changed this draft");
    pool.setDraftFields(t.editor, codes, LabelDraft.empty().with(LabelDraft.LOCATION, rack.id()));
    assertThat(pool.find(codes.get(0)).orElseThrow().draft().text(LabelDraft.NAME))
        .isEqualTo("one");
    assertThat(pool.list(new LabelPoolService.Filter(null, null, rack.id(), null, null, null, 100)))
        .extracting(LabelPoolService.Label::code)
        .containsAll(codes);
    assertThat(pool.list(new LabelPoolService.Filter(null, null, null, null, null, "one", 100)))
        .extracting(LabelPoolService.Label::code)
        .contains(codes.get(0));
    StringBuilder big = new StringBuilder();
    while (big.length() < LabelDraft.MAX_BYTES) {
      big.append("0123456789");
    }
    assertThatThrownBy(
            () ->
                pool.saveDraft(
                    t.editor,
                    codes.get(1),
                    LabelDraft.empty().with(LabelDraft.NOTE, big.toString()),
                    null))
        .hasMessageContaining("64 KB");
    // Move mode / Tag & Place: the old place is returned for the log
    UUID old = pool.tagAt(t.editor, codes.get(1), home.id(), 12, null);
    assertThat(old).isEqualTo(rack.id());
    assertThat(pool.find(codes.get(1)).orElseThrow().draft().integer(LabelDraft.RACK_U))
        .isEqualTo(12);
  }

  @Test
  void typedCodesAndNumbersResolve() {
    String c = batch(1, true).get(0);
    long n = dev.homelabinv.core.util.AssetTags.number(c);
    assertThat(pool.resolveTyped(String.valueOf(n))).contains(c);
    assertThat(pool.resolveTyped("hl" + n)).containsExactly(c);
    List<String> two =
        t.db.tx(
            h -> {
              String cbl =
                  dev.homelabinv.core.util.AssetTags.format("CBL", n, ItemService.tagDigits(h));
              h.createUpdate(
                      "INSERT INTO tag_pool (asset_tag, printed_at) VALUES (:c, UTC_TIMESTAMP(6))")
                  .bind("c", cbl)
                  .execute();
              return LabelPoolService.resolveTyped(h, String.valueOf(n));
            });
    assertThat(two).hasSize(2);
    assertThat(pool.describe(two))
        .extracting(LabelPoolService.Match::what)
        .anySatisfy(w -> assertThat(w).contains("waiting"));
  }

  @Test
  void reservingInParallelWithAddItemGivesNoDuplicates() throws Exception {
    ExecutorService ex = Executors.newFixedThreadPool(3);
    CountDownLatch go = new CountDownLatch(1);
    List<Future<List<String>>> fs = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      fs.add(
          ex.submit(
              () -> {
                go.await();
                return batch(10, true);
              }));
    }
    fs.add(
        ex.submit(
            () -> {
              go.await();
              List<String> out = new ArrayList<>();
              for (int i = 0; i < 5; i++) {
                out.add(items.create(t.editor, fields("Par " + i), Map.of(), List.of()).assetTag());
              }
              return out;
            }));
    go.countDown();
    Set<String> all = new HashSet<>();
    int total = 0;
    for (Future<List<String>> f : fs) {
      List<String> l = f.get(60, TimeUnit.SECONDS);
      total += l.size();
      all.addAll(l);
    }
    ex.shutdownNow();
    assertThat(all).hasSize(total);
    assertInvariants();
  }

  /**
   * 10.2 invariants under random sequences (seeded Random instead of jqwik, as in TagServiceIT).
   */
  @Test
  void randomSequencesKeepTheInvariants() {
    Random rnd = new Random(20261212);
    TagService tags = new TagService(t.db);
    List<String> labels = new ArrayList<>(batch(6, rnd.nextBoolean()));
    for (int step = 0; step < 60; step++) {
      String c = labels.get(rnd.nextInt(labels.size()));
      try {
        switch (rnd.nextInt(8)) {
          case 0 -> labels.addAll(batch(1 + rnd.nextInt(3), rnd.nextBoolean()));
          case 1 -> pool.markPrinted(t.editor, List.of(c));
          case 2 ->
              pool.fill(t.editor, c, fields("R" + step), Map.of(), List.of(), rnd.nextBoolean());
          case 3 -> pool.undoFill(t.editor, c);
          case 4 -> pool.voidLabels(t.editor, List.of(c), VoidReason.DAMAGED, null);
          case 5 -> pool.bringBack(t.admin, List.of(c));
          case 6 -> pool.markNotPrinted(t.editor, List.of(c));
          default -> {
            LabelPoolService.Label l = pool.find(c).orElseThrow();
            if (l.state() == State.FILLED) {
              Item other = items.create(t.editor, fields("Target " + step), Map.of(), List.of());
              tags.reassign(
                  t.editor,
                  ReassignRequest.move(c, other.id())
                      .withFate(
                          rnd.nextBoolean()
                              ? ReassignRequest.OldCodeFate.POOL
                              : ReassignRequest.OldCodeFate.RETIRE));
            }
          }
        }
      } catch (ValidationException | ConflictException | PermissionDeniedException e) {
        // refused moves are fine; the data must still hold
      }
      assertInvariants();
      LabelPoolService.Label l = pool.find(c).orElseThrow();
      assertThat(l.state()).isNotNull();
    }
    Collections.shuffle(labels, rnd);
  }
}
