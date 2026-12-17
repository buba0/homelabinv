package dev.homelabinv.desktop.filter;

import dev.homelabinv.core.filter.Cmp;
import dev.homelabinv.core.filter.Field;
import dev.homelabinv.core.filter.Field.Choice;
import dev.homelabinv.core.filter.Field.Ref;
import dev.homelabinv.core.filter.Field.Type;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.Resolver;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Short chip text for one condition (FILTERS.md 2.1): "Status: In use", "Location: Rack A (+
 * inside)", "Warranty end: in the next 90 days". Ids and choice keys are shown by name.
 */
public final class ChipText {
  private ChipText() {}

  /** Values of a condition as strings (a single value or a list). */
  public static List<String> values(Object v) {
    if (v == null) {
      return List.of();
    }
    if (v instanceof List<?> l) {
      return l.stream().map(String::valueOf).toList();
    }
    if (v instanceof Map<?, ?>) {
      return List.of();
    }
    return List.of(String.valueOf(v));
  }

  /** The chip text; {@code resolver} may be {@link Resolver#NONE} (ids then show as "…"). */
  public static String of(FieldRegistry reg, Cond c, Resolver resolver) {
    Optional<Field> of = reg.byKey(c.field());
    if (of.isEmpty()) {
      return "(unknown field " + c.field() + ")";
    }
    Field f = of.get();
    String not = c.not() ? "Not " : "";
    if (f.type() == Type.WORDS) {
      return not
          + "Text: "
          + String.join(" ", values(c.value()).stream().map(ChipText::q).toList());
    }
    if (f.type() == Type.EXISTS) {
      return (c.cmp() == Cmp.HAS) != c.not() ? f.label() : "Not: " + f.label();
    }
    return not + f.label() + ": " + body(f, c, resolver);
  }

  static String body(Field f, Cond c, Resolver resolver) {
    List<String> vs = values(c.value());
    List<String> shown = new ArrayList<>();
    for (String v : vs) {
      shown.add(display(f, v, resolver));
    }
    String list;
    if (shown.size() > 3) {
      list = shown.size() + (f.key().equals("asset_tag") ? " codes" : " values");
    } else {
      list = String.join(", ", shown);
    }
    boolean tree = f.type() == Type.REF && (f.ref() == Ref.LOCATION || f.ref() == Ref.CATEGORY);
    boolean inside = tree && (!c.opts().containsKey("inside") || c.opt("inside"));
    String in = inside ? " (+ inside)" : "";
    return switch (c.cmp()) {
      case IS, EQ -> list + in;
      case ANY_OF -> (shown.size() > 3 ? "any of " : "") + list + in;
      case IS_NOT, NE, NONE_OF -> "not " + list + in;
      case ALL_OF -> "all of " + list;
      case CONTAINS -> "contains " + q(list);
      case NOT_CONTAINS -> "doesn't contain " + q(list);
      case STARTS -> "starts with " + q(list);
      case ENDS -> "ends with " + q(list);
      case PATTERN -> "matches " + q(list);
      case LT -> "< " + list;
      case LE -> "≤ " + list;
      case GT -> "> " + list;
      case GE -> "≥ " + list;
      case BETWEEN -> vs.size() < 2 ? list : shown.get(0) + " – " + shown.get(1);
      case BEFORE -> "before " + list;
      case AFTER -> "after " + list;
      case LAST -> "in the last " + rel(c.value());
      case NEXT -> "in the next " + rel(c.value());
      case AGO -> "more than " + rel(c.value()) + " ago";
      case AHEAD -> "more than " + rel(c.value()) + " from now";
      case THIS -> "this " + (vs.isEmpty() ? "month" : vs.get(0));
      case YES -> "yes";
      case NO -> "no";
      case EMPTY -> "empty";
      case NOT_EMPTY -> "not empty";
      case HAS -> "has";
      case HAS_NOT -> "has not";
    };
  }

  /** "90 days" from a stored relative value ({n, unit} or "90d"). */
  static String rel(Object v) {
    int n = 0;
    char u = 'd';
    if (v instanceof Map<?, ?> m && m.get("n") != null) {
      try {
        n = Integer.parseInt(String.valueOf(m.get("n")));
      } catch (NumberFormatException e) {
        n = 0;
      }
      String us = String.valueOf(m.get("unit"));
      u = us.isEmpty() ? 'd' : Character.toLowerCase(us.charAt(0));
    } else if (v != null) {
      var r = dev.homelabinv.core.filter.DateValue.parseRel(String.valueOf(v));
      if (r != null) {
        n = r.n();
        u = r.unit();
      }
    }
    return new dev.homelabinv.core.filter.DateValue.Rel(n, u).words();
  }

  static String display(Field f, String v, Resolver resolver) {
    if (f.type() == Type.REF) {
      try {
        return resolver
            .name(f.ref(), UUID.fromString(v))
            .orElse(
                resolver == Resolver.NONE
                    ? "…"
                    : "(deleted " + f.label().toLowerCase(Locale.ROOT) + ")");
      } catch (IllegalArgumentException e) {
        return v;
      }
    }
    if (f.type() == Type.CHOICE || f.type() == Type.TAGS) {
      try {
        for (Choice c : resolver.choices(f)) {
          if (c.key().equalsIgnoreCase(v)) {
            return c.label();
          }
        }
      } catch (RuntimeException e) {
        return v;
      }
    }
    return v;
  }

  static String q(String s) {
    return s.isEmpty() || s.matches(".*\\s.*") ? "\"" + s + "\"" : s;
  }

  /** "1 204" with a thin grouping space (FILTERS 2.1 count line). */
  public static String number(int n) {
    return String.format(Locale.ROOT, "%,d", n).replace(',', ' ');
  }
}
