package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterNode.Group;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.statement.SqlStatement;

/**
 * Turns a filter tree into a SQL {@code WHERE} (FILTERS.md 8.3). Field expressions come from the
 * registry; every value is a bind parameter. Unknown fields or operators are refused. Unfinished
 * conditions (no value yet, 4.2) are left out and counted.
 */
public final class FilterCompiler {
  /** Limits (8.3). */
  public static final int MAX_CONDITIONS = 50;

  public static final int MAX_DEPTH = 4;
  public static final int MAX_TEXT = 200;
  public static final int MAX_LIST = 1000;

  /** A compiled filter: SQL text with named parameters and list parameters. */
  public record Where(
      String sql,
      Map<String, Object> params,
      Map<String, List<?>> lists,
      boolean mentionsArchived,
      int unfinished,
      List<String> broken) {
    public <S extends SqlStatement<S>> S bind(S q) {
      params.forEach(q::bind);
      lists.forEach(q::bindList);
      return q;
    }
  }

  private final FieldRegistry registry;
  private final ZoneId zone;
  private final Resolver resolver;

  public FilterCompiler(FieldRegistry registry, ZoneId zone) {
    this(registry, zone, Resolver.NONE);
  }

  /**
   * With a resolver, conditions on deleted locations, categories, items or users are kept in the
   * filter but ignored in the result and listed in {@link Where#broken()} (FILTERS 8.5).
   */
  public FilterCompiler(FieldRegistry registry, ZoneId zone, Resolver resolver) {
    this.registry = registry;
    this.zone = zone;
    this.resolver = resolver;
  }

  /** Compiles {@code root}; {@code TRUE} when nothing (finished) is in it. */
  public Where compile(FilterNode root) {
    if (root != null && FilterNode.conditions(root) > MAX_CONDITIONS) {
      throw new FilterException("A filter can have at most " + MAX_CONDITIONS + " conditions.");
    }
    if (root != null && FilterNode.depth(root) > MAX_DEPTH) {
      throw new FilterException("Groups can be nested at most " + MAX_DEPTH + " levels deep.");
    }
    Ctx ctx = new Ctx(LocalDate.now(zone));
    String sql = root == null ? null : ctx.node(root);
    return new Where(
        sql == null ? "TRUE" : sql,
        ctx.params,
        ctx.lists,
        ctx.archived,
        ctx.unfinished,
        List.copyOf(ctx.broken));
  }

  /** Compilation state, also handed to fields that compile themselves. */
  public final class Ctx {
    final Map<String, Object> params;
    final Map<String, List<?>> lists;
    final LocalDate today;
    boolean archived;
    int unfinished;
    final List<String> broken = new ArrayList<>();
    private final int[] n;

    Ctx(LocalDate today) {
      this.today = today;
      this.params = new LinkedHashMap<>();
      this.lists = new LinkedHashMap<>();
      this.n = new int[1];
    }

    /** A context sharing {@code parent}'s parameters (a sub-filter on another screen). */
    Ctx(LocalDate today, Ctx parent) {
      this.today = today;
      this.params = parent.params;
      this.lists = parent.lists;
      this.n = parent.n;
    }

    /**
     * Compiles {@code node} against another screen's registry into this query (FILTERS 7.1:
     * "changes to items matching an Items filter"). Parameters share this context's names.
     */
    public String sub(FieldRegistry reg, FilterNode node) {
      if (FilterNode.depth(node) > MAX_DEPTH) {
        throw new FilterException("Groups can be nested at most " + MAX_DEPTH + " levels deep.");
      }
      Ctx c = new FilterCompiler(reg, zone, resolver).new Ctx(today, this);
      String s = c.node(node);
      unfinished += c.unfinished;
      broken.addAll(c.broken);
      return s == null ? "TRUE" : s;
    }

    /** The resolver (sub-filters typed as text are parsed through it). */
    public Resolver resolver() {
      return resolver;
    }

    /** A bind parameter for {@code v}. */
    public String p(Object v) {
      String name = "f" + n[0]++;
      params.put(name, v);
      return ":" + name;
    }

    /** A bind list for {@code v}. */
    public String pl(List<?> v) {
      if (v.size() > MAX_LIST) {
        throw new FilterException("A list can have at most " + MAX_LIST + " values.");
      }
      String name = "fl" + n[0]++;
      lists.put(name, v);
      return "<" + name + ">";
    }

