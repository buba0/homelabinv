package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.ConditionDef;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.i18n.Labels;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.SearchService;
import dev.homelabinv.core.service.LocationService.LocationInput;
import dev.homelabinv.core.testing.TestDb;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** FIXES F-03: custom condition states, kept in step with the older ENUM column. */
class ConditionsIT {
  static TestDb t;
  static ConditionService conds;
  static ItemService items;
  static Location room;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("conds");
    conds = new ConditionService(t.db);
    items = new ItemService(t.db);
    LocationService ls = new LocationService(t.db);
    Location site =
        ls.create(
            t.editor,
            new LocationInput(
                "Home", "HOME", LocationType.SITE, null, null, null, null, false, null));
    room =
        ls.create(
            t.editor,
            new LocationInput(
                "Lab", "LAB", LocationType.ROOM, site.id(), null, null, null, false, null));
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static Item add(String name, String cond) {
    Map<String, Object> f = new HashMap<>();
    f.put("name", name);
    f.put("category", "Tool");
    f.put("location_id", room.id());
    if (cond != null) {
      f.put("condition", cond);
    }
    return items.create(t.editor, f, Map.of(), List.of());
  }

  static List<String> names(String q) {
    return new SearchService(t.db)
        .page(q, Sort.parse("name"), null, 100).rows().stream().map(r -> r.item().name()).toList();
  }

  @Test
  void customConditionsAppearInFormsFiltersAndLabels() {
    ConditionDef refurb = conds.create(t.editor, "Refurbished", "#16a34a", false, false);
    assertThat(refurb.code()).isEqualTo("refurbished");
    assertThat(refurb.legacyCode()).isEqualTo("good");
    Item a = add("Refurb drill", "Refurbished");
    assertThat(a.condition()).isEqualTo(new Condition("refurbished"));
    conds.list(); // refreshes the label cache
    assertThat(Labels.of(a.condition())).isEqualTo("Refurbished");
    assertThat(names("cond:refurbished")).containsExactly("Refurb drill");
    assertThat(names("cond:Refurbished")).containsExactly("Refurb drill");
    // the older column holds the legacy code
    String legacy =
        t.db
            .jdbi()
            .withHandle(
                h ->
                    h.createQuery("SELECT item_condition FROM items WHERE id = :i")
                        .bind("i", a.id())
                        .mapTo(String.class)
                        .one());
    assertThat(legacy).isEqualTo("good");
    assertThatThrownBy(() -> add("Bad", "Sparkly")).hasMessageContaining("Unknown condition");
  }

  @Test
  void countsAsFaultyFeedsTheFaultyFilterAndTheDashboard() {
    conds.create(t.editor, "Dead on arrival", "#7f1d1d", true, false);
    add("DOA switch", "Dead on arrival");
    add("Fine switch", "good");
    assertThat(names("cond:faulty")).contains("DOA switch").doesNotContain("Fine switch");
    // the seeded saved view's query
    assertThat(names("cond:faulty,for_parts")).contains("DOA switch");
    assertThat(new DashboardService(t.db).load().attention().faulty()).isGreaterThanOrEqualTo(1);
  }

  @Test
  void anOlderClientChangingTheEnumWins() {
    ConditionDef cosmetic = conds.create(t.editor, "Cosmetic damage", null, false, false);
    Item it = add("Scratched NAS", "Cosmetic damage");
    assertThat(items.get(it.id()).condition().code()).isEqualTo(cosmetic.code());
    // a schema-5 client only knows item_condition
    t.db
        .jdbi()
        .useHandle(
            h -> h.execute("UPDATE items SET item_condition = 'worn' WHERE id = ?", it.id()));
    assertThat(items.get(it.id()).condition()).isEqualTo(Condition.WORN);
    assertThat(names("cond:worn")).contains("Scratched NAS");
  }

  @Test
  void defaultsDeleteAndMerge() {
    Item plain = add("Plain", null);
    assertThat(plain.condition()).isEqualTo(Condition.GOOD);
    ConditionDef untested = conds.create(t.editor, "Untested", null, false, true);
    assertThat(add("Fresh", null).condition()).isEqualTo(new Condition("untested"));
    ConditionDef spare = conds.create(t.editor, "Spare state", null, false, false);
    Item s = add("With spare state", "Spare state");
    assertThatThrownBy(() -> conds.delete(t.admin, spare.id())).hasMessageContaining("used by 1");
    ConditionDef good =
        conds.list().stream().filter(d -> d.code().equals("good")).findFirst().orElseThrow();
    assertThatThrownBy(() -> conds.delete(t.admin, good.id())).hasMessageContaining("built in");
    assertThat(conds.merge(t.admin, spare.id(), untested.id())).isEqualTo(1);
    assertThat(items.get(s.id()).condition()).isEqualTo(new Condition("untested"));
    // back to Good as default, then an unused custom one can go
    conds.update(
        t.editor,
        new ConditionDef(
            good.id(),
            good.code(),
            good.label(),
            good.color(),
            good.sortOrder(),
            good.faulty(),
            true,
            true,
            good.legacyCode()));
    ConditionDef unused = conds.create(t.editor, "Unused one", null, false, false);
    conds.delete(t.admin, unused.id());
    assertThat(conds.list()).extracting(ConditionDef::code).doesNotContain("unused_one");
  }

  @Test
  void lendingAndReturningUsesTheTable() {
    conds.create(t.editor, "Needs cleaning", null, false, false);
    Item it = add("Loaner", "good");
    var st = new StatusService(t.db);
    st.change(
        t.editor,
        new StatusService.Change(
            it.id(), it.version(), Status.LENT_OUT, Map.of("borrower", "Ann"), false, null, null));
    Item lent = items.get(it.id());
    st.change(
        t.editor,
        new StatusService.Change(
            lent.id(),
            lent.version(),
            Status.IN_STOCK,
            Map.of("condition_in", "Needs cleaning"),
            false,
            null,
            null));
    assertThat(items.get(it.id()).condition()).isEqualTo(new Condition("needs_cleaning"));
  }
}
