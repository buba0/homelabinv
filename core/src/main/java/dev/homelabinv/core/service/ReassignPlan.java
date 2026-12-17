package dev.homelabinv.core.service;

import dev.homelabinv.core.domain.Item;
import java.util.List;
import java.util.UUID;

/**
 * What a reassignment will do (LABEL-REASSIGN.md 4.3, 7.4), built by the same code that runs it, as
 * a rolled-back dry run. Drives the dialog's summary, warnings and print boxes, and the CLI's plan
 * output.
 *
 * @param mode move, swap, claim_existing, adopt or reuse (null when refused before it is known)
 * @param code the normalised scanned code
 * @param state what the code is now (3.1)
 * @param from the old owner A (null when the code had no owner)
 * @param to the new owner B (null when B is new or not chosen yet)
 * @param toIsNew B is created by this reassignment
 * @param fromNewCode A's new code (move; a preview in a dry run) or B's old code (swap)
 * @param toOldCode B's code before (null when B is new)
 * @param oldCodeFate retired, pool or swapped (null when B is new)
 * @param toLabelState B's label state afterwards
 * @param fromLabelState A's label state afterwards (null without A)
 * @param movedStickerFits the moved sticker shows only the code (3.5)
 * @param otherStickerFits swap: B's old sticker, now on A, shows only the code
 * @param poolNote under "Keep the sticker as a blank tag" when B's old label shows more (3.4)
 * @param lines the plain-language summary (4.3)
 * @param warnings every warning (3.1–3.5, 6.2); some need "I understand"
 * @param todo the physical steps for afterwards (4.4)
 * @param prints labels to offer printing afterwards (4.4 step 5)
 * @param refusal why it can't be done, or null
 * @param queuedJobsCancelled queued print jobs for A or B that are (or would be) cancelled (6.2)
 * @param savedViews saved views whose query mentions a changed code (6.6)
 */
public record ReassignPlan(
    String mode,
    String code,
    TagService.CodeState state,
    Item from,
    Item to,
    boolean toIsNew,
    String fromNewCode,
    String toOldCode,
    String oldCodeFate,
    TagService.LabelState toLabelState,
    TagService.LabelState fromLabelState,
    boolean movedStickerFits,
    Boolean otherStickerFits,
    String poolNote,
    List<String> lines,
    List<Warning> warnings,
    List<String> todo,
    List<Print> prints,
    Refusal refusal,
    List<UUID> queuedJobsCancelled,
    List<SavedViewMention> savedViews) {

  /** A warning; {@code needsAck}: Reassign stays disabled until "I understand" is ticked. */
  public record Warning(String code, String text, boolean needsAck) {}

  /** A label to offer printing afterwards ({@code itemId} null: the new B, known after saving). */
  public record Print(UUID itemId, String what, boolean defaultOn) {}

  /**
   * Why it can't be done. {@code step}: label, target or details (which dialog step shows it).
   * {@code adminOption}: what an admin may do instead (null when nothing).
   */
  public record Refusal(
      String code, String step, String message, ReassignRequest.Override adminOption) {}

  /** A saved view whose query mentions {@code oldCode}; {@code newCode} is the suggested update. */
  public record SavedViewMention(UUID viewId, String name, String oldCode, String newCode) {}

  public boolean ok() {
    return refusal == null;
  }

  public boolean needsAck() {
    return warnings.stream().anyMatch(Warning::needsAck);
  }

  /** The summary as one text, numbered, plus the closing line. */
  public String summary() {
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < lines.size(); i++) {
      b.append(i + 1).append(". ").append(lines.get(i)).append('\n');
    }
    if (refusal == null && mode != null) {
      b.append("Notes, photos, history and everything else stay with each item.");
    }
    return b.toString().strip();
  }
}