    String node(FilterNode node) {
      String s =
          switch (node) {
            case Group g -> group(g);
            case Cond c -> cond(c);
          };
      if (s == null) {
        return null;
      }
      return node.not() ? "NOT (" + s + ")" : s;
    }

    private String group(Group g) {
      List<String> parts = new ArrayList<>();
      for (FilterNode i : g.items()) {
        String s = node(i);
        if (s != null) {
          parts.add(s);
        }
      }
      if (parts.isEmpty()) {
        return null;
      }
      return switch (g.op()) {
        case AND -> "(" + String.join(" AND ", parts) + ")";
        case OR -> "(" + String.join(" OR ", parts) + ")";
        case NONE -> "NOT (" + String.join(" OR ", parts) + ")";
      };
    }

    private String cond(Cond given) {
      Cond c = given;
      String fieldKey = given.field();
      Field f =
          registry
              .byKey(c.field())
              .orElseThrow(() -> new FilterException("No field '" + fieldKey + "'."));
      if (!f.accepts(c.cmp())) {
        throw new FilterException(f.label() + " can't use '" + c.cmp().label() + "'.");
      }
      if (!c.cmp().unary() && c.cmp() != Cmp.THIS && empty(c.value())) {
        unfinished++;
        return null;
      }
      if (f.ref() != Field.Ref.NONE && !c.cmp().unary()) {
        List<String> kept = new ArrayList<>();
        List<String> all = strings(c.value());
        for (String v : all) {
          UUID id;
          try {
            id = UUID.fromString(v);
          } catch (IllegalArgumentException e) {
            kept.add(v); // not an id: reported below as before
            continue;
          }
          if (resolver.exists(f.ref(), id)) {
            kept.add(v);
          }
        }
        if (kept.isEmpty()) {
          broken.add(f.label());
          return null;
        }
        if (kept.size() < all.size()) {
          broken.add(f.label());
          Object value = c.value() instanceof List<?> ? List.copyOf(kept) : kept.get(0);
          c = new Cond(c.field(), c.cmp(), value, c.opts(), c.not());
        }
      }
      if (f.key().equals("archived")
          || f.key().equals("had_code")
          || (f.key().equals("status") && archivedStatus(c))) {
        archived = true;
      }
      if (f.custom() != null) {
        return f.custom().sql(c, this);
      }
      return generic(f, c);
    }

    private boolean archivedStatus(Cond c) {
      if (c.cmp() != Cmp.ANY_OF) {
        return false;
      }
      for (String v : strings(c.value())) {
        try {
          if (dev.homelabinv.core.domain.Status.parse(v).archived()) {
            return true;
          }
        } catch (IllegalArgumentException e) {
          // unknown status: refused below
        }
      }
      return false;
    }

    private String generic(Field f, Cond c) {
      String e = f.expr();
      return switch (f.type()) {
        case TEXT -> text(e, c);
        case NUMBER, MONEY, COUNT -> number(e, c);
        case DATE -> date(e, c, f.future());
        case YESNO -> c.cmp() == Cmp.YES ? "(" + e + ")" : "NOT (COALESCE(" + e + ", FALSE))";
        case CHOICE -> choice(e, c);
        case TAGS -> choice(e, c);
        case REF -> ref(f, e, c);
        case EXISTS -> c.cmp() == Cmp.HAS ? e : "NOT " + e;
        case WORDS -> words(c);
      };
    }

    // ------------------------------------------------------------------ text

    String text(String e, Cond c) {
      return switch (c.cmp()) {
        case EMPTY -> "(" + e + " IS NULL OR " + e + " = '')";
        case NOT_EMPTY -> "(" + e + " IS NOT NULL AND " + e + " <> '')";
        case ANY_OF -> e + " IN (" + pl(strings(c.value())) + ")";
        case IS -> e + " = " + p(str(c.value()));
        case IS_NOT -> "(" + e + " IS NULL OR " + e + " <> " + p(str(c.value())) + ")";
        case CONTAINS -> e + " LIKE " + p("%" + escape(str(c.value())) + "%");
        case NOT_CONTAINS ->
            "("
                + e
                + " IS NULL OR "
                + e
                + " NOT LIKE "
                + p("%" + escape(str(c.value())) + "%")
                + ")";
        case STARTS -> e + " LIKE " + p(escape(str(c.value())) + "%");
        case ENDS -> e + " LIKE " + p("%" + escape(str(c.value())));
        case PATTERN -> e + " LIKE " + p(wildcards(str(c.value())));
        default -> throw bad(c);
      };
    }

