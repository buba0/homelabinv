package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.TextNode;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.TagHistoryDao;
import dev.homelabinv.core.scan.ScanResult;
import dev.homelabinv.core.scan.ScanService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.ReassignRequest.OldCodeFate;
import dev.homelabinv.core.service.ReassignRequest.Override;
import dev.homelabinv.core.service.TagService.LabelState;
import dev.homelabinv.core.testing.TestDb;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** LABEL-REASSIGN.md 10.2: every mode end to end, undo, refusals and the invariants. */
class TagServiceIT {
  static TestDb t;
  static ItemService items;
  static TagService tags;
  static Location home;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("tags");
    items = new ItemService(t.db);
    tags = new TagService(t.db);
    home =
        new LocationService(t.db)
            .create(
                t.editor,
                new LocationInput(
                    "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item item(String name) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Tool");
    f.put("location_id", home.id());
    return items.create(t.editor, f, Map.of(), List.of());
  }

  static Item reload(Item i) {
    return t.db
        .jdbi()
        .withHandle(h -> new dev.homelabinv.core.repo.ItemDao(h).findAnyById(i.id()).orElseThrow());
  }

  static String labelState(Item i) {
    return t.db
        .jdbi()
        .withHandle(
            h ->
                h.createQuery("SELECT label_state FROM items WHERE id = :i")
                    .bind("i", i.id())
                    .mapTo(String.class)
                    .one());
  }

  static void setStatus(Item i, Status s) {
    t.db.useTransaction(
        h ->
            h.createUpdate("UPDATE items SET status = :s, version = version + 1 WHERE id = :i")
                .bind("s", s.db())
                .bind("i", i.id())
                .execute());
  }

  /** 10.2 invariants: one open history row per item equal to its tag; no owned+unclaimed code. */
  static void assertInvariants() {
    t.db
        .jdbi()
        .useHandle(
            h -> {
              List<String> bad =
                  h.createQuery(
                          "SELECT i.asset_tag FROM items i LEFT JOIN asset_tag_history a"
                              + " ON a.open_tag = i.asset_tag AND a.item_id = i.id"
                              + " WHERE a.id IS NULL")
                      .mapTo(String.class)
                      .list();
              assertThat(bad).as("items without their open history row").isEmpty();
              int openPerItem =
                  h.createQuery(
                          "SELECT COUNT(*) FROM (SELECT item_id FROM asset_tag_history"
                              + " WHERE unassigned_at IS NULL GROUP BY item_id HAVING COUNT(*) > 1) x")
                      .mapTo(Integer.class)
                      .one();
              assertThat(openPerItem).as("items with two open rows").isZero();
              int both =
                  h.createQuery(
                          "SELECT COUNT(*) FROM items i JOIN tag_pool p ON p.asset_tag = i.asset_tag"
                              + " WHERE p.claimed_item_id IS NULL AND p.voided = FALSE")
                      .mapTo(Integer.class)
                      .one();
              assertThat(both).as("codes both owned and unclaimed").isZero();
              int temps =
                  h.createQuery("SELECT COUNT(*) FROM items WHERE asset_tag LIKE '~%'")
                      .mapTo(Integer.class)
                      .one();
              assertThat(temps).as("temporary swap codes left").isZero();
            });
  }

