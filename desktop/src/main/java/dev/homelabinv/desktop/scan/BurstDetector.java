package dev.homelabinv.desktop.scan;

import java.util.Optional;

/**
 * Tells scanner bursts from typing (SPEC 7.1): {@code minLength} or more characters, each less than
 * {@code maxGapMs} after the previous one, ending with Enter.
 */
public final class BurstDetector {
  private final int minLength;
  private final long maxGapMs;
  private final StringBuilder buf = new StringBuilder();
  private long last = Long.MIN_VALUE;

  public BurstDetector(int minLength, long maxGapMs) {
    this.minLength = minLength;
    this.maxGapMs = maxGapMs;
  }

  /** A printable character arrived at {@code when}. Returns true when it starts a new burst. */
  public boolean typed(char c, long when) {
    boolean fresh = buf.isEmpty() || when - last >= maxGapMs;
    if (fresh) {
      buf.setLength(0);
    }
    buf.append(c);
    last = when;
    return fresh;
  }

  /** Enter arrived: the buffered characters if they were a scan, else empty. Resets either way. */
  public Optional<String> enter(long when) {
    boolean scan = buf.length() >= minLength && when - last < maxGapMs;
    String s = buf.toString();
    buf.setLength(0);
    last = Long.MIN_VALUE;
    return scan ? Optional.of(s) : Optional.empty();
  }

  public int length() {
    return buf.length();
  }

  public void reset() {
    buf.setLength(0);
    last = Long.MIN_VALUE;
  }
}
