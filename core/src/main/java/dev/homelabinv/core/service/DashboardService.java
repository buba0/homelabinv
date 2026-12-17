package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The numbers behind the dashboard cards (SPEC 10.5), in one round of queries. */
public final class DashboardService {
  /** Attention counts; each maps to an Items filter or a screen. */
  public record Attention(
      int maintenanceOverdue,
      int loansOverdue,
      int warrantyEnding,
      int lowStock,
      int rmaStale,
      int agentsOffline,
      int printFailed,
      int faulty) {}

  /** A recent item for the "Recently added" card. */
  public record Recent(UUID id, String assetTag, String name, UUID photoId) {}

  /** "Last audit" per site. */
  public record SiteAudit(String site, Instant lastFinished) {}

  /** Everything on the dashboard. */
  public record Data(
      int owned,
      BigDecimal value,
      String currency,
      int deployedWatts,
      Map<Status, Integer> byStatus,
      Attention attention,
      List<Recent> recent,
      Map<YearMonth, BigDecimal> spending,
      List<SiteAudit> audits,
      List<UUID> racks) {}

  /**
   * A dashboard card made from a saved view (FILTERS 5.3, 7.2): its count, amber when the view
   * warns when not empty and has items. {@code view} null = the view was deleted or is no longer
   * shared with this user (the card offers Remove); {@code count} null = it couldn't be counted.
   */
  public record ViewCard(
      UUID viewId,
      dev.homelabinv.core.filter.ViewService.View view,
      Integer count,
      String problem) {
    public boolean warns() {
      return view != null && view.warnWhenNotEmpty() && count != null && count > 0;
    }

    public String title() {
      return view == null ? "View no longer available" : view.name();
    }
  }

  private final Database db;

  public DashboardService(Database db) {
    this.db = db;
  }

  /** The user's view cards, in their order, each with its count (FILTERS 7.2). */
  public List<ViewCard> viewCards(Actor actor) {
    var vs = new dev.homelabinv.core.filter.ViewService(db);
    var search = new dev.homelabinv.core.search.SearchService(db);
    List<ViewCard> out = new ArrayList<>();
    for (UUID id : vs.dashboardCards(actor)) {
      var v = vs.find(actor, id).orElse(null);
      if (v == null) {
        out.add(new ViewCard(id, null, null, "deleted or no longer shared"));
        continue;
      }
      try {
        out.add(new ViewCard(id, v, search.count(vs.spec(v)), null));
      } catch (RuntimeException e) {
        out.add(new ViewCard(id, v, null, e.getMessage()));
      }
    }
    return out;
  }

