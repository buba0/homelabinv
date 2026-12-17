package dev.homelabinv.cli.commands;

import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ReassignRequest;
import java.util.Locale;
import picocli.CommandLine.Option;

/**
 * Options shared by {@code inv tag reassign / swap / claim / adopt / reuse} (LABEL-REASSIGN.md 8).
 */
public final class ReassignOptions {
  @Option(
      names = "--old-owner",
      paramLabel = "new-code|swap",
      description = "What the old owner gets: new-code (default) or swap (B's old code).")
  String oldOwner;

  @Option(
      names = "--old-code",
      paramLabel = "retire|pool",
      description = "The new owner's old code: retire (default) or pool (keep it as a blank tag).")
  String oldCode;

  @Option(names = "--reason", description = "Stored in the code history (max 200 characters).")
  String reason;

  @Option(names = "--print", description = "Print the labels that need it afterwards.")
  boolean print;

  @Option(names = "--printer", description = "Printer for --print (default printer otherwise).")
  String printer;

  @Option(
      names = "--accept-warnings",
      description = "Accept a warning that needs confirming (the sold-item warning).")
  boolean acceptWarnings;

  @Option(
      names = {"--yes", "-y"},
      description = "Don't ask.")
  boolean yes;

  @Option(names = "--json", description = "Print the plan (dry run) or, with --yes, the result.")
  boolean json;

  ReassignRequest.OldOwner oldOwner() {
    if (oldOwner == null) {
      return null;
    }
    return switch (oldOwner.trim().toLowerCase(Locale.ROOT).replace('_', '-')) {
      case "new-code", "new" -> ReassignRequest.OldOwner.NEW_CODE;
      case "swap" -> ReassignRequest.OldOwner.SWAP;
      default ->
          throw new ValidationException(
              "old_owner_invalid", "old-owner", "--old-owner: new-code or swap");
    };
  }

  ReassignRequest.OldCodeFate oldCode() {
    if (oldCode == null) {
      return null;
    }
    return switch (oldCode.trim().toLowerCase(Locale.ROOT)) {
      case "retire", "retired" -> ReassignRequest.OldCodeFate.RETIRE;
      case "pool", "blank" -> ReassignRequest.OldCodeFate.POOL;
      default ->
          throw new ValidationException(
              "old_code_invalid", "old-code", "--old-code: retire or pool");
    };
  }

  /** Applies --old-owner, --old-code and --reason to {@code r}. */
  ReassignRequest apply(ReassignRequest r) {
    ReassignRequest out = r;
    if (oldOwner() != null) {
      out = out.withOldOwner(oldOwner());
    }
    if (oldCode() != null) {
      out = out.withFate(oldCode());
    }
    if (reason != null) {
      out = out.withReason(reason);
    }
    return out;
  }
}
