package dev.homelabinv.core.repo;

import java.time.LocalDate;
import java.util.UUID;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/** purchases and purchase_lines (SPEC 2.7). Extended in phase 7. */
public interface PurchaseDao {
  /** SPEC 5.3 "received": sets the purchase's received_date when blank. */
  @SqlUpdate(
      "UPDATE purchases p JOIN purchase_lines pl ON pl.purchase_id = p.id"
          + " SET p.received_date = :d, p.updated_by = :by, p.version = p.version + 1"
          + " WHERE pl.item_id = :i AND p.received_date IS NULL AND p.deleted_at IS NULL")
  int markReceived(@Bind("i") UUID itemId, @Bind("d") LocalDate date, @Bind("by") UUID by);

  /** Latest warranty end over the item's purchase lines, or null. */
  @SqlQuery("SELECT MAX(warranty_end) FROM purchase_lines WHERE item_id = :i")
  LocalDate warrantyEnd(@Bind("i") UUID itemId);
}
