package dev.homelabinv.core.filter;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One node of a filter tree (FILTERS.md 8.1): a group of nodes (all / any / none) or a single
 * condition. Every node can be negated. Immutable.
 */
public sealed interface FilterNode permits FilterNode.Group, FilterNode.Cond {
  boolean not();

  /** Group operator: {@code and} (all), {@code or} (any), {@code none} (not any). */
  enum Op {
    AND,
    OR,
    NONE;

    public String key() {
      return name().toLowerCase(Locale.ROOT);
    }

    public static Op of(String s) {
      return valueOf(s.toUpperCase(Locale.ROOT));
    }
  }

  /** A group of conditions and groups. */
  record Group(Op op, List<FilterNode> items, boolean not) implements FilterNode {
    public Group {
      items = List.copyOf(items);
    }

    public static Group and(List<FilterNode> items) {
      return new Group(Op.AND, items, false);
    }

    public Group with(List<FilterNode> newItems) {
      return new Group(op, newItems, not);
    }
  }

  /**
   * A condition: {@code field} (registry key, custom fields as {@code cf:<id>}), {@code cmp}
   * (operator key), {@code value} (string, number, boolean, list, or a map such as {@code {n,
   * unit}} for relative dates), {@code opts} (e.g. {@code inside}).
   */
  record Cond(String field, Cmp cmp, Object value, Map<String, Object> opts, boolean not)
      implements FilterNode {
    public Cond {
      opts = opts == null ? Map.of() : Map.copyOf(opts);
    }

    public static Cond of(String field, Cmp cmp, Object value) {
      return new Cond(field, cmp, value, Map.of(), false);
    }

    public Cond negate() {
      return new Cond(field, cmp, value, opts, !not);
    }

    public boolean opt(String key) {
      return Boolean.TRUE.equals(opts.get(key));
    }
  }

  /** Counts the conditions under {@code n} (FILTERS 8.3: at most 50). */
  static int conditions(FilterNode n) {
    return switch (n) {
      case Cond c -> 1;
      case Group g -> g.items().stream().mapToInt(FilterNode::conditions).sum();
    };
  }

  /** Nesting depth: a lone group is 1 (FILTERS 4.2: at most 4). */
  static int depth(FilterNode n) {
    return switch (n) {
      case Cond c -> 0;
      case Group g -> 1 + g.items().stream().mapToInt(FilterNode::depth).max().orElse(0);
    };
  }
}
