package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.repo.TagPoolDao;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Pre-printed blank tags (SPEC 6.6): generate a batch, claim on item create, void. */
public final class TagPoolService {
  /** A generated batch and how it was printed. */
  public record Generated(UUID batchId, List<String> tags, PrintService.Outcome print) {}

  private final Database db;

  public TagPoolService(Database db) {
    this.db = db;
  }

  /**
   * Reserves {@code count} numbers into one batch, then prints them in one job (PENDING-LABELS
   * 3.3). No printer means "None (mark as printed)" (3.4): the labels go straight to pending. The
   * labels of a direct print or a PDF are pending as soon as it is sent; a queued job makes them
   * pending when the agent finishes it.
   */
  public Generated generate(
      Actor actor, int count, String prefix, Printer printer, LabelTemplate template) {
    LabelPoolService pool = new LabelPoolService(db);
    LabelPoolService.Reserved r =
        pool.reserve(
            actor,
            new LabelPoolService.BatchRequest(
                count,
                prefix,
                1,
                printer == null ? null : printer.id(),
                template == null ? null : template.id(),
                null,
                null,
                printer == null));
    PrintService.Outcome out = null;
    if (printer != null) {
      PrintService ps = new PrintService(db);
      out =
          ps.print(
              actor,
              printer,
              template,
              r.codes().stream().map(PrintService::blankTarget).toList(),
              1);
      if ("pdf".equals(out.mode())) {
        pool.markPrinted(actor, r.codes()); // the PDF is the print (3.3, decision)
      }
    }
    return new Generated(r.batch().id(), r.codes(), out);
  }

  public Optional<TagPoolDao.Entry> find(String tag) {
    return db.jdbi().withExtension(TagPoolDao.class, d -> d.find(tag));
  }

  /** True when the code is a pool tag that can still be claimed. */
  public boolean claimable(String tag) {
    return find(tag).map(e -> e.claimedItemId() == null && !e.voided()).orElse(false);
  }

  public List<TagPoolDao.Batch> batches() {
    return db.jdbi().withExtension(TagPoolDao.class, TagPoolDao::batches);
  }

  public List<TagPoolDao.Entry> batch(UUID id) {
    return db.jdbi().withExtension(TagPoolDao.class, d -> d.batch(id));
  }

  public void voidTag(Actor actor, String tag) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    db.useTransaction(
        h -> {
          TagPoolDao d = h.attach(TagPoolDao.class);
          TagPoolDao.Entry e =
              d.lock(tag).orElseThrow(() -> new NotFoundException("Not a pool tag: " + tag));
          if (e.claimedItemId() != null) {
            throw new ValidationException("tag_claimed", "tag", tag + " is already on an item.");
          }
          d.voidTag(tag);
        });
  }
}
