package dev.homelabinv.core.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The {@code bytes} custom field type (SPEC 2.3): "8TB", "960 GB", "512GiB" → bytes. Decimal
 * suffixes (KB, MB, GB, TB, PB) are powers of 1000, binary ones (KiB…PiB) powers of 1024.
 */
public final class Bytes {
  private static final Pattern P =
      Pattern.compile("^\\s*([0-9]+(?:[.,][0-9]+)?)\\s*([KMGTP]?)(I?)(B?)\\s*$");

  private Bytes() {}

  public static long parse(String raw) {
    if (raw == null) {
      throw new IllegalArgumentException("empty size");
    }
    Matcher m = P.matcher(raw.toUpperCase(Locale.ROOT));
    if (!m.matches() || (!m.group(3).isEmpty() && (m.group(2).isEmpty() || m.group(4).isEmpty()))) {
      throw new IllegalArgumentException(
          "Not a size: '" + raw + "' (examples: 8TB, 960 GB, 512GiB, 4000000000)");
    }
    BigDecimal n = new BigDecimal(m.group(1).replace(',', '.'));
    int power = m.group(2).isEmpty() ? 0 : "KMGTP".indexOf(m.group(2)) + 1;
    BigDecimal base = BigDecimal.valueOf(m.group(3).isEmpty() ? 1000 : 1024);
    BigDecimal bytes = n.multiply(base.pow(power)).setScale(0, RoundingMode.HALF_UP);
    try {
      return bytes.longValueExact();
    } catch (ArithmeticException e) {
      throw new IllegalArgumentException("Size too large: " + raw, e);
    }
  }

  /** Human form with decimal units, e.g. 8000000000000 → "8 TB", 960197124096 → "960.2 GB". */
  public static String format(long bytes) {
    String[] units = {"B", "KB", "MB", "GB", "TB", "PB"};
    double v = bytes;
    int u = 0;
    while (v >= 1000 && u < units.length - 1) {
      v /= 1000;
      u++;
    }
    String num =
        BigDecimal.valueOf(v)
            .setScale(1, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString();
    return num + " " + units[u];
  }
}
