package dev.homelabinv.core.scan;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.LocationService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.service.ReassignRequest;
import dev.homelabinv.core.service.TagService;
import dev.homelabinv.core.testing.TestDb;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** LABEL-REASSIGN.md 5.3 (scan pairs) and 6.3 (waiting scans across a reassignment). */
class ReassignScanIT {
  static TestDb t;
  static ItemService items;
  static TagService tags;
  static Location home;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("rscan");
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

  static String owner(String code) {
    return ((TagService.Owned) tags.stateOf(code)).item().name();
  }

  @Test
  void twoStepPairsErrorsAndUndo() {
    Item a = item("Pair A");
    Item b = item("Pair B");
    ReassignScan rs = new ReassignScan(t.db, t.editor);
    assertThat(rs.step()).isEqualTo(ReassignScan.Step.LABEL);
    // not a label at step 1: error, stay
    assertThat(rs.scan("HOME").kind()).isEqualTo(ReassignScan.Kind.ERROR);
    assertThat(rs.step()).isEqualTo(ReassignScan.Step.LABEL);
    ReassignScan.Outcome o = rs.scan(a.assetTag());
    assertThat(o.kind()).isEqualTo(ReassignScan.Kind.FIRST);
    assertThat(rs.firstText()).contains("Pair A");
    // the same code at step 2: error, stay at step 2
    o = rs.scan(a.assetTag());
    assertThat(o.kind()).isEqualTo(ReassignScan.Kind.ERROR);
    assertThat(rs.step()).isEqualTo(ReassignScan.Step.DEVICE);
    // a code of a non-active owner at step 2: error, stay
    Item gone = item("Gone C");
    t.sql("UPDATE items SET status = 'disposed' WHERE asset_tag = '" + gone.assetTag() + "'");
    assertThat(rs.scan(gone.assetTag()).kind()).isEqualTo(ReassignScan.Kind.ERROR);
    assertThat(rs.step()).isEqualTo(ReassignScan.Step.DEVICE);
    // the device: done
    o = rs.scan(b.assetTag());
    assertThat(o.kind()).as(o.message()).isEqualTo(ReassignScan.Kind.DONE);
    assertThat(o.message()).startsWith(a.assetTag() + " → Pair B · " + b.assetTag() + " retired");
    assertThat(o.message()).contains("Pair A is now");
    assertThat(owner(a.assetTag())).isEqualTo("Pair B");
    assertThat(rs.step()).isEqualTo(ReassignScan.Step.LABEL);
    assertThat(rs.moved()).isEqualTo(1);
    // A (new code, active) and B (moved sticker, template unknown) need labels
    assertThat(rs.toPrint()).containsExactlyInAnyOrder(a.id(), b.id());
    // Esc cancels a half pair
    Item x = item("Esc X");
    rs.scan(x.assetTag());
    rs.cancel();
    assertThat(rs.step()).isEqualTo(ReassignScan.Step.LABEL);
    // undo a row
    rs.undo(rs.pairs().get(0));
    assertThat(owner(a.assetTag())).isEqualTo("Pair A");
    assertThat(rs.moved()).isZero();
    assertThat(rs.toPrint()).isEmpty();
  }

  @Test
  void decisionsAreHandedToTheDialog() {
    Item a = item("Sold A");
    Item b = item("Next B");
    t.sql("UPDATE items SET status = 'sold' WHERE asset_tag = '" + a.assetTag() + "'");
    ReassignScan rs = new ReassignScan(t.db, t.editor);
    rs.scan(a.assetTag());
    ReassignScan.Outcome o = rs.scan(b.assetTag());
    assertThat(o.kind()).isEqualTo(ReassignScan.Kind.DECIDE);
    assertThat(o.needsAck()).isTrue();
    assertThat(o.code()).isEqualTo(a.assetTag());
    assertThat(o.to().id()).isEqualTo(b.id());
    assertThat(owner(a.assetTag())).isEqualTo("Sold A");
    assertThat(rs.step()).isEqualTo(ReassignScan.Step.LABEL);
    // never issued at step 1: decision (admin case)
    assertThat(rs.scan("HL-654321").kind()).isEqualTo(ReassignScan.Kind.DECIDE);
  }

  @Test
  void newItemCompletesThePairAndPoolDefault() {
    Item a = item("New A");
    Item c = item("Pool C");
    Item d = item("Pool D");
    ReassignScan rs = new ReassignScan(t.db, t.editor);
    rs.fate(ReassignRequest.OldCodeFate.POOL);
    rs.scan(c.assetTag());
    assertThat(rs.scan(d.assetTag()).kind()).isEqualTo(ReassignScan.Kind.DONE);
    assertThat(tags.stateOf(d.assetTag())).isInstanceOf(TagService.Unclaimed.class);
    rs.scan(a.assetTag());
    Map<String, Object> f = new HashMap<>();
    f.put("name", "Brand new");
    f.put("category_id", "Tool");
    f.put("location_id", home.id());
    Item made = rs.completeNew(a.assetTag(), f, Map.of(), List.of());
    assertThat(made.assetTag()).isEqualTo(a.assetTag());
    assertThat(rs.step()).isEqualTo(ReassignScan.Step.LABEL);
    assertThat(rs.moved()).isEqualTo(2);
  }

  @Test
  void waitingScanMadeBeforeAReassignmentAsks() throws Exception {
    Item a = item("Drift A");
    Item b = item("Drift B");
    String code = a.assetTag();
    Instant scanned = Instant.now();
    Thread.sleep(20);
    assertThat(tags.driftSince(code, scanned)).isEmpty();
    tags.reassign(t.editor, ReassignRequest.move(code, b.id()));
    var d = tags.driftSince(code.replace("-0000", "-"), scanned).orElseThrow();
    assertThat(d.code()).isEqualTo(code);
    assertThat(d.thenItemId()).isEqualTo(a.id());
    assertThat(d.thenName()).isEqualTo("Drift A");
    assertThat(d.thenCodeNow()).isNotEqualTo(code);
    assertThat(d.nowItemId()).isEqualTo(b.id());
    assertThat(d.question())
        .isEqualTo(
            code
                + " was reassigned after this scan. Apply it to Drift A (owner at scan time), to"
                + " Drift B (owner now), or skip it?");
    // a scan made after the reassignment replays without asking; non-tags never ask
    assertThat(tags.driftSince(code, Instant.now().plusSeconds(1))).isEmpty();
    assertThat(tags.driftSince("HOME", scanned)).isEmpty();
  }
}