    // ---------------------------------------------------------------- number

    String number(String e, Cond c) {
      return switch (c.cmp()) {
        case EMPTY -> e + " IS NULL";
        case NOT_EMPTY -> e + " IS NOT NULL";
        case BETWEEN -> {
          List<BigDecimal> r = numbers(c.value());
          if (r.size() != 2) {
            throw new FilterException("Between needs two numbers.");
          }
          yield e + " BETWEEN " + p(r.get(0)) + " AND " + p(r.get(1));
        }
        case EQ -> e + " = " + p(num(c.value()));
        case NE -> "(" + e + " IS NULL OR " + e + " <> " + p(num(c.value())) + ")";
        case LT -> e + " < " + p(num(c.value()));
        case LE -> e + " <= " + p(num(c.value()));
        case GT -> e + " > " + p(num(c.value()));
        case GE -> e + " >= " + p(num(c.value()));
        default -> throw bad(c);
      };
    }

    // ------------------------------------------------------------------ date

    String date(String e, Cond c, boolean future) {
      return switch (c.cmp()) {
        case EMPTY -> e + " IS NULL";
        case NOT_EMPTY -> e + " IS NOT NULL";
        case IS -> {
          LocalDate[] r = day(str(c.value()));
          yield range(e, r[0], r[1]);
        }
        case BEFORE -> e + " < " + p(day(str(c.value()))[0]);
        case AFTER -> e + " >= " + p(day(str(c.value()))[1]);
        case BETWEEN -> {
          List<String> r = strings(c.value());
          if (r.size() != 2) {
            throw new FilterException("Between needs two dates.");
          }
          yield range(e, day(r.get(0))[0], day(r.get(1))[1]);
        }
        case LAST -> range(e, DateValue.minus(today, rel(c)), today.plusDays(1));
        case NEXT -> range(e, today, DateValue.plus(today, rel(c)).plusDays(1));
        case AGO -> e + " < " + p(DateValue.minus(today, rel(c)));
        case AHEAD -> e + " >= " + p(DateValue.plus(today, rel(c)).plusDays(1));
        case THIS -> {
          String unit = c.value() == null ? "month" : str(c.value()).toLowerCase(Locale.ROOT);
          LocalDate from =
              switch (unit) {
                case "week", "w" -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                case "year", "y" -> today.withDayOfYear(1);
                default -> today.withDayOfMonth(1);
              };
          LocalDate to =
              switch (unit) {
                case "week", "w" -> from.plusWeeks(1);
                case "year", "y" -> from.plusYears(1);
                default -> from.plusMonths(1);
              };
          yield range(e, from, to);
        }
        default -> throw bad(c);
      };
    }

    /** A day, month or year as [from, to); "today", "yesterday", "tomorrow" move with time. */
    private LocalDate[] day(String v) {
      LocalDate d =
          switch (v.toLowerCase(Locale.ROOT)) {
            case "today" -> today;
            case "yesterday" -> today.minusDays(1);
            case "tomorrow" -> today.plusDays(1);
            default -> null;
          };
      return d == null ? DateValue.range(v) : new LocalDate[] {d, d.plusDays(1)};
    }

    /** [from, to): from inclusive, to exclusive. */
    private String range(String e, LocalDate from, LocalDate to) {
      return "(" + e + " >= " + p(from) + " AND " + e + " < " + p(to) + ")";
    }

    private DateValue.Rel rel(Cond c) {
      return DateValue.rel(c.value());
    }

    // ---------------------------------------------------------------- choice

    String choice(String e, Cond c) {
      return switch (c.cmp()) {
        case EMPTY -> "(" + e + " IS NULL OR " + e + " = '')";
        case NOT_EMPTY -> "(" + e + " IS NOT NULL AND " + e + " <> '')";
        case ANY_OF, ALL_OF -> e + " IN (" + pl(strings(c.value())) + ")";
        case NONE_OF -> "(" + e + " IS NULL OR " + e + " NOT IN (" + pl(strings(c.value())) + "))";
        default -> throw bad(c);
      };
    }

