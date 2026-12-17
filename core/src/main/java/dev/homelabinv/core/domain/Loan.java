package dev.homelabinv.core.domain;

import java.time.LocalDate;
import java.util.UUID;

/** A loan (SPEC 2.9). Open while {@code returnedOn} is null. */
public record Loan(
    UUID id,
    UUID itemId,
    String borrowerName,
    String borrowerContact,
    LocalDate loanedOn,
    LocalDate dueOn,
    LocalDate returnedOn,
    Condition conditionOut,
    Condition conditionIn,
    Status previousStatus,
    String notes,
    int version) {
  public boolean open() {
    return returnedOn == null;
  }

  public boolean overdue(LocalDate today) {
    return open() && dueOn != null && dueOn.isBefore(today);
  }
}
