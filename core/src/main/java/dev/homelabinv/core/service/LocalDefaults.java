package dev.homelabinv.core.service;

import java.time.ZoneId;
import java.util.Currency;
import java.util.Locale;

/**
 * Neutral fallbacks when a database has no {@code display_timezone} or {@code currency} row
 * (RELEASE-PREP 4.2): this computer's time zone and its locale's currency (EUR if the locale names
 * no country). A database made by the setup wizard stores the creating computer's values.
 */
public final class LocalDefaults {
  private LocalDefaults() {}

  public static String zoneId() {
    return ZoneId.systemDefault().getId();
  }

  public static String currency() {
    try {
      Locale l = Locale.getDefault();
      return l.getCountry().isEmpty() ? "EUR" : Currency.getInstance(l).getCurrencyCode();
    } catch (IllegalArgumentException e) {
      return "EUR";
    }
  }
}