    /**
     * A choice answered by an {@code EXISTS} with {@code %s} where the value list goes; {@code
     * lower}: values compared lower-case.
     */
    public String membership(Cond c, String existsTemplate, boolean lower) {
      if (c.cmp() == Cmp.EMPTY || c.cmp() == Cmp.NOT_EMPTY) {
        String any =
            String.format(Locale.ROOT, existsTemplate.replace(" IN (%s)", " IS NOT NULL%s"), "");
        return c.cmp() == Cmp.EMPTY ? "NOT " + any : any;
      }
      List<String> v = strings(c.value());
      if (lower) {
        v = v.stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
      }
      String sql = String.format(Locale.ROOT, existsTemplate, pl(v));
      return c.cmp() == Cmp.NONE_OF ? "NOT " + sql : sql;
    }

    /** Tags (many): any / all / none of, or none at all. {@code %s} takes the extra condition. */
    public String tagMembership(Cond c, String existsTemplate, String col) {
      return switch (c.cmp()) {
        case EMPTY -> "NOT " + String.format(Locale.ROOT, existsTemplate, "");
        case ANY_OF ->
            String.format(
                Locale.ROOT, existsTemplate, " AND " + col + " IN (" + pl(lower(c)) + ")");
        case NONE_OF ->
            "NOT "
                + String.format(
                    Locale.ROOT, existsTemplate, " AND " + col + " IN (" + pl(lower(c)) + ")");
        case ALL_OF -> {
          List<String> parts = new ArrayList<>();
          for (String v : lower(c)) {
            parts.add(String.format(Locale.ROOT, existsTemplate, " AND " + col + " = " + p(v)));
          }
          yield "(" + String.join(" AND ", parts) + ")";
        }
        default -> throw bad(c);
      };
    }

    private List<String> lower(Cond c) {
      return strings(c.value()).stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
    }

    /** A multi-choice custom field (JSON array, or a single string). */
    public String jsonArrayMembership(String raw, Cond c) {
      return switch (c.cmp()) {
        case EMPTY ->
            "("
                + raw
                + " IS NULL OR JSON_LENGTH("
                + raw
                + ") = 0 OR JSON_UNQUOTE("
                + raw
                + ") = '')";
        case ANY_OF, NONE_OF, ALL_OF -> {
          List<String> parts = new ArrayList<>();
          for (String v : strings(c.value())) {
            String pv = p(v);
            parts.add(
                "(JSON_CONTAINS("
                    + raw
                    + ", JSON_QUOTE("
                    + pv
                    + ")) OR JSON_UNQUOTE("
                    + raw
                    + ") = "
                    + pv
                    + ")");
          }
          String joined = String.join(c.cmp() == Cmp.ALL_OF ? " AND " : " OR ", parts);
          yield c.cmp() == Cmp.NONE_OF
              ? "NOT COALESCE((" + joined + "), FALSE)"
              : "(" + joined + ")";
        }
        default -> throw bad(c);
      };
    }

    // ------------------------------------------------------------ references

    private String ref(Field f, String e, Cond c) {
      if (c.cmp() == Cmp.EMPTY) {
        return e + " IS NULL";
      }
      if (c.cmp() == Cmp.NOT_EMPTY) {
        return e + " IS NOT NULL";
      }
      List<UUID> ids = ids(c);
      boolean inside = c.opts().containsKey("inside") ? c.opt("inside") : defaultInside(f);
      String in;
      if (inside && f.ref() == Field.Ref.LOCATION && e.equals("i.location_id")) {
        in = locationInside(ids);
      } else if (inside && f.ref() == Field.Ref.LOCATION) {
        in = e + " IN (" + locationSubtree(ids) + ")";
      } else if (inside && f.ref() == Field.Ref.CATEGORY) {
        in = e + " IN (" + categoryTree(ids) + ")";
      } else {
        in = e + " IN (" + pl(ids) + ")";
      }
      boolean negated = c.cmp() == Cmp.IS_NOT || c.cmp() == Cmp.NONE_OF;
      return negated ? "(" + e + " IS NULL OR NOT " + in + ")" : in;
    }

    private boolean defaultInside(Field f) {
      return f.ref() == Field.Ref.LOCATION || f.ref() == Field.Ref.CATEGORY;
    }

    private String locationInside(List<UUID> ids) {
      List<String> ors = new ArrayList<>();
      for (UUID id : ids) {
        ors.add(
            "l.path LIKE CONCAT((SELECT lx.path FROM locations lx WHERE lx.id = "
                + p(id)
                + "), '%')");
      }
      return "(" + String.join(" OR ", ors) + ")";
    }

