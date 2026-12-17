package dev.homelabinv.core.filter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The fields of one list screen (FILTERS.md 8.2), looked up by stable key or by any text-syntax
 * name. Anything not in here is refused (8.3: filter and sort only from an allow-list).
 */
public final class FieldRegistry {
  private final String screen;
  private final List<Field> fields;
  private final Map<String, Field> byKey = new LinkedHashMap<>();
  private final Map<String, Field> byName = new LinkedHashMap<>();

  public FieldRegistry(String screen, List<Field> fields) {
    this.screen = screen;
    this.fields = List.copyOf(fields);
    for (Field f : fields) {
      byKey.put(f.key(), f);
      for (String n : f.names()) {
        byName.putIfAbsent(n.toLowerCase(Locale.ROOT), f);
      }
    }
  }

  public String screen() {
    return screen;
  }

  public List<Field> fields() {
    return fields;
  }

  public Optional<Field> byKey(String key) {
    return Optional.ofNullable(byKey.get(key));
  }

  /** A field by text-syntax name ({@code loc}, {@code location}) or key. */
  public Optional<Field> byName(String name) {
    if (name == null) {
      return Optional.empty();
    }
    String n = name.toLowerCase(Locale.ROOT);
    Field f = byName.get(n);
    if (f == null && n.startsWith("custom.")) {
      f = byName.get("cf." + n.substring("custom.".length()));
    }
    return Optional.ofNullable(f);
  }

  /** Fields that can be table columns (the same list the filter uses, FILTERS 3). */
  public List<Field> columns() {
    return fields.stream().filter(Field::column).toList();
  }

  /** The sort expression for a field key, or empty if the field can't be sorted (allow-list). */
  public Optional<String> sortExpr(String key) {
    return byKey(key).map(Field::sort);
  }

  /** "Did you mean warranty?" for an unknown name (6.1). */
  public Optional<String> suggest(String name) {
    String n = name.toLowerCase(Locale.ROOT);
    String best = null;
    int bestD = 3;
    for (String k : byName.keySet()) {
      int d = distance(n, k);
      if (d < bestD) {
        bestD = d;
        best = k;
      }
    }
    return Optional.ofNullable(best);
  }

  /** Names grouped for the field list and {@code inv filter fields}. */
  public Map<String, List<Field>> grouped() {
    Map<String, List<Field>> g = new LinkedHashMap<>();
    for (Field f : fields) {
      if (f.type() != Field.Type.WORDS) {
        g.computeIfAbsent(f.group(), k -> new ArrayList<>()).add(f);
      }
    }
    return g;
  }

  private static int distance(String a, String b) {
    int[] prev = new int[b.length() + 1];
    int[] cur = new int[b.length() + 1];
    for (int j = 0; j <= b.length(); j++) {
      prev[j] = j;
    }
    for (int i = 1; i <= a.length(); i++) {
      cur[0] = i;
      for (int j = 1; j <= b.length(); j++) {
        int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
        cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
      }
      int[] t = prev;
      prev = cur;
      cur = t;
    }
    return prev[b.length()];
  }
}
