package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Loan;
import dev.homelabinv.core.domain.RmaCase;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.domain.StatusTransitions;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.LoanDao;
import dev.homelabinv.core.repo.RmaDao;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Loans (SPEC 8.4, {@code inv lend / return}). Lending is the status change to lent_out; returning
 * goes back to the status the item had before (or in_stock when that isn't allowed).
 */
public final class LoanService {
  private final Database db;
  private final StatusService status;

  public LoanService(Database db) {
    this.db = db;
    this.status = new StatusService(db);
  }

  public StatusService.Result lend(
      Actor actor, Item item, String borrower, LocalDate due, String contact) {
    Permissions.require(actor, Action.EDIT_LOANS);
    Map<String, String> f = new LinkedHashMap<>();
    f.put("borrower", borrower);
    if (due != null) {
      f.put("due_on", due.toString());
    }
    if (contact != null) {
      f.put("contact", contact);
    }
    return status.change(
        actor,
        new StatusService.Change(item.id(), item.version(), Status.LENT_OUT, f, false, null, null));
  }

  /** Back from a loan; {@code target} null = the status it had before the loan. */
  public StatusService.Result giveBack(Actor actor, Item item, String conditionIn, Status target) {
    Permissions.require(actor, Action.EDIT_LOANS);
    if (item.status() != Status.LENT_OUT) {
      throw new ValidationException(
          "not_lent_out", "status", item.assetTag() + " is not lent out.");
    }
    Status to = target;
    if (to == null) {
      Loan open = db.jdbi().withExtension(LoanDao.class, d -> d.openFor(item.id())).orElse(null);
      to =
          open != null && StatusTransitions.isAllowed(Status.LENT_OUT, open.previousStatus())
              ? open.previousStatus()
              : Status.IN_STOCK;
    }
    Map<String, String> f = new LinkedHashMap<>();
    if (conditionIn != null) {
      f.put("condition_in", conditionIn);
    }
    return status.change(
        actor, new StatusService.Change(item.id(), item.version(), to, f, false, null, null));
  }

  public List<Loan> open() {
    return db.jdbi().withExtension(LoanDao.class, LoanDao::open);
  }

  public List<Loan> returned(int limit) {
    return db.jdbi().withExtension(LoanDao.class, d -> d.returned(limit));
  }

  public List<Loan> forItem(UUID itemId) {
    return db.jdbi().withExtension(LoanDao.class, d -> d.forItem(itemId));
  }

  public List<RmaCase> rmaCases(UUID itemId) {
    return db.jdbi().withExtension(RmaDao.class, d -> d.forItem(itemId));
  }
}