    /** Ids of the given locations and everything inside them (any list, not only Items). */
    public String locationSubtree(List<UUID> ids) {
      List<String> ors = new ArrayList<>();
      for (UUID id : ids) {
        ors.add(
            "ld.path LIKE CONCAT((SELECT lx.path FROM locations lx WHERE lx.id = "
                + p(id)
                + "), '%')");
      }
      return "SELECT ld.id FROM locations ld WHERE " + String.join(" OR ", ors);
    }

    private String categoryTree(List<UUID> ids) {
      return "WITH RECURSIVE ct AS (SELECT id FROM categories WHERE id IN ("
          + pl(ids)
          + ")"
          + " UNION ALL SELECT cc.id FROM categories cc JOIN ct ON cc.parent_id = ct.id)"
          + " SELECT id FROM ct";
    }

    /** Site: the item's location is the site or anywhere inside it. */
    public String siteCondition(Cond c) {
      if (c.cmp() == Cmp.EMPTY) {
        return "i.location_id IS NULL";
      }
      if (c.cmp() == Cmp.NOT_EMPTY) {
        return "i.location_id IS NOT NULL";
      }
      String in = locationInside(ids(c));
      return c.cmp() == Cmp.IS_NOT || c.cmp() == Cmp.NONE_OF ? "NOT " + in : in;
    }

    /** A reference answered by an EXISTS template with {@code %s} for the id list. */
    public String refMembership(Cond c, String existsTemplate) {
      if (c.cmp() == Cmp.EMPTY || c.cmp() == Cmp.NOT_EMPTY) {
        String any =
            String.format(Locale.ROOT, existsTemplate.replace(" IN (%s)", " IS NOT NULL%s"), "");
        return c.cmp() == Cmp.EMPTY ? "NOT " + any : any;
      }
      String sql = String.format(Locale.ROOT, existsTemplate, pl(ids(c)));
      return c.cmp() == Cmp.IS_NOT || c.cmp() == Cmp.NONE_OF ? "NOT " + sql : sql;
    }

    /** Linked to item(s), by id: the condition survives a code reassignment (LABEL-REASSIGN). */
    public String linkedTo(Cond c, String linksFrom) {
      if (c.cmp() == Cmp.EMPTY) {
        return "NOT EXISTS (SELECT 1 " + linksFrom + ")";
      }
      if (c.cmp() == Cmp.NOT_EMPTY) {
        return "EXISTS (SELECT 1 " + linksFrom + ")";
      }
      String l = pl(ids(c));
      String sql =
          "EXISTS (SELECT 1 "
              + linksFrom
              + " AND IF(lk.a_item_id = i.id, lk.b_item_id, lk.a_item_id)"
              + " IN ("
              + l
              + "))";
      return c.cmp() == Cmp.IS_NOT || c.cmp() == Cmp.NONE_OF ? "NOT " + sql : sql;
    }

    // ------------------------------------------------------------- specials

    /** Condition with "faulty" meaning every condition that counts as faulty (FIXES F-03). */
    public String conditionCondition(Cond c, String expr) {
      if (c.cmp() == Cmp.EMPTY || c.cmp() == Cmp.NOT_EMPTY) {
        return choice(expr, c);
      }
      List<String> ors = new ArrayList<>();
      List<String> codes = new ArrayList<>();
      for (String v : strings(c.value())) {
        if (v.equals("faulty")) {
          ors.add(expr + " IN (SELECT code FROM conditions WHERE counts_as_faulty)");
        } else {
          codes.add(v);
        }
      }
      if (!codes.isEmpty()) {
        ors.add(expr + " IN (" + pl(codes) + ")");
      }
      String any = "(" + String.join(" OR ", ors) + ")";
      return c.cmp() == Cmp.NONE_OF ? "NOT " + any : any;
    }

