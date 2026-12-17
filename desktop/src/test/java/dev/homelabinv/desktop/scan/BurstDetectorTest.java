package dev.homelabinv.desktop.scan;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** SPEC 7.1: ≥ 6 characters < 35 ms apart ending with Enter are a scan; typing is not. */
class BurstDetectorTest {
  @Test
  void scannerBurstIsAScan() {
    BurstDetector b = new BurstDetector(6, 35);
    long t = 1000;
    for (char c : "HL-000123".toCharArray()) {
      b.typed(c, t);
      t += 8;
    }
    assertThat(b.enter(t)).contains("HL-000123");
  }

  @Test
  void typingIsNot() {
    BurstDetector b = new BurstDetector(6, 35);
    long t = 1000;
    for (char c : "HL-000123".toCharArray()) {
      b.typed(c, t);
      t += 120;
    }
    assertThat(b.enter(t)).isEmpty();
  }

  @Test
  void shortBurstIsNotAndAPauseRestarts() {
    BurstDetector b = new BurstDetector(6, 35);
    long t = 1000;
    for (char c : "abc".toCharArray()) {
      b.typed(c, t);
      t += 5;
    }
    assertThat(b.enter(t)).isEmpty();
    // slow prefix, then a fast burst: only the burst counts
    b.typed('x', 2000);
    assertThat(b.typed('H', 2500)).isTrue();
    t = 2500;
    for (char c : "L-000999".toCharArray()) {
      t += 10;
      b.typed(c, t);
    }
    assertThat(b.enter(t + 10)).contains("HL-000999");
  }
}
