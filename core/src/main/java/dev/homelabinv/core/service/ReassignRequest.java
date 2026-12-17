package dev.homelabinv.core.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What the user asked for in Reassign Label, Swap Labels, the scan mode or {@code inv tag}
 * (LABEL-REASSIGN.md 7.3). Build it with {@link #move}, {@link #toNew} or {@link #swap}, then
 * adjust with the {@code with…} methods.
 *
 * @param code the scanned code (normalised by the service: HL-123 → HL-000123)
 * @param toItemId the new owner B, or null when {@code newItem} is set
 * @param newItem fields for a new B (Add Item with the code locked), or null
 * @param oldOwner what the old owner A gets: a new code (default) or B's old code (swap)
 * @param oldCodeFate what happens to B's old code: retired (default) or back to the pool
 * @param reason optional, stored in history (max 200 characters)
 * @param acceptWarnings the user ticked "I understand" (needed for the sold-item warning)
 * @param fromVersion A's version the user saw (null: don't check)
 * @param toVersion B's version the user saw (null: don't check)
 * @param override admin choice for a code that isn't owned or unclaimed (3.1)
 * @param stickersInPlace swap only: the stickers are already on the right devices (5.1)
 */
public record ReassignRequest(
    String code,
    UUID toItemId,
    NewItem newItem,
    OldOwner oldOwner,
    OldCodeFate oldCodeFate,
    String reason,
    boolean acceptWarnings,
    Integer fromVersion,
    Integer toVersion,
    Override override,
    boolean stickersInPlace) {

  /** What the old owner A gets. */
  public enum OldOwner {
    NEW_CODE,
    SWAP
  }

  /** What happens to B's old code. */
  public enum OldCodeFate {
    RETIRE,
    POOL
  }

  /** Admin-only ways to use a code that is neither owned nor unclaimed (3.1). */
  public enum Override {
    NONE,
    /** A voided pool tag: un-void it and use it. */
    BRING_BACK,
    /** A retired code whose sticker was kept after all. */
    REUSE,
    /** A code in HomelabInv format that was never issued. */
    ADOPT
  }

  /** A new B: the same input as Add Item. */
  public record NewItem(Map<String, ?> fields, Map<String, ?> custom, Collection<String> tags) {
    public NewItem {
      fields = fields == null ? Map.of() : fields;
      custom = custom == null ? Map.of() : custom;
      tags = tags == null ? List.of() : tags;
    }
  }

  public ReassignRequest {
    oldOwner = oldOwner == null ? OldOwner.NEW_CODE : oldOwner;
    oldCodeFate = oldCodeFate == null ? OldCodeFate.RETIRE : oldCodeFate;
    override = override == null ? Override.NONE : override;
    reason = reason == null || reason.isBlank() ? null : reason.strip();
    if (reason != null && reason.length() > 200) {
      throw new dev.homelabinv.core.error.ValidationException(
          "reason_too_long", "reason", "Reason: at most 200 characters.");
    }
  }

  /** Move {@code code} to the existing item {@code to}. */
  public static ReassignRequest move(String code, UUID to) {
    return new ReassignRequest(
        code, to, null, OldOwner.NEW_CODE, OldCodeFate.RETIRE, null, false, null, null, null, true);
  }

  /** Move {@code code} onto a new item. */
  public static ReassignRequest toNew(String code, NewItem item) {
    return new ReassignRequest(
        code, null, item, OldOwner.NEW_CODE, null, null, false, null, null, null, true);
  }

  /** Swap: A (owner of {@code code}) and {@code to} exchange codes. */
  public static ReassignRequest swap(String code, UUID to, boolean stickersInPlace) {
    return new ReassignRequest(
        code, to, null, OldOwner.SWAP, null, null, false, null, null, null, stickersInPlace);
  }

  public ReassignRequest withFate(OldCodeFate f) {
    return new ReassignRequest(
        code,
        toItemId,
        newItem,
        oldOwner,
        f,
        reason,
        acceptWarnings,
        fromVersion,
        toVersion,
        override,
        stickersInPlace);
  }

  public ReassignRequest withOldOwner(OldOwner o) {
    return new ReassignRequest(
        code,
        toItemId,
        newItem,
        o,
        oldCodeFate,
        reason,
        acceptWarnings,
        fromVersion,
        toVersion,
        override,
        stickersInPlace);
  }

  public ReassignRequest withReason(String r) {
    return new ReassignRequest(
        code,
        toItemId,
        newItem,
        oldOwner,
        oldCodeFate,
        r,
        acceptWarnings,
        fromVersion,
        toVersion,
        override,
        stickersInPlace);
  }

  public ReassignRequest withAcceptWarnings(boolean a) {
    return new ReassignRequest(
        code,
        toItemId,
        newItem,
        oldOwner,
        oldCodeFate,
        reason,
        a,
        fromVersion,
        toVersion,
        override,
        stickersInPlace);
  }

  public ReassignRequest withVersions(Integer from, Integer to) {
    return new ReassignRequest(
        code,
        toItemId,
        newItem,
        oldOwner,
        oldCodeFate,
        reason,
        acceptWarnings,
        from,
        to,
        override,
        stickersInPlace);
  }

  public ReassignRequest withOverride(Override o) {
    return new ReassignRequest(
        code,
        toItemId,
        newItem,
        oldOwner,
        oldCodeFate,
        reason,
        acceptWarnings,
        fromVersion,
        toVersion,
        o,
        stickersInPlace);
  }

  public ReassignRequest withStickersInPlace(boolean s) {
    return new ReassignRequest(
        code,
        toItemId,
        newItem,
        oldOwner,
        oldCodeFate,
        reason,
        acceptWarnings,
        fromVersion,
        toVersion,
        override,
        s);
  }
}
