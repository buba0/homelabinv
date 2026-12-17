package dev.homelabinv.desktop.scan;

import java.util.function.Consumer;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;

/**
 * Scan feedback sounds (SPEC 7.2): OK = high beep, error = low double beep. Reassign scan mode
 * (LABEL-REASSIGN 5.3) adds a short high beep for step 1 and a rising two-tone beep for a pair.
 */
public final class Beeper {
  public static volatile boolean enabled = true;

  /** Told about every beep ("ok", "error", "high", "rising"), even when sounds are off (tests). */
  public static volatile Consumer<String> listener;

  private Beeper() {}

  public static void ok() {
    tell("ok");
    play(new int[] {1800}, 70);
  }

  public static void error() {
    tell("error");
    play(new int[] {400, 0, 400}, 90);
  }

  /** Reassign step 1: a short high beep. */
  public static void high() {
    tell("high");
    play(new int[] {2200}, 50);
  }

  /** Reassign pair done: a rising two-tone beep. */
  public static void rising() {
    tell("rising");
    play(new int[] {1200, 1900}, 70);
  }

  private static void tell(String kind) {
    Consumer<String> l = listener;
    if (l != null) {
      l.accept(kind);
    }
  }

  private static void play(int[] freqs, int ms) {
    if (!enabled) {
      return;
    }
    Thread.ofVirtual()
        .start(
            () -> {
              float rate = 16000f;
              try (SourceDataLine line =
                  AudioSystem.getSourceDataLine(new AudioFormat(rate, 8, 1, true, false))) {
                line.open();
                line.start();
                for (int f : freqs) {
                  byte[] buf = new byte[(int) (rate * ms / 1000)];
                  for (int i = 0; i < buf.length && f > 0; i++) {
                    buf[i] = (byte) (Math.sin(2 * Math.PI * f * i / rate) * 60);
                  }
                  line.write(buf, 0, buf.length);
                }
                line.drain();
              } catch (Exception | LinkageError e) {
                // no sound device (servers, CI): silent
              }
            });
  }
}