  public Data load() {
    return db.jdbi()
        .withHandle(
            h -> {
              int owned =
                  h.createQuery(
                          "SELECT COUNT(*) FROM items WHERE deleted_at IS NULL AND status NOT IN ('sold','disposed','lost','ordered')")
                      .mapTo(Integer.class)
                      .one();
              BigDecimal value =
                  h.createQuery(
                          "SELECT COALESCE(SUM(l.unit_price * l.quantity), 0) FROM purchase_lines l JOIN items i ON i.id = l.item_id"
                              + " WHERE l.deleted_at IS NULL AND i.deleted_at IS NULL AND i.status NOT IN ('sold','disposed','lost')")
                      .mapTo(BigDecimal.class)
                      .one();
              int watts =
                  h.createQuery(
                          "SELECT COALESCE(SUM(power_draw_w), 0) FROM items WHERE deleted_at IS NULL AND status = 'deployed'")
                      .mapTo(Integer.class)
                      .one();
              Map<Status, Integer> by = new LinkedHashMap<>();
              for (Status s : Status.values()) {
                by.put(s, 0);
              }
              h.createQuery(
                      "SELECT status, COUNT(*) FROM items WHERE deleted_at IS NULL GROUP BY status")
                  .map((rs, c) -> by.put(Status.fromDb(rs.getString(1)), rs.getInt(2)))
                  .list();
              LocalDate today = LocalDate.now();
              int maint =
                  (int)
                      MaintenanceService.due(h, today, 0).stream()
                          .filter(d -> d.dueOn().isBefore(today))
                          .count();
              int loans =
                  h.createQuery(
                          "SELECT COUNT(*) FROM loans WHERE returned_on IS NULL AND due_on < :t")
                      .bind("t", today)
                      .mapTo(Integer.class)
                      .one();
              int warranty =
                  h.createQuery(
                          "SELECT COUNT(DISTINCT l.item_id) FROM purchase_lines l JOIN items i ON i.id = l.item_id WHERE l.deleted_at IS NULL AND i.deleted_at IS NULL"
                              + " AND l.warranty_end BETWEEN :a AND :b AND i.status NOT IN ('sold','disposed','lost')")
                      .bind("a", today)
                      .bind("b", today.plusDays(30))
                      .mapTo(Integer.class)
                      .one();
              int low =
                  h.createQuery(
                          "SELECT COUNT(*) FROM items WHERE deleted_at IS NULL AND is_consumable = TRUE AND min_quantity IS NOT NULL AND quantity < min_quantity")
                      .mapTo(Integer.class)
                      .one();
              int rma =
                  h.createQuery(
                          "SELECT COUNT(*) FROM rma_cases WHERE deleted_at IS NULL AND outcome IS NULL AND sent_on < :d")
                      .bind("d", today.minusDays(30))
                      .mapTo(Integer.class)
                      .one();
              int agents =
                  h.createQuery(
                          "SELECT COUNT(*) FROM agents a WHERE (a.last_seen_at IS NULL OR a.last_seen_at < UTC_TIMESTAMP(6) - INTERVAL 90 SECOND)"
                              + " AND EXISTS (SELECT 1 FROM printers p WHERE p.agent_name = a.name AND p.deleted_at IS NULL)")
                      .mapTo(Integer.class)
                      .one();
              // FIXES F-03: every condition that counts as faulty
              int faulty =
                  h.createQuery(
                          "SELECT COUNT(*) FROM items i WHERE i.deleted_at IS NULL AND "
                              + dev.homelabinv.core.repo.ConditionDao.effective(
                                  "i.condition_id", "i.item_condition")
                              + " IN (SELECT code FROM conditions WHERE counts_as_faulty)"
                              + " AND i.status NOT IN ('sold','disposed','lost')")
                      .mapTo(Integer.class)
                      .one();
              int failed =
                  h.createQuery("SELECT COUNT(*) FROM label_jobs WHERE status = 'failed'")
                      .mapTo(Integer.class)
                      .one();
              List<Recent> recent =
                  h.createQuery(
                          "SELECT id, asset_tag, name, photo_id FROM items WHERE deleted_at IS NULL ORDER BY created_at DESC LIMIT 6")
                      .map(
                          (rs, c) ->
                              new Recent(
                                  UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                                  rs.getString(2),
                                  rs.getString(3),
                                  UuidArgumentFactory.fromBytes(rs.getBytes(4))))
                      .list();
              Map<YearMonth, BigDecimal> spend = new LinkedHashMap<>();
              YearMonth start = YearMonth.now().minusMonths(23);
              for (int i = 0; i < 24; i++) {
                spend.put(start.plusMonths(i), BigDecimal.ZERO);
              }
              h.createQuery(
                      "SELECT YEAR(p.order_date), MONTH(p.order_date), SUM(l.unit_price * l.quantity) FROM purchases p JOIN purchase_lines l ON l.purchase_id = p.id"
                          + " WHERE p.deleted_at IS NULL AND l.deleted_at IS NULL AND p.order_date >= :s GROUP BY 1, 2")
                  .bind("s", start.atDay(1))
                  .map(
                      (rs, c) ->
                          spend.put(YearMonth.of(rs.getInt(1), rs.getInt(2)), rs.getBigDecimal(3)))
                  .list();
              List<SiteAudit> audits = new ArrayList<>();
              h.createQuery(
                      "SELECT l.code, (SELECT MAX(s.finished_at) FROM audit_sessions s JOIN locations x ON x.id = s.location_id"
                          + " WHERE s.status = 'finished' AND s.expected_ids IS NULL"
                          + " AND (x.id = l.id OR x.path LIKE CONCAT(l.path, '%'))) FROM locations l"
                          + " WHERE l.deleted_at IS NULL AND l.type = 'site' AND l.kind IS NULL ORDER BY l.code")
                  .map(
                      (rs, c) -> {
                        java.sql.Timestamp t = rs.getTimestamp(2);
                        return audits.add(
                            new SiteAudit(rs.getString(1), t == null ? null : t.toInstant()));
                      })
                  .list();
              List<UUID> racks =
                  h.createQuery(
                          "SELECT id FROM locations WHERE deleted_at IS NULL AND type = 'rack' ORDER BY code")
                      .mapTo(UUID.class)
                      .list();
              return new Data(
                  owned,
                  value,
                  SettingsService.getString(
                      h, "currency", dev.homelabinv.core.service.LocalDefaults.currency()),
                  watts,
                  by,
                  new Attention(maint, loans, warranty, low, rma, agents, failed, faulty),
                  recent,
                  spend,
                  audits,
                  racks);
            });
  }
}
