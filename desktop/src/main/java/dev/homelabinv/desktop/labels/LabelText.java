package dev.homelabinv.desktop.labels;

import dev.homelabinv.core.service.LabelPoolService.Batch;
import dev.homelabinv.core.service.LabelPoolService.Label;
import dev.homelabinv.core.service.LabelPoolService.State;
import dev.homelabinv.desktop.ui.DisplayZone;
import java.time.Instant;
import java.time.LocalDate;

/** Words and dates the pending-label windows share (PENDING-LABELS.md 4.2, 5.2). */
final class LabelText {
  private LabelText() {}

  /** 2026-12-12 in the display zone; empty for null. */
  static String date(Instant t) {
    return t == null ? "" : LocalDate.ofInstant(t, DisplayZone.zone()).toString();
  }

  /** "2026-12-12 · Order 1234", or just the date. */
  static String batch(Instant createdAt, String note) {
    if (createdAt == null) {
      return note == null ? "" : note;
    }
    return date(createdAt) + (note == null || note.isBlank() ? "" : " · " + note);
  }

  static String batch(Batch b) {
    return batch(b.createdAt(), b.note());
  }

  /**
   * "From a pending label · printed 2026-12-12 · batch Order 1234" (5.2); "not printed" for a
   * reserved one.
   */
  static String origin(Label l) {
    StringBuilder b = new StringBuilder("From a pending label");
    if (l.printedAt() != null) {
      b.append(" · printed ").append(date(l.printedAt()));
    } else {
      b.append(" · not printed");
    }
    if (l.batchId() != null) {
      String note = l.batchNote();
      b.append(" · batch ")
          .append(note == null || note.isBlank() ? date(l.batchCreatedAt()) : note);
    }
    return b.toString();
  }

  /** The state chip's words (4.2). */
  static String state(State s) {
    return s.label();
  }

  /** "misprinted" → "Misprinted". */
  static String reason(String r) {
    if (r == null || r.isBlank()) {
      return "";
    }
    return Character.toUpperCase(r.charAt(0)) + r.substring(1);
  }

  /** The label's prefix: {@code HL} of {@code HL-000612}. */
  static String prefix(String code) {
    int dash = code.lastIndexOf('-');
    return dash < 0 ? code : code.substring(0, dash);
  }
}
