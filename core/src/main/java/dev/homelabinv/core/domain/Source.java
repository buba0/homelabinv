package dev.homelabinv.core.domain;

import java.util.Locale;

/** Where a change came from (history_events.source). */
public enum Source {
  DESKTOP,
  CLI,
  AGENT,
  IMPORT,
  SYSTEM;

  public String db() {
    return name().toLowerCase(Locale.ROOT);
  }
}
