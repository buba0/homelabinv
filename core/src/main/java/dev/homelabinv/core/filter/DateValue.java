package dev.homelabinv.core.filter;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Date values in filters (FILTERS.md 3.1, 6.1): ISO dates, years and months as ranges, and relative
 * amounts ({@code 90d}, {@code 2w}, {@code 6m}, {@code 1y}). Relative values are stored relative
 * ({@code {"n":90,"unit":"d"}}) and resolved when the query runs (8.3).
 */
public final class DateValue {
  private DateValue() {}

  private static final Pattern REL = Pattern.compile("(?i)^(\\d{1,5})\\s*([dwmy])$");

  /** A relative amount. */
  public record Rel(int n, char unit) {
    public Map<String, Object> toMap() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("n", n);
      m.put("unit", String.valueOf(unit));
      return m;
    }

    @Override
    public String toString() {
      return n + String.valueOf(unit);
    }

    public String words() {
      String u =
          switch (unit) {
            case 'w' -> "week";
            case 'm' -> "month";
            case 'y' -> "year";
            default -> "day";
          };
      return n + " " + u + (n == 1 ? "" : "s");
    }
  }

  /** {@code 90d} → Rel, or null if it isn't one. */
  public static Rel parseRel(String s) {
    Matcher m = REL.matcher(s.trim());
    return m.matches()
        ? new Rel(Integer.parseInt(m.group(1)), Character.toLowerCase(m.group(2).charAt(0)))
        : null;
  }

  /** A stored relative value: a {@code {n, unit}} map or a {@code "90d"} string. */
  static Rel rel(Object v) {
    if (v instanceof Map<?, ?> m) {
      Object n = m.get("n");
      Object u = m.get("unit");
      if (n != null && u != null && !String.valueOf(u).isEmpty()) {
        return new Rel(
            Integer.parseInt(String.valueOf(n)),
            String.valueOf(u).toLowerCase(Locale.ROOT).charAt(0));
      }
    }
    Rel r = v == null ? null : parseRel(String.valueOf(v));
    if (r == null) {
      throw new FilterException("Use an amount like 90d, 2w, 6m or 1y.");
    }
    return r;
  }

  static LocalDate minus(LocalDate d, Rel r) {
    return switch (r.unit()) {
      case 'w' -> d.minusWeeks(r.n());
      case 'm' -> d.minusMonths(r.n());
      case 'y' -> d.minusYears(r.n());
      default -> d.minusDays(r.n());
    };
  }

  static LocalDate plus(LocalDate d, Rel r) {
    return switch (r.unit()) {
      case 'w' -> d.plusWeeks(r.n());
      case 'm' -> d.plusMonths(r.n());
      case 'y' -> d.plusYears(r.n());
      default -> d.plusDays(r.n());
    };
  }

  /** {@code 2025} → [2025-01-01, 2026-01-01); {@code 2025-03} → March; a day → that day. */
  public static LocalDate[] range(String s) {
    String v = s.trim();
    try {
      if (v.matches("\\d{4}")) {
        LocalDate from = LocalDate.of(Integer.parseInt(v), 1, 1);
        return new LocalDate[] {from, from.plusYears(1)};
      }
      if (v.matches("\\d{4}-\\d{2}")) {
        YearMonth ym = YearMonth.parse(v);
        return new LocalDate[] {ym.atDay(1), ym.plusMonths(1).atDay(1)};
      }
      LocalDate d = LocalDate.parse(v);
      return new LocalDate[] {d, d.plusDays(1)};
    } catch (DateTimeParseException | NumberFormatException e) {
      throw new FilterException("Not a date: " + s + " (use 2025, 2025-03 or 2025-03-01).");
    }
  }

  /** True when {@code s} is a date, month or year the filter accepts. */
  public static boolean isDate(String s) {
    try {
      range(s);
      return true;
    } catch (FilterException e) {
      return false;
    }
  }
}