    /**
     * Label state, with "needed" = none or outdated and not sold/disposed/lost (LABEL-REASSIGN).
     */
    public String labelCondition(Cond c) {
      if (c.cmp() == Cmp.EMPTY || c.cmp() == Cmp.NOT_EMPTY) {
        return c.cmp() == Cmp.EMPTY ? "FALSE" : "TRUE";
      }
      List<String> ors = new ArrayList<>();
      List<String> states = new ArrayList<>();
      for (String v : strings(c.value())) {
        if (v.equals("needed")) {
          ors.add(
              "(i.label_state IN ('none','outdated') AND i.status NOT IN ('sold','disposed','lost'))");
        } else {
          states.add(v);
        }
      }
      if (!states.isEmpty()) {
        ors.add("i.label_state IN (" + pl(states) + ")");
      }
      String any = "(" + String.join(" OR ", ors) + ")";
      return c.cmp() == Cmp.NONE_OF ? "NOT " + any : any;
    }

    /** Had code: matches old codes in the tag history (sold items too). */
    public String hadCode(Cond c) {
      archived = true;
      String inner =
          text(
              "ath.asset_tag",
              c.cmp() == Cmp.ANY_OF
                      || c.cmp() == Cmp.IS
                      || c.cmp() == Cmp.CONTAINS
                      || c.cmp() == Cmp.STARTS
                      || c.cmp() == Cmp.ENDS
                      || c.cmp() == Cmp.PATTERN
                  ? c
                  : Cond.of(c.field(), Cmp.CONTAINS, c.value()));
      String sql =
          "EXISTS (SELECT 1 FROM asset_tag_history ath WHERE ath.item_id = i.id AND " + inner + ")";
      return c.cmp() == Cmp.NOT_CONTAINS || c.cmp() == Cmp.IS_NOT ? "NOT " + sql : sql;
    }

    /** A text test inside an EXISTS ({@code %s} takes the test on {@code col}). */
    public String existsText(Cond c, String existsTemplate, String col) {
      if (c.cmp() == Cmp.EMPTY) {
        return "NOT " + String.format(Locale.ROOT, existsTemplate, "TRUE");
      }
      if (c.cmp() == Cmp.NOT_EMPTY) {
        return String.format(Locale.ROOT, existsTemplate, "TRUE");
      }
      boolean negated = c.cmp() == Cmp.NOT_CONTAINS || c.cmp() == Cmp.IS_NOT;
      Cond positive =
          negated
              ? new Cond(
                  c.field(),
                  c.cmp() == Cmp.NOT_CONTAINS ? Cmp.CONTAINS : Cmp.IS,
                  c.value(),
                  c.opts(),
                  false)
              : c;
      String sql = String.format(Locale.ROOT, existsTemplate, text(col, positive));
      return negated ? "NOT " + sql : sql;
    }

    /** Plain words (6.1): every word somewhere in the item's main fields. */
    private String words(Cond c) {
      List<String> parts = new ArrayList<>();
      for (String w : strings(c.value())) {
        if (w.length() > MAX_TEXT) {
          throw new FilterException("A word can be at most " + MAX_TEXT + " characters.");
        }
        String lk = p("%" + escape(w) + "%");
        String exact = p(w);
        List<String> ors = new ArrayList<>();
        String ft = w.replaceAll("[^\\p{L}\\p{N}]", "");
        if (ft.length() >= 2) {
          ors.add(
              "MATCH(i.asset_tag, i.name, i.model, i.part_number, i.serial_number, i.hostname,"
                  + " i.description) AGAINST("
                  + p("+" + ft + "*")
                  + " IN BOOLEAN MODE)");
        }
        for (String col :
            List.of(
                "i.name",
                "i.asset_tag",
                "i.serial_number",
                "i.model",
                "i.part_number",
                "i.hostname",
                "m.name",
                "l.code",
                "l.name")) {
          ors.add(col + " LIKE " + lk);
        }
        ors.add("i.primary_ip = " + exact);
        ors.add(
            "EXISTS (SELECT 1 FROM item_tags it JOIN tags t ON t.id = it.tag_id WHERE it.item_id = i.id"
                + " AND t.name = "
                + exact
                + ")");
        ors.add(
            "EXISTS (SELECT 1 FROM interfaces fi WHERE fi.item_id = i.id AND (fi.mac = "
                + p(w.toLowerCase(Locale.ROOT))
                + " OR fi.ip = "
                + exact
                + "))");
        parts.add("(" + String.join(" OR ", ors) + ")");
      }
      return "(" + String.join(" AND ", parts) + ")";
    }

