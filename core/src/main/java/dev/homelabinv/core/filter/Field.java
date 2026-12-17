package dev.homelabinv.core.filter;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.jdbi.v3.core.Handle;

/**
 * One filterable field (FILTERS.md 8.2). {@code expr} is the SQL expression over the list's aliases
 * (items: {@code i}, {@code c}, {@code l}, {@code m}, {@code pi}); it is fixed text from the
 * registry, never user input. A field with {@code custom} compiles itself.
 *
 * @param key stable key stored in specs
 * @param shortName name in the text syntax ({@code status}, {@code loc})
 * @param aliases more names the text syntax accepts ({@code location}, {@code category})
 * @param group field-list group (Basics, Place, …)
 * @param label readable English name (the UI uses the bundle key {@code filter.field.<key>})
 * @param type the field type; decides the operators
 * @param expr SQL expression, or for {@link Type#EXISTS} the whole {@code EXISTS (…)} test
 * @param ref what a {@link Type#REF} points at
 * @param future dates mostly in the future (warranty end, due back): {@code <90d} means "within the
 *     next 90 days" rather than "within the last 90"
 * @param choices the values of a {@link Type#CHOICE} field, by stable key
 * @param custom compiles a condition itself (null: generic by type)
 * @param sort SQL expression to sort by (null: not sortable)
 * @param column whether the Items table can show it as a column (FILTERS 3: every column is a
 *     filter; fields marked false are filter-only, e.g. "has notes")
 */
public record Field(
    String key,
    String shortName,
    List<String> aliases,
    String group,
    String label,
    Type type,
    String expr,
    Ref ref,
    boolean future,
    Function<Handle, List<Choice>> choices,
    Custom custom,
    String sort,
    boolean column) {

  /** Field types (FILTERS 3.1). */
  public enum Type {
    TEXT(
        Cmp.CONTAINS,
        EnumSet.of(
            Cmp.CONTAINS,
            Cmp.NOT_CONTAINS,
            Cmp.IS,
            Cmp.IS_NOT,
            Cmp.STARTS,
            Cmp.ENDS,
            Cmp.PATTERN,
            Cmp.ANY_OF,
            Cmp.EMPTY,
            Cmp.NOT_EMPTY)),
    NUMBER(
        Cmp.EQ,
        EnumSet.of(
            Cmp.EQ, Cmp.NE, Cmp.LT, Cmp.LE, Cmp.GT, Cmp.GE, Cmp.BETWEEN, Cmp.EMPTY, Cmp.NOT_EMPTY)),
    MONEY(NUMBER.dflt, NUMBER.ops),
    COUNT(Cmp.GE, EnumSet.of(Cmp.EQ, Cmp.NE, Cmp.LT, Cmp.LE, Cmp.GT, Cmp.GE, Cmp.BETWEEN)),
    DATE(
        Cmp.IS,
        EnumSet.of(
            Cmp.IS,
            Cmp.BEFORE,
            Cmp.AFTER,
            Cmp.BETWEEN,
            Cmp.LAST,
            Cmp.NEXT,
            Cmp.AGO,
            Cmp.AHEAD,
            Cmp.THIS,
            Cmp.EMPTY,
            Cmp.NOT_EMPTY)),
    YESNO(Cmp.YES, EnumSet.of(Cmp.YES, Cmp.NO)),
    CHOICE(Cmp.ANY_OF, EnumSet.of(Cmp.ANY_OF, Cmp.NONE_OF, Cmp.EMPTY, Cmp.NOT_EMPTY)),
    TAGS(Cmp.ANY_OF, EnumSet.of(Cmp.ANY_OF, Cmp.ALL_OF, Cmp.NONE_OF, Cmp.EMPTY)),
    REF(Cmp.IS, EnumSet.of(Cmp.IS, Cmp.IS_NOT, Cmp.ANY_OF, Cmp.NONE_OF, Cmp.EMPTY, Cmp.NOT_EMPTY)),
    EXISTS(Cmp.HAS, EnumSet.of(Cmp.HAS, Cmp.HAS_NOT)),
    /** Plain words (6.1): every word in name, tag code, manufacturer, model, serial, … */
    WORDS(Cmp.CONTAINS, EnumSet.of(Cmp.CONTAINS));

    public final Cmp dflt;
    public final Set<Cmp> ops;

    Type(Cmp dflt, Set<Cmp> ops) {
      this.dflt = dflt;
      this.ops = ops;
    }
  }

  /** What a reference field points at. */
  public enum Ref {
    NONE,
    LOCATION,
    CATEGORY,
    ITEM,
    USER,
    TEMPLATE
  }

  /** One choice value: stable key plus readable label. */
  public record Choice(String key, String label) {}

  /** A field that turns a condition into SQL itself. */
  @FunctionalInterface
  public interface Custom {
    String sql(FilterNode.Cond c, FilterCompiler.Ctx ctx);
  }

  public boolean accepts(Cmp cmp) {
    return type.ops.contains(cmp);
  }

  /** All names the text syntax accepts for this field, short name first. */
  public List<String> names() {
    java.util.List<String> n = new java.util.ArrayList<>();
    n.add(shortName);
    n.addAll(aliases);
    if (!n.contains(key)) {
      n.add(key);
    }
    return n;
  }

  /** Builder, so the registry reads like a table. */
  public static Builder of(String key, String shortName, Type type, String label) {
    return new Builder(key, shortName, type, label);
  }

  /** Builds a {@link Field}. */
  public static final class Builder {
    private final String key;
    private final String shortName;
    private final Type type;
    private final String label;
    private List<String> aliases = List.of();
    private String group = "Basics";
    private String expr;
    private Ref ref = Ref.NONE;
    private boolean future;
    private Function<Handle, List<Choice>> choices;
    private Custom custom;
    private String sort;
    private boolean column = true;

    Builder(String key, String shortName, Type type, String label) {
      this.key = key;
      this.shortName = shortName;
      this.type = type;
      this.label = label;
    }

    public Builder aliases(String... a) {
      aliases = List.of(a);
      return this;
    }

    public Builder group(String g) {
      group = g;
      return this;
    }

    public Builder expr(String e) {
      expr = e;
      return this;
    }

    public Builder ref(Ref r) {
      ref = r;
      return this;
    }

    public Builder future() {
      future = true;
      return this;
    }

    public Builder choices(Function<Handle, List<Choice>> c) {
      choices = c;
      return this;
    }

    public Builder choices(List<Choice> c) {
      choices = h -> c;
      return this;
    }

    public Builder custom(Custom c) {
      custom = c;
      return this;
    }

    public Builder sort(String s) {
      sort = s;
      return this;
    }

    public Builder filterOnly() {
      column = false;
      return this;
    }

    public Field build() {
      return new Field(
          key,
          shortName,
          aliases,
          group,
          label,
          type,
          expr,
          ref,
          future,
          choices,
          custom,
          sort == null && column && type != Type.EXISTS && type != Type.WORDS ? expr : sort,
          column && type != Type.EXISTS && type != Type.WORDS);
    }
  }
}
