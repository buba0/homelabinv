package dev.homelabinv.desktop.filter;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.filter.Cmp;
import dev.homelabinv.core.filter.FilterNode;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterNode.Group;
import dev.homelabinv.core.filter.FilterNode.Op;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ItemFields;
import dev.homelabinv.core.filter.Resolver;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** FILTERS.md 4.3 (chips ↔ builder, Simplify) and the chip texts of 2.1. */
class FilterTreesTest {
  static final Cond A = Cond.of("name", Cmp.CONTAINS, "a");
  static final Cond B = Cond.of("model", Cmp.CONTAINS, "b");

  static FilterSpec spec(FilterNode... n) {
    return FilterSpec.of("items", n);
  }

  @Test
  void chipsAreAPlainAndOfConditions() {
    assertThat(FilterTrees.isChips(spec(A, B))).isTrue();
    assertThat(FilterTrees.isChips(spec(A.negate()))).isTrue();
    assertThat(FilterTrees.isChips(spec(new Group(Op.OR, List.of(A, B), false)))).isFalse();
    assertThat(FilterTrees.isChips(FilterSpec.empty("items"))).isTrue();
  }

  @Test
  void simplifyRemovesEmptyAndSingleGroupsAndDoubleNots() {
    FilterSpec messy =
        spec(
            Group.and(List.of()),
            new Group(Op.OR, List.of(A), false),
            new Group(Op.AND, List.of(B.negate()), true),
            new Group(Op.NONE, List.of(Cond.of("serial_number", Cmp.IS, "x")), false));
    FilterSpec s = FilterTrees.simplify(messy);
    assertThat(s.root().items())
        .containsExactly(A, B, Cond.of("serial_number", Cmp.IS, "x").negate());
    assertThat(FilterTrees.isChips(s)).isTrue();
  }

  @Test
  void simplifyFlattensAndInAndAndKeepsRealOrs() {
    Group or = new Group(Op.OR, List.of(A, B), false);
    FilterSpec s = FilterTrees.simplify(spec(Group.and(List.of(A, Group.and(List.of(B)))), or));
    assertThat(s.root().items()).containsExactly(A, B, or);
    assertThat(FilterTrees.isChips(s)).isFalse();
    // not (none of x, y) = any of x, y
    FilterSpec n = FilterTrees.simplify(spec(new Group(Op.NONE, List.of(A, B), true)));
    assertThat(n.root().items()).containsExactly(or);
  }

  @Test
  void combineAddsTypedConditionsAtTheTop() {
    FilterSpec c = FilterTrees.combine(spec(A), spec(B));
    assertThat(c.root().items()).containsExactly(A, B);
    assertThat(FilterTrees.conditions(c)).isEqualTo(2);
    assertThat(FilterTrees.remove(c, 0).root().items()).containsExactly(B);
    assertThat(FilterTrees.replace(c, 1, A).root().items()).containsExactly(A, A);
  }

  @Test
  void chipTexts() {
    var reg = ItemFields.builtInRegistry();
    assertThat(ChipText.of(reg, Cond.of("status", Cmp.ANY_OF, List.of("in_stock")), Resolver.NONE))
        .startsWith("Status: ");
    assertThat(
            ChipText.of(
                reg,
                Cond.of("warranty_end", Cmp.NEXT, Map.of("n", 90, "unit", "d")),
                Resolver.NONE))
        .isEqualTo("Warranty end: in the next 90 days");
    assertThat(ChipText.of(reg, Cond.of("price", Cmp.GT, "500"), Resolver.NONE))
        .isEqualTo("Purchase price: > 500");
    assertThat(
            ChipText.of(
                reg,
                new Cond(
                    "location", Cmp.IS, java.util.UUID.randomUUID().toString(), Map.of(), false),
                Resolver.NONE))
        .isEqualTo("Location: … (+ inside)");
    assertThat(ChipText.of(reg, Cond.of("name", Cmp.CONTAINS, "x").negate(), Resolver.NONE))
        .isEqualTo("Not Name: contains x");
    assertThat(ChipText.number(1204)).isEqualTo("1 204");
  }
}
