package dev.homelabinv.core.scan;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.service.LabelPoolService;
import java.util.List;
import java.util.UUID;

/** What a scanned code resolved to (SPEC 7.1 resolution order). */
public sealed interface ScanResult {
  /** The normalised code. */
  String code();

  /** An asset tag, serial or MAC matched one item. */
  record ItemHit(String code, Item item) implements ScanResult {}

  /** A location code. */
  record LocationHit(String code, Location location) implements ScanResult {}

  /**
   * A pre-printed label that isn't an item yet (PENDING-LABELS 5.1): waiting to be filled, or not
   * recorded as printed. {@code label} carries its state and draft.
   */
  record PendingLabel(String code, LabelPoolService.Label label) implements ScanResult {
    public LabelPoolService.State state() {
      return label.state();
    }

    /** True when no print was ever recorded ("Fill it anyway?"). */
    public boolean notPrinted() {
      return label.state() == LabelPoolService.State.RESERVED;
    }
  }

  /** A label that was thrown away (7.7): "HL-… was thrown away on … (lost)." */
  record VoidedLabel(String code, LabelPoolService.Label label) implements ScanResult {
    public String text() {
      return text(code, label);
    }

    public static String text(String code, LabelPoolService.Label label) {
      StringBuilder b = new StringBuilder(code).append(" was thrown away");
      if (label.voidedAt() != null) {
        b.append(" on ")
            .append(java.time.LocalDate.ofInstant(label.voidedAt(), java.time.ZoneOffset.UTC));
      }
      if (label.voidedReason() != null) {
        b.append(" (").append(label.voidedReason());
        if (label.voidedNote() != null) {
          b.append(": ").append(label.voidedNote());
        }
        b.append(')');
      }
      return b.append('.').toString();
    }
  }

  /** A number only that several codes have (7.2): {@code codes} to pick from. */
  record Ambiguous(String code, List<String> codes) implements ScanResult {}

  /** Shaped like a code with a prefix in use, but never issued (5.1). */
  record NeverIssued(String code) implements ScanResult {
    /** "No label HL-009999 has been printed." */
    public String text() {
      return "No label " + code + " has been printed.";
    }
  }

  /** A serial shared by several items. */
  record MultipleItems(String code, List<Item> items) implements ScanResult {}

  /** {@code C:xxxxxxxx}: a connection (cable). */
  record ConnectionHit(String code, UUID connectionId, String label) implements ScanResult {}

  /**
   * A retired code (LABEL-REASSIGN 6.4): it was given up in a reassignment. {@code lastOwner} and
   * {@code lastOwnerCodeNow} say where it was and what that item is now (null when purged).
   */
  record RetiredCode(
      String code,
      java.time.Instant retiredAt,
      UUID lastOwnerId,
      String lastOwnerName,
      String lastOwnerCodeNow)
      implements ScanResult {
    /** "HL-000200 was retired on 2026-12-09. It was on Mouse B, which is now HL-000123." */
    public String text() {
      StringBuilder b = new StringBuilder(code).append(" was retired");
      if (retiredAt != null) {
        b.append(" on ").append(java.time.LocalDate.ofInstant(retiredAt, java.time.ZoneOffset.UTC));
      }
      b.append('.');
      if (lastOwnerName != null) {
        b.append(" It was on ").append(lastOwnerName);
        if (lastOwnerCodeNow != null) {
          b.append(", which is now ").append(lastOwnerCodeNow);
        }
        b.append('.');
      }
      return b.append(" Peel this label off.").toString();
    }
  }

  /** Nothing matched. */
  record Unknown(String code) implements ScanResult {}
}
