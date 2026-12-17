package dev.homelabinv.desktop.filter;

import dev.homelabinv.core.filter.FilterNode;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterNode.Group;
import dev.homelabinv.core.filter.FilterNode.Op;
import dev.homelabinv.core.filter.FilterSpec;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure helpers on filter trees for the bar and the builder (FILTERS.md 4.3): chips or custom,
 * Simplify, combining chips with typed text.
 */
public final class FilterTrees {
  private FilterTrees() {}

  /**
   * True when the spec shows as chips: a plain (not negated) AND of single conditions. A negated
   * single condition is still a chip ("Not Status: Retired").
   */
  public static boolean isChips(FilterSpec spec) {
    Group r = spec.root();
    if (r.op() != Op.AND || r.not()) {
      return false;
    }
    for (FilterNode n : r.items()) {
      if (!(n instanceof Cond)) {
        return false;
      }
    }
    return true;
  }

  /** Number of conditions in the spec. */
  public static int conditions(FilterSpec spec) {
    return count(spec.root());
  }

  private static int count(FilterNode n) {
    return switch (n) {
      case Cond c -> 1;
      case Group g -> g.items().stream().mapToInt(FilterTrees::count).sum();
    };
  }

  /** Every top-level node of {@code add} ANDed onto {@code base} (chips + typed text, 9.1). */
  public static FilterSpec combine(FilterSpec base, FilterSpec add) {
    if (add == null || add.isEmpty()) {
      return base;
    }
    FilterSpec out = base;
    if (add.root().op() == Op.AND && !add.root().not()) {
      for (FilterNode n : add.root().items()) {
        out = out.and(n);
      }
      return out;
    }
    return out.and(add.root());
  }

  /** The spec with {@code node} replaced at top-level index {@code i}. */
  public static FilterSpec replace(FilterSpec spec, int i, FilterNode node) {
    List<FilterNode> items = new ArrayList<>(spec.root().items());
    items.set(i, node);
    return new FilterSpec(spec.v(), spec.screen(), spec.root().with(items));
  }

  /** The spec without its top-level item {@code i}. */
  public static FilterSpec remove(FilterSpec spec, int i) {
    List<FilterNode> items = new ArrayList<>(spec.root().items());
    items.remove(i);
    return new FilterSpec(spec.v(), spec.screen(), spec.root().with(items));
  }

  /**
   * Simplify (4.3): drops empty groups, unwraps groups of one, turns a NONE of one into a negated
   * child, removes double NOTs and flattens AND inside AND (OR inside OR). The result reads the
   * same.
   */
  public static FilterSpec simplify(FilterSpec spec) {
    FilterNode n = simplify(spec.root());
    Group root;
    if (n == null) {
      root = Group.and(List.of());
    } else if (n instanceof Group g && g.op() == Op.AND && !g.not()) {
      root = g;
    } else {
      root = Group.and(List.of(n));
    }
    return new FilterSpec(spec.v(), spec.screen(), root);
  }

  static FilterNode simplify(FilterNode n) {
    return switch (n) {
      case Cond c -> c;
      case Group g -> simplifyGroup(g);
    };
  }

  private static FilterNode simplifyGroup(Group g) {
    List<FilterNode> items = new ArrayList<>();
    for (FilterNode child : g.items()) {
      FilterNode s = simplify(child);
      if (s == null) {
        continue;
      }
      // AND in AND, OR in OR (not negated): lift the children
      if (s instanceof Group sg
          && !sg.not()
          && sg.op() == g.op()
          && (g.op() == Op.AND || g.op() == Op.OR)) {
        items.addAll(sg.items());
      } else {
        items.add(s);
      }
    }
    if (items.isEmpty()) {
      return null;
    }
    boolean not = g.not();
    Op op = g.op();
    if (items.size() == 1) {
      FilterNode only = items.get(0);
      if (op == Op.NONE) {
        not = !not; // none of (x) = not x
      }
      return not ? negate(only) : only;
    }
    if (op == Op.NONE && not) {
      // not none of = any of
      return new Group(Op.OR, items, false);
    }
    return new Group(op, items, not);
  }

  /** The node negated, cancelling a double NOT. */
  static FilterNode negate(FilterNode n) {
    return switch (n) {
      case Cond c -> c.negate();
      case Group g -> new Group(g.op(), g.items(), !g.not());
    };
  }
}
