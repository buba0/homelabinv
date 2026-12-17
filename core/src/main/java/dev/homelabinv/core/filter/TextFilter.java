package dev.homelabinv.core.filter;

import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterNode.Group;
import dev.homelabinv.core.util.AssetTags;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The text filter syntax (FILTERS.md 6.1), both ways: text → {@link FilterSpec} and back, plus the
 * readable "Reads:" sentence (4.2). The same syntax is used by the filter field, the builder's Text
 * line, the CLI ({@code --filter}) and view export.
 *
 * <pre>
 * switch cisco              plain words, all must appear
 * "rack a"                  exact phrase
 * status:in-use,in-stock    any of        -status:retired / NOT status:retired
 * price>500 u:10..20        compare, range
 * bought:2025-03            date, month, year, range a..b
 * warranty:next90d seen:>180d   relative dates (d w m y)
 * has:label no:location     exists
 * loc:"Rack A" loc=LAB-RACK-A   inside (default) / exactly
 * cf.ram:>=32               custom field
 * a OR b ( … )              AND binds tighter than OR
 * model:SG3*                wildcards * and ?
 * </pre>
 */
public final class TextFilter {
  private final FieldRegistry registry;
  private final Resolver resolver;
  private final int tagDigits;

  /** A parse problem at a place in the text; the rest still filters (6.1). */
  public record Problem(String message, int position, int length) {}

  /** The parse result: the spec plus problems (parts that were left out). */
  public record Parsed(FilterSpec spec, List<Problem> problems) {
    public boolean ok() {
      return problems.isEmpty();
    }
  }

  public TextFilter(FieldRegistry registry, Resolver resolver, int tagDigits) {
    this.registry = registry;
    this.resolver = resolver;
    this.tagDigits = tagDigits;
  }

  // ====================================================================== parse

  /** Parses {@code text}; bad parts are reported and left out (6.1). */
  public Parsed parse(String text) {
    Lexer lx = new Lexer(text == null ? "" : text);
    List<Problem> problems = new ArrayList<>();
    Parser p = new Parser(lx.tokens(), problems);
    FilterNode n = p.orExpr();
    while (!p.done()) {
      Tok t = p.next();
      problems.add(new Problem("Unexpected " + t.text, t.pos, t.text.length()));
    }
    Group root =
        n instanceof Group g && g.op() == FilterNode.Op.AND && !g.not()
            ? g
            : Group.and(n == null ? List.of() : List.of(n));
    return new Parsed(
        new FilterSpec(FilterSpec.VERSION, registry.screen(), mergeWords(root)), problems);
  }

  /** Parses and throws on the first problem (CLI). */
  public FilterSpec parseStrict(String text) {
    Parsed p = parse(text);
    if (!p.ok()) {
      Problem pr = p.problems().get(0);
      throw new FilterException(pr.message(), pr.position(), pr.length());
    }
    return p.spec();
  }

  private enum K {
    WORD,
    PHRASE,
    LPAREN,
    RPAREN,
    OR,
    NOT,
    MINUS,
    FIELD
  }

  private record Tok(K kind, String text, int pos, String name, String op, String value) {}

  private static final class Lexer {
    private final String s;
    private int i;

    Lexer(String s) {
      this.s = s;
    }