    /** Plain words on another list: every word appears in one of {@code cols} (6.1). */
    public String wordsIn(Cond c, List<String> cols) {
      List<String> parts = new ArrayList<>();
      for (String w : strings(c.value())) {
        if (w.length() > MAX_TEXT) {
          throw new FilterException("A word can be at most " + MAX_TEXT + " characters.");
        }
        String lk = p("%" + escape(w) + "%");
        List<String> ors = new ArrayList<>();
        for (String col : cols) {
          ors.add(col + " LIKE " + lk);
        }
        parts.add("(" + String.join(" OR ", ors) + ")");
      }
      return parts.isEmpty() ? "TRUE" : "(" + String.join(" AND ", parts) + ")";
    }

    /**
     * A text test on the strings inside a JSON document ({@code JSON_SEARCH}, values only, any
     * depth): draft text, changed field names ({@code JSON_KEYS(…)}).
     */
    public String jsonText(Cond c, String json) {
      String empty = "(" + json + " IS NULL OR JSON_LENGTH(" + json + ") = 0)";
      return switch (c.cmp()) {
        case EMPTY -> empty;
        case NOT_EMPTY -> "NOT " + empty;
        case ANY_OF -> {
          List<String> ors = new ArrayList<>();
          for (String v : strings(c.value())) {
            ors.add(search(json, escape(v)));
          }
          yield "(" + String.join(" OR ", ors) + ")";
        }
        case IS -> search(json, escape(str(c.value())));
        case IS_NOT -> "NOT COALESCE(" + search(json, escape(str(c.value()))) + ", FALSE)";
        case CONTAINS -> search(json, "%" + escape(str(c.value())) + "%");
        case NOT_CONTAINS ->
            "NOT COALESCE(" + search(json, "%" + escape(str(c.value())) + "%") + ", FALSE)";
        case STARTS -> search(json, escape(str(c.value())) + "%");
        case ENDS -> search(json, "%" + escape(str(c.value())));
        case PATTERN -> search(json, wildcards(str(c.value())));
        default -> throw bad(c);
      };
    }

    private String search(String json, String pattern) {
      return "(JSON_SEARCH(" + json + ", 'one', " + p(pattern) + ") IS NOT NULL)";
    }

    // --------------------------------------------------------------- values

    private FilterException bad(Cond c) {
      return new FilterException("'" + c.cmp().label() + "' doesn't work here.");
    }

    public List<UUID> ids(Cond c) {
      List<UUID> out = new ArrayList<>();
      for (String s : strings(c.value())) {
        try {
          out.add(UUID.fromString(s));
        } catch (IllegalArgumentException e) {
          throw new FilterException("Not an id: " + s);
        }
      }
      return out;
    }
  }

  // ------------------------------------------------------------- statics

  static boolean empty(Object v) {
    return v == null
        || (v instanceof String s && s.isBlank())
        || (v instanceof List<?> l && l.isEmpty());
  }

  static String str(Object v) {
    if (v instanceof List<?> l) {
      return l.isEmpty() ? "" : String.valueOf(l.get(0));
    }
    String s = String.valueOf(v);
    if (s.length() > MAX_TEXT) {
      throw new FilterException("A value can be at most " + MAX_TEXT + " characters.");
    }
    return s;
  }

  static List<String> strings(Object v) {
    if (v == null) {
      return List.of();
    }
    if (v instanceof List<?> l) {
      if (l.size() > MAX_LIST) {
        throw new FilterException("A list can have at most " + MAX_LIST + " values.");
      }
      return l.stream().map(String::valueOf).toList();
    }
    return List.of(str(v));
  }

  static BigDecimal num(Object v) {
    if (v instanceof BigDecimal b) {
      return b;
    }
    if (v instanceof Number n) {
      return new BigDecimal(n.toString());
    }
    try {
      return new BigDecimal(str(v).trim().replace(',', '.'));
    } catch (NumberFormatException e) {
      try {
        return BigDecimal.valueOf(dev.homelabinv.core.util.Bytes.parse(str(v).trim())); // 8TB
      } catch (IllegalArgumentException e2) {
        throw new FilterException("Not a number: " + v);
      }
    }
  }

  static List<BigDecimal> numbers(Object v) {
    return strings(v).stream().map(FilterCompiler::num).toList();
  }

  /** Escapes LIKE's own wildcards and the escape character (backslash). */
  static String escape(String s) {
    return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }

  /** User wildcards {@code *} and {@code ?} → LIKE's {@code %} and {@code _} (6.1, not regex). */
  static String wildcards(String s) {
    return escape(s).replace("*", "%").replace("?", "_");
  }
}