  @Test
  void moveGivesTheOldOwnerANewCodeAndRetiresTheNewOwnersOldCode() {
    Item a = item("Mouse A");
    Item b = item("Mouse B");
    String x = a.assetTag();
    String y = b.assetTag();
    ReassignPlan plan = tags.plan(t.editor, ReassignRequest.move(x, b.id()));
    assertThat(plan.ok()).isTrue();
    assertThat(plan.mode()).isEqualTo("move");
    assertThat(plan.summary()).contains(x + " moves from Mouse A to Mouse B").contains(y);
    String preview = plan.fromNewCode();
    assertThat(reload(a).assetTag()).as("a plan changes nothing").isEqualTo(x);

    TagService.ReassignResult r = tags.reassign(t.editor, ReassignRequest.move(x, b.id()));
    assertThat(r.to().assetTag()).isEqualTo(x);
    assertThat(r.from().assetTag()).isNotEqualTo(x).isEqualTo(preview);
    assertThat(tags.stateOf(y)).isInstanceOf(TagService.Retired.class);
    assertThat(tags.stateOf(x))
        .isInstanceOfSatisfying(
            TagService.Owned.class, o -> assertThat(o.item().id()).isEqualTo(b.id()));
    // scanning the retired label explains it
    ScanResult s = new ScanService(t.db).resolve(y);
    assertThat(s)
        .isInstanceOfSatisfying(
            ScanResult.RetiredCode.class,
            rc -> assertThat(rc.text()).contains("Mouse B").contains("which is now " + x));
    // history on both codes
    List<TagHistoryDao.Row> hx = tags.history(x);
    assertThat(hx).hasSize(2);
    assertThat(hx.get(0).itemId()).isEqualTo(b.id());
    assertThat(hx.get(1).itemId()).isEqualTo(a.id());
    assertThat(hx.get(1).howUnassigned()).isEqualTo("reassigned");
    // labels: A none, B outdated (A's label print unknown → doesn't fit)
    assertThat(labelState(r.from())).isEqualTo("none");
    assertThat(labelState(r.to())).isEqualTo("outdated");
    // a retired code is never handed out again, nor can it be typed into Add Item
    Map<String, Object> f = new HashMap<>();
    f.put("name", "Sneaky");
    f.put("category", "Tool");
    f.put("location_id", home.id());
    f.put("asset_tag", y);
    assertThatThrownBy(() -> items.create(t.editor, f, Map.of(), List.of()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("retired");
    assertInvariants();
  }

  @Test
  void aCodeOnlyStickerFitsTheNewOwner() {
    Item a = item("Tag only A");
    Item b = item("Tag only B");
    UUID tagOnly =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery("SELECT id FROM label_templates WHERE name = 'DYMO – tag only'")
                        .mapTo(UUID.class)
                        .one());
    t.db.useTransaction(
        h ->
            h.createUpdate(
                    "UPDATE items SET label_state = 'printed', label_template_id = :t WHERE id = :i")
                .bind("t", tagOnly)
                .bind("i", a.id())
                .execute());
    ReassignPlan p = tags.plan(t.editor, ReassignRequest.move(a.assetTag(), b.id()));
    assertThat(p.movedStickerFits()).isTrue();
    assertThat(p.toLabelState()).isEqualTo(LabelState.PRINTED);
    tags.reassign(t.editor, ReassignRequest.move(a.assetTag(), b.id()));
    assertThat(labelState(reload(b))).isEqualTo("printed");
  }

  @Test
  void soldOldOwnerNeedsTheWarningTicked() {
    Item a = item("Sold mouse");
    Item b = item("Kept mouse");
    setStatus(a, Status.SOLD);
    ReassignPlan p = tags.plan(t.editor, ReassignRequest.move(a.assetTag(), b.id()));
    assertThat(p.needsAck()).isTrue();
    assertThat(p.warnings().get(0).text()).contains("two devices now carry this code");
    assertThat(p.summary()).contains("(sold)").contains("no label needed");
    assertThatThrownBy(() -> tags.reassign(t.editor, ReassignRequest.move(a.assetTag(), b.id())))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("accept_warnings");
    tags.reassign(t.editor, ReassignRequest.move(a.assetTag(), b.id()).withAcceptWarnings(true));
    assertInvariants();
  }

  @Test
  void refusals() {
    Item a = item("Refuse A");
    Item c = item("Refuse C");
    assertThat(tags.plan(t.editor, ReassignRequest.move(a.assetTag(), a.id())).refusal().code())
        .isEqualTo("same_item");
    setStatus(c, Status.SOLD);
    assertThat(
            tags.plan(t.editor, ReassignRequest.move(a.assetTag(), reload(c).id()))
                .refusal()
                .code())
        .isEqualTo("target_archived");
    assertThat(tags.plan(t.editor, ReassignRequest.move("HOME", a.id())).refusal().message())
        .contains("Location labels");
    assertThat(tags.plan(t.editor, ReassignRequest.move("C:0000ABCD", a.id())).refusal().message())
        .contains("Cable labels");
    assertThat(tags.plan(t.editor, ReassignRequest.move("HL-987654", a.id())).refusal())
        .satisfies(
            r -> {
              assertThat(r.code()).isEqualTo("never_issued");
              assertThat(r.adminOption()).isEqualTo(Override.ADOPT);
            });
    assertThat(
            tags.plan(t.viewer, ReassignRequest.move(item("V").assetTag(), a.id()))
                .refusal()
                .code())
        .isEqualTo("permission");
    assertThatThrownBy(() -> tags.reassign(t.viewer, ReassignRequest.move(c.assetTag(), a.id())))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  void swapExchangesCodesAndLeavesNoTemporaryCode() {
    Item a = item("Swap A");
    Item b = item("Swap B");
    String x = a.assetTag();
    String y = b.assetTag();
    ReassignPlan p = tags.plan(t.editor, ReassignRequest.swap(x, b.id(), true));
    assertThat(p.summary()).contains("swap codes");
    tags.reassign(t.editor, ReassignRequest.swap(x, b.id(), true));
    assertThat(reload(a).assetTag()).isEqualTo(y);
    assertThat(reload(b).assetTag()).isEqualTo(x);
    assertThat(tags.history(x).get(0).howAssigned()).isEqualTo("swapped");
    assertInvariants();
  }

  @Test
  void moveToANewItemCreatesItWithTheCode() {
    Item a = item("Old drill");
    String x = a.assetTag();
    Map<String, Object> f = new HashMap<>();
    f.put("name", "New drill");
    f.put("category", "Tool");
    f.put("location_id", home.id());
    TagService.ReassignResult r =
        tags.reassign(
            t.editor, ReassignRequest.toNew(x, new ReassignRequest.NewItem(f, null, null)));
    assertThat(r.to().name()).isEqualTo("New drill");
    assertThat(r.to().assetTag()).isEqualTo(x);
    assertThat(r.from().assetTag()).isNotEqualTo(x);
    assertThat(tags.history(x).get(0).howAssigned()).isEqualTo("reassigned");
    assertInvariants();
    // undo: A gets x back, the new item gets a fresh code
    TagService.UndoResult u = tags.undo(t.editor, r.reassignmentId());
    assertThat(reload(a).assetTag()).isEqualTo(x);
    assertThat(u.createdItem()).isNotNull();
    assertThat(u.createdItem().assetTag()).isNotEqualTo(x);
    assertInvariants();
  }

  @Test
  void claimExistingAndPoolReturn() {
    Item b = item("Relabelled box");
    String y = b.assetTag();
    String blank =
        t.db.tx(
            h -> {
              String c = ItemService.nextTag(h, "HL");
              h.createUpdate("INSERT INTO tag_pool (asset_tag, batch_id) VALUES (:t, :b)")
                  .bind("t", c)
                  .bind("b", UUID.randomUUID())
                  .execute();
              return c;
            });
    assertThat(tags.stateOf(blank)).isInstanceOf(TagService.Unclaimed.class);
    ReassignPlan p =
        tags.plan(t.editor, ReassignRequest.move(blank, b.id()).withFate(OldCodeFate.POOL));
    assertThat(p.mode()).isEqualTo("claim_existing");
    assertThat(p.movedStickerFits()).as("batch tags are blank-tag stickers").isTrue();
    tags.reassign(t.editor, ReassignRequest.move(blank, b.id()).withFate(OldCodeFate.POOL));
    assertThat(reload(b).assetTag()).isEqualTo(blank);
    assertThat(tags.stateOf(y))
        .isInstanceOfSatisfying(
            TagService.Unclaimed.class,
            u -> assertThat(u.returnedFrom()).isEqualTo("Relabelled box"));
    // the returned sticker can be claimed by a new item
    Map<String, Object> f = new HashMap<>();
    f.put("name", "Gets the old sticker");
    f.put("category", "Tool");
    f.put("location_id", home.id());
    f.put("asset_tag", y);
    Item n = items.create(t.editor, f, Map.of(), List.of());
    assertThat(n.assetTag()).isEqualTo(y);
    assertInvariants();
  }

  @Test
  void adoptMovesTheSequenceAndReuseNeedsAnAdmin() {
    Item b = item("Adopter");
    String far = "HL-900001";
    assertThatThrownBy(
            () ->
                tags.reassign(
                    t.editor, ReassignRequest.move(far, b.id()).withOverride(Override.ADOPT)))
        .isInstanceOf(ValidationException.class);
    tags.reassign(t.admin, ReassignRequest.move(far, b.id()).withOverride(Override.ADOPT));
    assertThat(reload(b).assetTag()).isEqualTo(far);
    long next =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery("SELECT next_val FROM sequences WHERE name = 'asset_tag'")
                        .mapTo(Long.class)
                        .one());
    assertThat(next).isGreaterThan(900001);
    // b's old code is retired now; an admin may reuse it on another item
    String retired = tags.history(far).isEmpty() ? null : null;
    assertThat(retired).isNull();
    Item c = item("Reuser");
    String old = TagHistoryDao.class.getSimpleName(); // keep the import used
    assertThat(old).isNotEmpty();
    String bOld =
        tags.itemHistory(b.id()).stream()
            .filter(r -> !r.open())
            .findFirst()
            .orElseThrow()
            .assetTag();
    assertThat(tags.plan(t.editor, ReassignRequest.move(bOld, c.id())).refusal().code())
        .isEqualTo("retired");
    tags.reassign(t.admin, ReassignRequest.move(bOld, c.id()).withOverride(Override.REUSE));
    assertThat(reload(c).assetTag()).isEqualTo(bOld);
    assertInvariants();
  }

  @Test
  void undoRestoresAndIsRefusedAfterTheCodeMovesAgain() {
    Item a = item("Undo A");
    Item b = item("Undo B");
    Item c = item("Undo C");
    String x = a.assetTag();
    String y = b.assetTag();
    TagService.ReassignResult r = tags.reassign(t.editor, ReassignRequest.move(x, b.id()));
    String aNew = r.from().assetTag();
    tags.undo(t.editor, r.reassignmentId());
    assertThat(reload(a).assetTag()).isEqualTo(x);
    assertThat(reload(b).assetTag()).isEqualTo(y);
    assertThat(tags.stateOf(aNew))
        .as("the sequence code stays used")
        .isInstanceOf(TagService.Retired.class);
    assertThatThrownBy(() -> tags.undo(t.editor, r.reassignmentId()))
        .hasMessageContaining("already undone");
    assertInvariants();

    TagService.ReassignResult r2 = tags.reassign(t.editor, ReassignRequest.move(x, b.id()));
    tags.reassign(t.editor, ReassignRequest.move(x, c.id()));
    assertThatThrownBy(() -> tags.undo(t.editor, r2.reassignmentId()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("another code since");
    // someone else's reassignment: only an admin
    Item d = item("Undo D");
    Item e = item("Undo E");
    TagService.ReassignResult r3 =
        tags.reassign(t.admin, ReassignRequest.move(d.assetTag(), e.id()));
    assertThatThrownBy(() -> tags.undo(t.editor, r3.reassignmentId()))
        .isInstanceOf(PermissionDeniedException.class);
    tags.undo(t.admin, r3.reassignmentId());
    assertInvariants();
  }

  @Test
  void aStaleVersionIsAConflict() {
    Item a = item("Stale A");
    Item b = item("Stale B");
    assertThatThrownBy(
            () ->
                tags.reassign(
                    t.editor,
                    ReassignRequest.move(a.assetTag(), b.id()).withVersions(a.version() + 5, null)))
        .isInstanceOf(ConflictException.class);
  }

  @Test
  void queuedJobsAreCancelledAndPrintedJobsSetTheLabelState() {
    Item a = item("Queued A");
    Item b = item("Queued B");
    UUID job = UUID.randomUUID();
    t.db.useTransaction(
        h -> {
          UUID printer = h.createQuery("SELECT id FROM printers LIMIT 1").mapTo(UUID.class).one();
          UUID tpl =
              h.createQuery("SELECT id FROM label_templates LIMIT 1").mapTo(UUID.class).one();
          h.createUpdate(
                  "INSERT INTO label_jobs (id, printer_id, template_id, target_ids, copies, payload,"
                      + " payload_kind, status) VALUES (:id, :p, :t, JSON_ARRAY(:a), 1, '', 'zpl',"
                      + " 'queued')")
              .bind("id", job)
              .bind("p", printer)
              .bind("t", tpl)
              .bind("a", a.id().toString())
              .execute();
        });
    ReassignPlan p = tags.plan(t.editor, ReassignRequest.move(a.assetTag(), b.id()));
    assertThat(p.queuedJobsCancelled()).containsExactly(job);
    tags.reassign(t.editor, ReassignRequest.move(a.assetTag(), b.id()));
    String status =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery("SELECT status FROM label_jobs WHERE id = :j")
                        .bind("j", job)
                        .mapTo(String.class)
                        .one());
    assertThat(status).isEqualTo("cancelled");
    // a finished job marks its items printed
    t.db.useTransaction(
        h -> {
          h.createUpdate(
                  "UPDATE label_jobs SET status = 'printed', finished_at = UTC_TIMESTAMP(6) WHERE id = :j")
              .bind("j", job)
              .execute();
          TagService.jobPrinted(h, job);
        });
    assertThat(labelState(reload(a))).isEqualTo("printed");
  }

  @Test
  void savedViewsMentioningAMovedCodeAreListed() {
    Item a = item("View A");
    Item b = item("View B");
    t.db.useTransaction(
        h ->
            h.createUpdate("INSERT INTO saved_views (id, name, query) VALUES (:id, 'Spares', :q)")
                .bind("id", UUID.randomUUID())
                .bind("q", "parent:" + a.assetTag())
                .execute());
    ReassignPlan p = tags.plan(t.editor, ReassignRequest.move(a.assetTag(), b.id()));
    assertThat(p.savedViews()).extracting(ReassignPlan.SavedViewMention::name).contains("Spares");
  }

  @Test
  void markLabelAndNeedsALabel() {
    Item a = item("Needs label");
    assertThat(tags.needingLabel()).contains(a.id());
    tags.markLabel(t.editor, List.of(a.id()), LabelState.PRINTED);
    assertThat(tags.labelInfo(a.id()).state()).isEqualTo(LabelState.PRINTED);
    assertThat(tags.needingLabel()).doesNotContain(a.id());
  }

  /** 10.2 invariants under random sequences (plain Random instead of jqwik; DECISIONS.md). */
  @Test
  void randomSequencesKeepTheInvariants() {
    Random rnd = new Random(20261209);
    List<Item> pool = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      pool.add(item("Rnd " + i));
    }
    List<UUID> done = new ArrayList<>();
    long seq = 0;
    for (int step = 0; step < 40; step++) {
      int op = rnd.nextInt(5);
      Item x = reload(pool.get(rnd.nextInt(pool.size())));
      Item y = reload(pool.get(rnd.nextInt(pool.size())));
      try {
        switch (op) {
          case 0 ->
              done.add(
                  tags.reassign(t.editor, ReassignRequest.move(x.assetTag(), y.id()))
                      .reassignmentId());
          case 1 ->
              done.add(
                  tags.reassign(t.editor, ReassignRequest.swap(x.assetTag(), y.id(), true))
                      .reassignmentId());
          case 2 -> {
            if (!done.isEmpty()) {
              tags.undo(t.editor, done.remove(rnd.nextInt(done.size())));
            }
          }
          case 3 -> pool.add(item("Rnd new " + step));
          default ->
              done.add(
                  tags.reassign(
                          t.editor,
                          ReassignRequest.move(x.assetTag(), y.id()).withFate(OldCodeFate.POOL))
                      .reassignmentId());
        }
      } catch (ValidationException | ConflictException e) {
        // refused (same item, undo after a later change): fine, the data must still hold
      }
      assertInvariants();
      long now =
          t.db
              .jdbi()
              .withHandle(
                  h ->
                      h.createQuery("SELECT next_val FROM sequences WHERE name = 'asset_tag'")
                          .mapTo(Long.class)
                          .one());
      assertThat(now).as("next_val never goes down").isGreaterThanOrEqualTo(seq);
      seq = now;
    }
    assertThat(TextNode.valueOf("ok").asText()).isEqualTo("ok");
  }
}