    List<Tok> tokens() {
      List<Tok> out = new ArrayList<>();
      while (true) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
          i++;
        }
        if (i >= s.length()) {
          return out;
        }
        int start = i;
        char ch = s.charAt(i);
        if (ch == '(') {
          i++;
          out.add(new Tok(K.LPAREN, "(", start, null, null, null));
          continue;
        }
        if (ch == ')') {
          i++;
          out.add(new Tok(K.RPAREN, ")", start, null, null, null));
          continue;
        }
        if (ch == '"') {
          String q = quoted();
          out.add(new Tok(K.PHRASE, s.substring(start, i), start, null, null, q));
          continue;
        }
        if (ch == '-' && i + 1 < s.length() && !Character.isWhitespace(s.charAt(i + 1))) {
          i++;
          out.add(new Tok(K.MINUS, "-", start, null, null, null));
          continue;
        }
        // a field: name then one of : = >= <= > < !=
        int j = i;
        while (j < s.length() && isNameChar(s.charAt(j))) {
          j++;
        }
        String op = j > i ? opAt(j) : null;
        if (op != null) {
          String name = s.substring(i, j);
          i = j + op.length();
          String value = value();
          out.add(new Tok(K.FIELD, s.substring(start, i), start, name, op, value));
          continue;
        }
        while (i < s.length()
            && !Character.isWhitespace(s.charAt(i))
            && s.charAt(i) != '('
            && s.charAt(i) != ')') {
          i++;
        }
        String w = s.substring(start, i);
        if (w.equals("OR")) {
          out.add(new Tok(K.OR, w, start, null, null, null));
        } else if (w.equals("NOT")) {
          out.add(new Tok(K.NOT, w, start, null, null, null));
        } else {
          out.add(new Tok(K.WORD, w, start, null, null, w));
        }
      }
    }

    private static boolean isNameChar(char c) {
      return Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-';
    }

    private String opAt(int j) {
      if (j >= s.length()) {
        return null;
      }
      for (String op : new String[] {">=", "<=", "!=", ":", "=", ">", "<"}) {
        if (s.startsWith(op, j)) {
          // "cf.\"OS version\"" style names are not supported unquoted; keep simple
          return op;
        }
      }
      return null;
    }

    /** A value: quoted parts and bare characters up to whitespace or a closing paren. */
    private String value() {
      StringBuilder b = new StringBuilder();
      while (i < s.length() && !Character.isWhitespace(s.charAt(i)) && s.charAt(i) != ')') {
        if (s.charAt(i) == '"') {
          String q = quoted();
          b.append('\u0001').append(q).append('\u0001');
        } else {
          b.append(s.charAt(i++));
        }
      }
      return b.toString();
    }

    private String quoted() {
      i++; // opening quote
      StringBuilder b = new StringBuilder();
      while (i < s.length() && s.charAt(i) != '"') {
        if (s.charAt(i) == '\\' && i + 1 < s.length()) {
          i++;
        }
        b.append(s.charAt(i++));
      }
      if (i < s.length()) {
        i++; // closing quote
      }
      return b.toString();
    }
  }

  private final class Parser {
    private final List<Tok> toks;
    private final List<Problem> problems;
    private int k;

    Parser(List<Tok> toks, List<Problem> problems) {
      this.toks = toks;
      this.problems = problems;
    }

    boolean done() {
      return k >= toks.size();
    }

    Tok next() {
      return toks.get(k++);
    }

    private Tok peek() {
      return done() ? null : toks.get(k);
    }

    FilterNode orExpr() {
      List<FilterNode> alts = new ArrayList<>();
      FilterNode first = andExpr();
      if (first != null) {
        alts.add(first);
      }
      while (peek() != null && peek().kind == K.OR) {
        next();
        FilterNode n = andExpr();
        if (n != null) {
          alts.add(n);
        }
      }
      if (alts.isEmpty()) {
        return null;
      }
      return alts.size() == 1 ? alts.get(0) : new Group(FilterNode.Op.OR, alts, false);
    }

    private FilterNode andExpr() {
      List<FilterNode> items = new ArrayList<>();
      while (peek() != null && peek().kind != K.OR && peek().kind != K.RPAREN) {
        FilterNode n = unary();
        if (n != null) {
          items.add(n);
        }
      }
      if (items.isEmpty()) {
        return null;
      }
      return items.size() == 1 ? items.get(0) : Group.and(items);
    }

    private FilterNode unary() {
      Tok t = next();
      switch (t.kind) {
        case NOT, MINUS -> {
          if (done()) {
            problems.add(new Problem("NOT needs something after it", t.pos, t.text.length()));
            return null;
          }
          FilterNode n = unary();
          return n == null ? null : negate(n);
        }
        case LPAREN -> {
          FilterNode n = orExpr();
          if (peek() != null && peek().kind == K.RPAREN) {
            next();
          } else {
            problems.add(new Problem("Missing )", t.pos, 1));
          }
          if (n instanceof Group g && g.op() == FilterNode.Op.AND) {
            return g; // keep the grouping
          }
          return n;
        }
        case WORD, PHRASE -> {
          return new Cond("words", Cmp.CONTAINS, List.of(t.value), Map.of(), false);
        }
        case FIELD -> {
          try {
            return field(t);
          } catch (FilterException e) {
            problems.add(new Problem(e.getMessage(), t.pos, t.text.length()));
            return null;
          }
        }
        default -> {
          problems.add(new Problem("Unexpected " + t.text, t.pos, t.text.length()));
          return null;
        }
      }
    }
  }

  private static FilterNode negate(FilterNode n) {
    return switch (n) {
      case Cond c -> c.negate();
      case Group g -> new Group(g.op(), g.items(), !g.not());
    };
  }

  /** Adjacent word conditions in a group become one "words" condition (printing stays tidy). */
  private static Group mergeWords(Group g) {
    List<FilterNode> out = new ArrayList<>();
    List<String> words = new ArrayList<>();
    for (FilterNode n : g.items()) {
      if (n instanceof Cond c
          && c.field().equals("words")
          && !c.not()
          && g.op() == FilterNode.Op.AND) {
        words.addAll(FilterCompiler.strings(c.value()));
      } else if (n instanceof Group sub) {
        out.add(mergeWords(sub));
      } else {
        out.add(n);
      }
    }
    if (!words.isEmpty()) {
      out.add(0, new Cond("words", Cmp.CONTAINS, words, Map.of(), false));
    }
    return g.with(out);
  }

  // ---------------------------------------------------------------- one field

  /** {@code has:photo} on screens other than Items: the field {@code has_photo} if there is one. */
  private Optional<String> hasKey(String v) {
    String k = "has_" + v.toLowerCase(Locale.ROOT);
    if (registry.byKey(k).isPresent()) {
      return Optional.of(k);
    }
    if (k.endsWith("s") && registry.byKey(k.substring(0, k.length() - 1)).isPresent()) {
      return Optional.of(k.substring(0, k.length() - 1));
    }
    return registry.byKey(k + "s").isPresent() ? Optional.of(k + "s") : Optional.empty();
  }

  private FilterNode field(Tok t) {
    String name = t.name.toLowerCase(Locale.ROOT);
    List<String> values = splitValues(t.value);
    if (name.equals("has") || name.equals("no")) {
      List<FilterNode> parts = new ArrayList<>();
      for (String v : values) {
        String key =
            ItemFields.hasField(v)
                .filter(k -> registry.byKey(k).isPresent())
                .or(() -> hasKey(v))
                .orElseThrow(() -> new FilterException("Nothing called '" + v + "' to have."));
        parts.add(Cond.of(key, name.equals("has") ? Cmp.HAS : Cmp.HAS_NOT, null));
      }
      return parts.size() == 1 ? parts.get(0) : Group.and(parts);
    }
    Field f =
        registry
            .byName(name)
            .orElseThrow(
                () ->
                    new FilterException(
                        "No field '"
                            + t.name
                            + "'."
                            + registry
                                .suggest(name)
                                .map(s -> " Did you mean " + s + "?")
                                .orElse("")));
    if (values.isEmpty() || (values.size() == 1 && values.get(0).isEmpty())) {
      throw new FilterException(f.label() + " needs a value.");
    }
    String op = t.op;
    String v = values.get(0);
    return switch (f.type()) {
      case TEXT -> text(f, op, values);
      case NUMBER, MONEY, COUNT -> number(f, op, v);
      case DATE -> date(f, op, v);
      case YESNO -> yesNo(f, v);
      case CHOICE, TAGS -> choice(f, op, values);
      case REF -> ref(f, op, values);
      case EXISTS -> Cond.of(f.key(), yes(v) ? Cmp.HAS : Cmp.HAS_NOT, null);
      case WORDS -> new Cond("words", Cmp.CONTAINS, values, Map.of(), false);
    };
  }

  private Cond text(Field f, String op, List<String> values) {
    String v = values.get(0);
    if (f.key().equals("asset_tag") || f.key().equals("had_code")) {
      List<String> codes = values.stream().map(this::code).toList();
      if (op.equals("!=")) {
        return Cond.of(f.key(), Cmp.IS_NOT, codes.get(0));
      }
      if (codes.stream().anyMatch(c -> c.contains("*") || c.contains("?"))) {
        return Cond.of(f.key(), Cmp.PATTERN, codes.get(0));
      }
      return codes.size() == 1
          ? Cond.of(f.key(), Cmp.IS, codes.get(0))
          : Cond.of(f.key(), Cmp.ANY_OF, codes);
    }
    if (values.size() > 1) {
      return Cond.of(f.key(), Cmp.ANY_OF, values);
    }
    if (v.equalsIgnoreCase("none") && op.equals(":")) {
      return Cond.of(f.key(), Cmp.EMPTY, null);
    }
    return switch (op) {
      case "=" -> Cond.of(f.key(), Cmp.IS, v);
      case "!=" -> Cond.of(f.key(), Cmp.IS_NOT, v);
      case ":" ->
          v.contains("*") || v.contains("?")
              ? Cond.of(f.key(), Cmp.PATTERN, v)
              : f.key().equals("manufacturer")
                  ? Cond.of(f.key(), Cmp.STARTS, v)
                  : Cond.of(f.key(), Cmp.CONTAINS, v);
      default -> throw new FilterException(f.label() + " is text: use : or =.");
    };
  }

  private String code(String v) {
    return AssetTags.normalise(v, tagDigits).orElse(v.toUpperCase(Locale.ROOT));
  }

  private Cond number(Field f, String op, String v) {
    String val = v;
    String o = op;
    if (op.equals(":") || op.equals("=")) {
      if (val.contains("..")) {
        String[] r = val.split("\\.\\.", 2);
        return Cond.of(f.key(), Cmp.BETWEEN, List.of(checkNum(f, r[0]), checkNum(f, r[1])));
      }
      if (val.equalsIgnoreCase("none")) {
        return Cond.of(
            f.key(),
            f.type() == Type.COUNT ? Cmp.EQ : Cmp.EMPTY,
            f.type() == Type.COUNT ? "0" : null);
      }
      for (String p : new String[] {">=", "<=", "!=", ">", "<", "="}) {
        if (val.startsWith(p)) {
          o = p;
          val = val.substring(p.length());
          break;
        }
      }
    }
    Cmp c =
        switch (o) {
          case ">" -> Cmp.GT;
          case ">=" -> Cmp.GE;
          case "<" -> Cmp.LT;
          case "<=" -> Cmp.LE;
          case "!=" -> Cmp.NE;
          default -> Cmp.EQ;
        };
    return Cond.of(f.key(), c, checkNum(f, val));
  }

  private String checkNum(Field f, String v) {
    String s = v.trim().replace(',', '.');
    try {
      return new java.math.BigDecimal(s).toPlainString();
    } catch (NumberFormatException e) {
      try {
        dev.homelabinv.core.util.Bytes.parse(v.trim()); // sizes stay as typed: 8TB
        return v.trim();
      } catch (IllegalArgumentException e2) {
        throw new FilterException(f.label() + ": '" + v + "' isn't a number.");
      }
    }
  }

  private Cond date(Field f, String op, String raw) {
    String v = raw.toLowerCase(Locale.ROOT);
    String k = f.key();
    if (op.equals(":") || op.equals("=")) {
      switch (v) {
        case "none" -> {
          return Cond.of(k, Cmp.EMPTY, null);
        }
        case "any" -> {
          return Cond.of(k, Cmp.NOT_EMPTY, null);
        }
        case "expired", "past" -> {
          return Cond.of(k, Cmp.BEFORE, "today");
        }
        case "active", "valid" -> {
          return Cond.of(k, Cmp.AFTER, "yesterday");
        }
        case "today" -> {
          return Cond.of(k, Cmp.IS, "today");
        }
        case "this_week", "this-week", "thisweek" -> {
          return Cond.of(k, Cmp.THIS, "week");
        }
        case "this_month", "this-month", "thismonth" -> {
          return Cond.of(k, Cmp.THIS, "month");
        }
        case "this_year", "this-year", "thisyear" -> {
          return Cond.of(k, Cmp.THIS, "year");
        }
        default -> {}
      }
      for (String[] pre :
          new String[][] {{"next", "NEXT"}, {"last", "LAST"}, {"ago", "AGO"}, {"ahead", "AHEAD"}}) {
        if (v.startsWith(pre[0])) {
          DateValue.Rel r = DateValue.parseRel(v.substring(pre[0].length()));
          if (r != null) {
            return Cond.of(k, Cmp.valueOf(pre[1]), r.toMap());
          }
        }
      }
      if (v.contains("..")) {
        String[] r = v.split("\\.\\.", 2);
        check(f, r[0]);
        check(f, r[1]);
        return Cond.of(k, Cmp.BETWEEN, List.of(r[0], r[1]));
      }
      for (String p : new String[] {">=", "<=", ">", "<"}) {
        if (v.startsWith(p)) {
          return dateCompare(f, p, v.substring(p.length()));
        }
      }
      check(f, v);
      return Cond.of(k, Cmp.IS, v);
    }
    return dateCompare(f, op, v);
  }

  /**
   * {@code >180d}: more than 180 days ago, or for future fields (warranty, due back) more than 180
   * days from now; {@code <90d}: within the last 90 days, or within the next 90 for future fields.
   * With a date: before / after it.
   */
  private Cond dateCompare(Field f, String op, String v) {
    DateValue.Rel r = DateValue.parseRel(v);
    boolean more = op.startsWith(">");
    if (r != null) {
      Cmp c = f.future() ? (more ? Cmp.AHEAD : Cmp.NEXT) : (more ? Cmp.AGO : Cmp.LAST);
      return Cond.of(f.key(), c, r.toMap());
    }
    check(f, v);
    return Cond.of(f.key(), more ? Cmp.AFTER : Cmp.BEFORE, v);
  }

  private static void check(Field f, String v) {
    if (!DateValue.isDate(v) && !List.of("today", "yesterday", "tomorrow").contains(v)) {
      throw new FilterException(
          f.label() + ": '" + v + "' isn't a date (2025, 2025-03, 2025-03-01).");
    }
  }

  private Cond yesNo(Field f, String v) {
    return Cond.of(f.key(), yes(v) ? Cmp.YES : Cmp.NO, null);
  }

  private static boolean yes(String v) {
    String s = v.toLowerCase(Locale.ROOT);
    if (List.of("yes", "true", "1", "y", "tak").contains(s)) {
      return true;
    }
    if (List.of("no", "false", "0", "n", "nie").contains(s)) {
      return false;
    }
    throw new FilterException("Use yes or no.");
  }

  private Cond choice(Field f, String op, List<String> values) {
    if (values.size() == 1 && values.get(0).equalsIgnoreCase("none")) {
      return Cond.of(f.key(), Cmp.EMPTY, null);
    }
    List<Choice> choices = resolver.choices(f);
    List<String> keys = new ArrayList<>();
    for (String v : values) {
      keys.add(matchChoice(f, choices, v));
    }
    Cmp c = op.equals("!=") ? Cmp.NONE_OF : Cmp.ANY_OF;
    return Cond.of(f.key(), c, keys);
  }

  /** A typed choice → its stable key: by key, label, or their slugs ("in-use" = "In use"). */
  private static String matchChoice(Field f, List<Choice> choices, String v) {
    if (choices.isEmpty()) {
      return f.key().equals("category_type")
              || f.key().equals("link_type")
              || f.key().equals("tags")
          ? v.toLowerCase(Locale.ROOT)
          : v;
    }
    String sv = slug(v);
    for (Choice c : choices) {
      if (c.key().equalsIgnoreCase(v) || slug(c.key()).equals(sv) || slug(c.label()).equals(sv)) {
        return c.key();
      }
    }
    if (f.key().equals("status")) {
      try {
        return dev.homelabinv.core.domain.Status.parse(v).db();
      } catch (IllegalArgumentException e) {
        // fall through
      }
    }
    if (f.key().equals("condition") && sv.equals("faulty")) {
      return "faulty";
    }
    throw new FilterException(
        "No "
            + f.label().toLowerCase(Locale.ROOT)
            + " '"
            + v
            + "'. Try: "
            + String.join(", ", choices.stream().limit(8).map(c -> slug(c.key())).toList()));
  }

  /** Lower case, no accents, runs of anything else → one dash. */
  static String slug(String s) {
    String n =
        Normalizer.normalize(s.toLowerCase(Locale.ROOT).replace('ł', 'l'), Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "");
    return n.replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
  }

  private Cond ref(Field f, String op, List<String> values) {
    if (values.size() == 1 && values.get(0).equalsIgnoreCase("none")) {
      return Cond.of(f.key(), Cmp.EMPTY, null);
    }
    List<String> ids = new ArrayList<>();
    for (String v : values) {
      UUID id =
          resolver
              .id(f.ref(), v)
              .orElseThrow(
                  () ->
                      new FilterException(
                          "No " + f.label().toLowerCase(Locale.ROOT) + " '" + v + "'."));
      ids.add(id.toString());
    }
    Cmp c =
        op.equals("!=")
            ? (ids.size() == 1 ? Cmp.IS_NOT : Cmp.NONE_OF)
            : (ids.size() == 1 ? Cmp.IS : Cmp.ANY_OF);
    Map<String, Object> opts = new LinkedHashMap<>();
    if (f.ref() == Ref.LOCATION || f.ref() == Ref.CATEGORY) {
      opts.put("inside", !op.equals("="));
    }
    return new Cond(f.key(), c, ids.size() == 1 ? ids.get(0) : ids, opts, false);
  }

  /** Splits on commas outside quotes; quoted parts (marked by \u0001) keep their commas. */
  private static List<String> splitValues(String raw) {
    List<String> out = new ArrayList<>();
    StringBuilder cur = new StringBuilder();
    boolean inQuote = false;
    for (char ch : raw.toCharArray()) {
      if (ch == '\u0001') {
        inQuote = !inQuote;
      } else if (ch == ',' && !inQuote) {
        out.add(cur.toString());
        cur.setLength(0);
      } else {
        cur.append(ch);
      }
    }
    out.add(cur.toString());
    return out.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
  }

  // ====================================================================== print

  /** The spec as text syntax; parses back to the same filter (6.1 round trip). */
  public String print(FilterSpec spec) {
    return printGroupItems(spec.root(), true).trim();
  }

  private String printGroupItems(Group g, boolean top) {
    List<String> parts = new ArrayList<>();
    for (FilterNode n : g.items()) {
      parts.add(print(n, g.op()));
    }
    String join = g.op() == FilterNode.Op.AND ? " " : " OR ";
    String body = String.join(join, parts);
    if (g.op() == FilterNode.Op.NONE) {
      body = "NOT (" + String.join(" OR ", parts) + ")";
    }
    if (g.not()) {
      return "NOT (" + body + ")";
    }
    return top || g.items().size() <= 1 ? body : "(" + body + ")";
  }

  private String print(FilterNode n, FilterNode.Op parent) {
    return switch (n) {
      case Group g -> {
        String s = printGroupItems(g, false);
        // an AND group inside an AND group needs no parentheses
        yield g.op() == FilterNode.Op.AND
                && parent == FilterNode.Op.AND
                && !g.not()
                && s.startsWith("(")
            ? s.substring(1, s.length() - 1)
            : s;
      }
      case Cond c -> (c.not() ? "-" : "") + cond(c);
    };
  }

  private String cond(Cond c) {
    Optional<Field> of = registry.byKey(c.field());
    if (of.isEmpty()) {
      return "";
    }
    Field f = of.get();
    String n = f.shortName();
    if (f.type() == Type.WORDS) {
      return String.join(
          " ", FilterCompiler.strings(c.value()).stream().map(TextFilter::q).toList());
    }
    if (f.type() == Type.EXISTS) {
      String h = f.key().startsWith("has_") ? f.key().substring(4) : f.shortName();
      return (c.cmp() == Cmp.HAS ? "has:" : "no:") + h;
    }
    List<String> vs = FilterCompiler.strings(c.value());
    String v = vs.isEmpty() ? "" : vs.get(0);
    return switch (c.cmp()) {
      case EMPTY -> n + ":none";
      case NOT_EMPTY -> f.type() == Type.DATE ? n + ":any" : "-" + n + ":none";
      case YES -> n + ":yes";
      case NO -> n + ":no";
      case IS ->
          f.type() == Type.REF
              ? n
                  + (c.opts().containsKey("inside") && !c.opt("inside") ? "=" : ":")
                  + refNames(f, vs)
              : f.type() == Type.TEXT && !f.key().equals("asset_tag") && !f.key().equals("had_code")
                  ? n + "=" + q(v)
                  : n + ":" + q(v);
      case IS_NOT -> f.type() == Type.REF ? n + "!=" + refNames(f, vs) : n + "!=" + q(v);
      case ANY_OF ->
          f.type() == Type.REF
              ? n
                  + (c.opts().containsKey("inside") && !c.opt("inside") ? "=" : ":")
                  + refNames(f, vs)
              : n + ":" + String.join(",", vs.stream().map(s -> q(choiceText(f, s))).toList());
      case NONE_OF ->
          f.type() == Type.REF
              ? n + "!=" + refNames(f, vs)
              : "-"
                  + n
                  + ":"
                  + String.join(",", vs.stream().map(s -> q(choiceText(f, s))).toList());
      case ALL_OF -> String.join(" ", vs.stream().map(s -> n + ":" + q(s)).toList());
      case CONTAINS -> n + ":" + q(v);
      case NOT_CONTAINS -> "-" + n + ":" + q(v);
      case STARTS -> f.key().equals("manufacturer") ? n + ":" + q(v) : n + ":" + q(v + "*");
      case ENDS -> n + ":" + q("*" + v);
      case PATTERN -> n + ":" + q(v);
      case EQ -> n + ":" + v;
      case NE -> n + "!=" + v;
      case LT -> n + "<" + v;
      case LE -> n + "<=" + v;
      case GT -> n + ">" + v;
      case GE -> n + ">=" + v;
      case BETWEEN -> n + ":" + vs.get(0) + ".." + vs.get(1);
      case BEFORE -> n + "<" + v;
      case AFTER -> n + ">" + v;
      case LAST -> n + ":last" + DateValue.rel(c.value());
      case NEXT -> n + ":next" + DateValue.rel(c.value());
      case AGO ->
          f.future() ? n + ":ago" + DateValue.rel(c.value()) : n + ":>" + DateValue.rel(c.value());
      case AHEAD ->
          f.future()
              ? n + ":>" + DateValue.rel(c.value())
              : n + ":ahead" + DateValue.rel(c.value());
      case THIS -> n + ":this-" + v;
      case HAS, HAS_NOT -> "";
    };
  }

  private String choiceText(Field f, String key) {
    return f.type() == Type.CHOICE
            && (f.key().equals("status")
                || f.key().equals("rack_face")
                || f.key().equals("item_kind"))
        ? slug(key)
        : key;
  }

  private String refNames(Field f, List<String> ids) {
    List<String> out = new ArrayList<>();
    for (String s : ids) {
      String name;
      try {
        name = resolver.name(f.ref(), UUID.fromString(s)).orElse(s);
      } catch (IllegalArgumentException e) {
        name = s;
      }
      out.add(q(name));
    }
    return String.join(",", out);
  }

  /** Quotes a value when it has spaces, commas, quotes or parentheses. */
  static String q(String v) {
    if (v.isEmpty() || v.matches(".*[\\s,\"()].*")) {
      return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    return v;
  }

  // ====================================================================== reads

  /** "Category is Network or Servers, and warranty end in the next 90 days, and …" (4.2). */
  public String reads(FilterSpec spec) {
    if (spec.isEmpty()) {
      return "Everything.";
    }
    String s = readGroup(spec.root(), true);
    return Character.toUpperCase(s.charAt(0)) + s.substring(1) + ".";
  }

  private String readGroup(Group g, boolean top) {
    List<String> parts = new ArrayList<>();
    for (FilterNode n : g.items()) {
      parts.add(
          switch (n) {
            case Group sub -> {
              String r = readGroup(sub, false);
              yield sub.items().size() > 1 ? "(" + r + ")" : r;
            }
            case Cond c -> readCond(c);
          });
    }
    String joined =
        switch (g.op()) {
          case AND -> String.join(", and ", parts);
          case OR -> String.join(", or ", parts);
          case NONE -> "none of: " + String.join("; ", parts);
        };
    return g.not() ? "not (" + joined + ")" : joined;
  }

  private String readCond(Cond c) {
    Optional<Field> of = registry.byKey(c.field());
    if (of.isEmpty()) {
      return "(unknown field " + c.field() + ")";
    }
    Field f = of.get();
    String label = f.label().toLowerCase(Locale.ROOT);
    List<String> vs = FilterCompiler.strings(c.value());
    String not = c.not() ? "not " : "";
    if (f.type() == Type.WORDS) {
      return not
          + "text contains "
          + String.join(" and ", vs.stream().map(v -> "\"" + v + "\"").toList());
    }
    if (f.type() == Type.EXISTS) {
      String l = f.label();
      return (c.cmp() == Cmp.HAS) != c.not()
          ? l.substring(0, 1).toLowerCase(Locale.ROOT) + l.substring(1)
          : "not: " + l.toLowerCase(Locale.ROOT);
    }
    List<String> shown = new ArrayList<>();
    for (String v : vs) {
      shown.add(display(f, v));
    }
    String list =
        shown.size() <= 1
            ? (shown.isEmpty() ? "" : shown.get(0))
            : String.join(", ", shown.subList(0, shown.size() - 1))
                + " or "
                + shown.get(shown.size() - 1);
    String inside =
        c.opts().containsKey("inside") && c.opt("inside")
                || (f.type() == Type.REF
                    && !c.opts().containsKey("inside")
                    && (f.ref() == Ref.LOCATION || f.ref() == Ref.CATEGORY))
            ? " (including inside)"
            : "";
    String body =
        switch (c.cmp()) {
          case IS, ANY_OF -> label + " is " + list + inside;
          case IS_NOT, NONE_OF -> label + " is not " + list + inside;
          case ALL_OF -> label + " has all of " + String.join(", ", shown);
          case CONTAINS -> label + " contains \"" + list + "\"";
          case NOT_CONTAINS -> label + " doesn't contain \"" + list + "\"";
          case STARTS -> label + " starts with \"" + list + "\"";
          case ENDS -> label + " ends with \"" + list + "\"";
          case PATTERN -> label + " matches \"" + list + "\"";
          case EQ -> label + " is " + list;
          case NE -> label + " is not " + list;
          case LT -> label + " is less than " + list;
          case LE -> label + " is at most " + list;
          case GT -> label + " is more than " + list;
          case GE -> label + " is at least " + list;
          case BETWEEN -> label + " is between " + shown.get(0) + " and " + shown.get(1);
          case BEFORE -> label + " is before " + list;
          case AFTER -> label + " is after " + list;
          case LAST -> label + " is in the last " + DateValue.rel(c.value()).words();
          case NEXT -> label + " is in the next " + DateValue.rel(c.value()).words();
          case AGO -> label + " is more than " + DateValue.rel(c.value()).words() + " ago";
          case AHEAD -> label + " is more than " + DateValue.rel(c.value()).words() + " from now";
          case THIS -> label + " is this " + (vs.isEmpty() ? "month" : vs.get(0));
          case YES -> label + " is yes";
          case NO -> label + " is no";
          case EMPTY -> label + " is empty";
          case NOT_EMPTY -> label + " is not empty";
          case HAS -> "has " + label;
          case HAS_NOT -> "has no " + label;
        };
    return c.not() ? "not (" + body + ")" : body;
  }

  private String display(Field f, String v) {
    if (f.type() == Type.REF) {
      try {
        return resolver
            .name(f.ref(), UUID.fromString(v))
            .orElse("(deleted " + f.label().toLowerCase(Locale.ROOT) + ")");
      } catch (IllegalArgumentException e) {
        return v;
      }
    }
    if (f.type() == Type.CHOICE) {
      for (Choice c : resolver.choices(f)) {
        if (c.key().equals(v)) {
          return c.label();
        }
      }
    }
    return v;
  }
}
