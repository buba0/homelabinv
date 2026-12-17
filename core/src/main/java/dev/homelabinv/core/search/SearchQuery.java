package dev.homelabinv.core.search;

import java.util.List;

/** Parsed filter text (SPEC 10.2): {@code key:value} filters ANDed, plus free text words. */
public record SearchQuery(List<Filter> filters, List<String> words) {
  /** Comparison in a filter value: {@code warranty:<90d}, {@code price:>500}. */
  public enum Op {
    EQ("="),
    LT("<"),
    LE("<="),
    GT(">"),
    GE(">=");

    public final String sql;

    Op(String sql) {
      this.sql = sql;
    }
  }

  /** One {@code [-]key:[op]value[,value…]} token. */
  public record Filter(String key, boolean negated, Op op, List<String> values, int position) {
    public String value() {
      return values.get(0);
    }
  }

  public static final SearchQuery EMPTY = new SearchQuery(List.of(), List.of());

  public boolean isEmpty() {
    return filters.isEmpty() && words.isEmpty();
  }

  public boolean has(String key) {
    return filters.stream().anyMatch(f -> f.key().equals(key));
  }
}
