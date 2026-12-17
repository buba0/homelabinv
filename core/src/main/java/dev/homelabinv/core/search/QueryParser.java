package dev.homelabinv.core.search;

import dev.homelabinv.core.search.SearchQuery.Filter;
import dev.homelabinv.core.search.SearchQuery.Op;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The hand-written tokenizer for the filter language (SPEC 10.2): quotes, {@code -} negation,
 * comparison operators, comma lists.
 */
public final class QueryParser {
  public static final Set<String> KEYS =
      Set.of(
          "status",
          "cat",
          "loc",
          "tag",
          "asset",
          "linked",
          "link",
          "separated",
          "type",
          "cond",
          "mfr",
          "parent",
          "warranty",
          "bought",
          "price",
          "has",
          "archived",
          // LABEL-REASSIGN 6.5 / 2.3
          "code-history",
          "label");

  /** Keys whose value may start with a comparison operator. */
  private static final Set<String> COMPARABLE = Set.of("warranty", "bought", "price");

  private static final Pattern CUSTOM_KEY = Pattern.compile("^custom\\.[a-z][a-z0-9_]{0,39}$");

  private QueryParser() {}

  public static SearchQuery parse(String text) {
    if (text == null || text.isBlank()) {
      return SearchQuery.EMPTY;
    }
    List<Filter> filters = new ArrayList<>();
    List<String> words = new ArrayList<>();
    int i = 0;
    int n = text.length();
    while (i < n) {
      char ch = text.charAt(i);
      if (Character.isWhitespace(ch)) {
        i++;
        continue;
      }
      int start = i;
      // read one token: up to whitespace, but quoted sections may contain spaces
      StringBuilder raw = new StringBuilder();
      StringBuilder unquoted = new StringBuilder();
      boolean quoted = false;
      int keyEnd = -1;
      while (i < n) {
        char c = text.charAt(i);
        if (c == '"') {
          quoted = !quoted;
          raw.append(c);
          i++;
          continue;
        }
        if (!quoted && Character.isWhitespace(c)) {
          break;
        }
        if (!quoted && c == ':' && keyEnd < 0) {
          keyEnd = unquoted.length();
        }
        raw.append(c);
        unquoted.append(c);
        i++;
      }
      if (quoted) {
        throw new QueryParseException("Missing closing quote", raw.toString(), start);
      }
      String tok = unquoted.toString();
      boolean hasQuotesBeforeColon =
          keyEnd >= 0 && raw.indexOf("\"") >= 0 && raw.indexOf("\"") < raw.indexOf(":");
      if (keyEnd <= 0 || hasQuotesBeforeColon) {
        if (!tok.isEmpty()) {
          words.add(tok);
        }
        continue;
      }
      if (tok.chars().filter(c -> c == ':').count() >= 2 && tok.matches("(?i)[0-9a-f:.]+")) {
        words.add(tok); // a MAC (aa:bb:…) or an IPv6 address
        continue;
      }
      boolean neg = tok.startsWith("-");
      String key = tok.substring(neg ? 1 : 0, keyEnd).toLowerCase(Locale.ROOT);
      String value = tok.substring(keyEnd + 1);
      if (!KEYS.contains(key) && !CUSTOM_KEY.matcher(key).matches()) {
        if (key.matches("[a-z_.]+")) {
          throw new QueryParseException(
              "Unknown filter '"
                  + key
                  + ":' (filters: "
                  + String.join(", ", new java.util.TreeSet<>(KEYS))
                  + ", custom.<key>)",
              raw.toString(),
              start);
        }
        words.add(tok); // e.g. a MAC aa:bb:cc… or an IPv6 address: free text
        continue;
      }
      Op op = Op.EQ;
      if (COMPARABLE.contains(key) || key.startsWith("custom.")) {
        if (value.startsWith(">=")) {
          op = Op.GE;
          value = value.substring(2);
        } else if (value.startsWith("<=")) {
          op = Op.LE;
          value = value.substring(2);
        } else if (value.startsWith(">")) {
          op = Op.GT;
          value = value.substring(1);
        } else if (value.startsWith("<")) {
          op = Op.LT;
          value = value.substring(1);
        }
      }
      if (value.isBlank()) {
        throw new QueryParseException("Filter '" + key + ":' needs a value", raw.toString(), start);
      }
      List<String> values = new ArrayList<>();
      if (op == Op.EQ && !key.equals("cat") && !key.equals("loc")) {
        for (String v : value.split(",")) {
          if (!v.isBlank()) {
            values.add(v.trim());
          }
        }
      } else {
        values.add(value.trim());
      }
      filters.add(new Filter(key, neg, op, List.copyOf(values), start));
    }
    return new SearchQuery(List.copyOf(filters), List.copyOf(words));
  }
}
