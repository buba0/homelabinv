package dev.homelabinv.core.util;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Asset tag format and scanner normalisation (SPEC 6.1). */
public final class AssetTags {
  private static final Pattern TAG = Pattern.compile("^([A-Z]{1,6})-0*(\\d{1,12})$");
  private static final Pattern PREFIX = Pattern.compile("^[A-Z]{1,6}$");

  private AssetTags() {}

  public static String format(String prefix, long number, int digits) {
    return prefix + "-" + String.format(Locale.ROOT, "%0" + digits + "d", number);
  }

  /**
   * Trims, upper-cases and pads: {@code " hl-123 "} → {@code HL-000123}. Empty when the text is not
   * shaped like a tag.
   */
  public static Optional<String> normalise(String raw, int digits) {
    if (raw == null) {
      return Optional.empty();
    }
    Matcher m = TAG.matcher(raw.trim().toUpperCase(Locale.ROOT));
    if (!m.matches()) {
      return Optional.empty();
    }
    return Optional.of(format(m.group(1), Long.parseLong(m.group(2)), digits));
  }

  public static boolean validPrefix(String p) {
    return p != null && PREFIX.matcher(p).matches();
  }

  /** The number part of a normalised tag. */
  public static long number(String tag) {
    return Long.parseLong(tag.substring(tag.indexOf('-') + 1));
  }
}
