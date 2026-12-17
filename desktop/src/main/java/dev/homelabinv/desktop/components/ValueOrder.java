package dev.homelabinv.desktop.components;

import java.math.BigDecimal;
import java.text.Collator;
import java.util.Comparator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How table cells sort (FIXES F-12): by meaning, not by text. Numbers numerically, sizes ("8 TB")
 * by bytes, dates chronologically, enums (status, condition) in their declared order, text in
 * natural order ("Disk 2" before "Disk 10"), case-insensitive, Polish letters in Polish order.
 * Empty values are not handled here: {@link HRowSorter} keeps them last in both directions.
 */
public final class ValueOrder implements Comparator<Object> {
  public static final ValueOrder INSTANCE = new ValueOrder();

  private static final Pattern SIZE =
      Pattern.compile(
          "(?i)^\\s*(\\d+(?:[.,]\\d+)?)\\s*(B|KB|MB|GB|TB|PB|KIB|MIB|GIB|TIB|PIB)\\s*$");
  private static final Pattern CHUNK = Pattern.compile("\\d+|\\D+");

  private final Collator collator;

  private ValueOrder() {
    collator = Collator.getInstance(Locale.forLanguageTag("pl"));
    collator.setStrength(Collator.SECONDARY); // case-insensitive, accents count
  }

  /** True for null, blank text and "—" placeholders. */
  public static boolean isEmpty(Object v) {
    if (v == null) {
      return true;
    }
    if (v instanceof CharSequence s) {
      String t = s.toString().strip();
      return t.isEmpty() || t.equals("—") || t.equals("-");
    }
    return false;
  }

  /** Bytes for "8 TB", "960 GB", "512 MiB"; null when {@code s} is not a size. */
  public static BigDecimal bytes(String s) {
    Matcher m = SIZE.matcher(s);
    if (!m.matches()) {
      return null;
    }
    BigDecimal n = new BigDecimal(m.group(1).replace(',', '.'));
    String u = m.group(2).toUpperCase(Locale.ROOT);
    boolean binary = u.contains("I");
    int step =
        switch (u.charAt(0)) {
          case 'K' -> 1;
          case 'M' -> 2;
          case 'G' -> 3;
          case 'T' -> 4;
          case 'P' -> 5;
          default -> 0;
        };
    return n.multiply(BigDecimal.valueOf(binary ? 1024 : 1000).pow(step));
  }

  @Override
  @SuppressWarnings({"unchecked", "rawtypes"})
  public int compare(Object a, Object b) {
    if (a instanceof Number x && b instanceof Number y) {
      return new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString()));
    }
    if (a instanceof Enum<?> x
        && b instanceof Enum<?> y
        && x.getDeclaringClass() == y.getDeclaringClass()) {
      return Integer.compare(x.ordinal(), y.ordinal());
    }
    if (a instanceof Comparable x
        && b != null
        && a.getClass() == b.getClass()
        && !(a instanceof String)) {
      return x.compareTo(b); // dates, times, booleans
    }
    String s = text(a);
    String t = text(b);
    BigDecimal bs = bytes(s);
    BigDecimal bt = bytes(t);
    if (bs != null && bt != null) {
      return bs.compareTo(bt);
    }
    return natural(s, t);
  }

  private static String text(Object o) {
    if (o instanceof Enum<?> e) {
      return dev.homelabinv.core.i18n.Labels.of(e);
    }
    return String.valueOf(o);
  }

  /** Natural order: digit runs compare as numbers, the rest with the Polish collator. */
  public int natural(String a, String b) {
    Matcher ma = CHUNK.matcher(a);
    Matcher mb = CHUNK.matcher(b);
    while (true) {
      boolean ha = ma.find();
      boolean hb = mb.find();
      if (!ha || !hb) {
        return ha ? 1 : hb ? -1 : collator.compare(a, b);
      }
      String ca = ma.group();
      String cb = mb.group();
      int c;
      if (Character.isDigit(ca.charAt(0)) && Character.isDigit(cb.charAt(0))) {
        c = new java.math.BigInteger(ca).compareTo(new java.math.BigInteger(cb));
      } else {
        c = collator.compare(ca, cb);
      }
      if (c != 0) {
        return c;
      }
    }
  }
}
