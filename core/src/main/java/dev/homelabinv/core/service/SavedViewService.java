package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.domain.SavedView;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.SavedViewDao;
import dev.homelabinv.core.search.ItemSearchDao.Sort;
import dev.homelabinv.core.search.QueryParser;
import dev.homelabinv.core.util.Json;
import java.util.List;
import java.util.UUID;

/**
 * Saved views (SPEC 10.4): personal for anyone who can view, shared for admins. Viewers may keep
 * personal views: they change nothing in the inventory.
 */
public final class SavedViewService {
  private final Database db;

  public SavedViewService(Database db) {
    this.db = db;
  }

  public List<SavedView> list(Actor actor) {
    Permissions.require(actor, Action.VIEW);
    return db.jdbi().withExtension(SavedViewDao.class, d -> d.visibleTo(actor.userId()));
  }

  public SavedView save(Actor actor, SavedView v) {
    Permissions.require(actor, Action.VIEW);
    validate(v);
    if (v.shared() && actor.role() != Role.ADMIN) {
      throw new PermissionDeniedException("Only admins can save shared views.");
    }
    return db.tx(
        h -> {
          SavedViewDao dao = h.attach(SavedViewDao.class);
          String cols =
              v.columns() == null || v.columns().isEmpty() ? null : Json.write(v.columns());
          UUID owner = v.shared() ? null : actor.userId();
          if (v.id() == null) {
            UUID id = Ids.newId();
            dao.insert(
                id,
                owner,
                v.name().trim(),
                v.query().trim(),
                cols,
                v.sort(),
                v.pinned(),
                actor.userId());
            HistoryRecorder.record(
                h,
                actor,
                "saved_view",
                id,
                "create",
                HistoryRecorder.diff(
                    "name", null, v.name().trim(), "query", null, v.query().trim()));
            return dao.findById(id).orElseThrow();
          }
          SavedView old =
              dao.findById(v.id()).orElseThrow(() -> new NotFoundException("No view " + v.id()));
          checkOwner(actor, old);
          if (dao.update(
                  v.id(),
                  v.version(),
                  v.name().trim(),
                  v.query().trim(),
                  cols,
                  v.sort(),
                  v.pinned(),
                  actor.userId())
              == 0) {
            throw new StaleDataException("View " + old.name() + " was changed by someone else.");
          }
          HistoryRecorder.record(
              h,
              actor,
              "saved_view",
              v.id(),
              "update",
              HistoryRecorder.diff(
                  "name",
                  old.name(),
                  v.name().trim(),
                  "query",
                  old.query(),
                  v.query().trim(),
                  "is_pinned",
                  old.pinned(),
                  v.pinned()));
          return dao.findById(v.id()).orElseThrow();
        });
  }

  public void delete(Actor actor, UUID id) {
    Permissions.require(actor, Action.VIEW);
    db.useTransaction(
        h -> {
          SavedViewDao dao = h.attach(SavedViewDao.class);
          SavedView old =
              dao.findById(id).orElseThrow(() -> new NotFoundException("No view " + id));
          checkOwner(actor, old);
          dao.softDelete(id, actor.userId());
          HistoryRecorder.record(
              h, actor, "saved_view", id, "delete", HistoryRecorder.diff("name", old.name(), null));
        });
  }

  private static void checkOwner(Actor actor, SavedView v) {
    if (v.shared() ? actor.role() != Role.ADMIN : !v.userId().equals(actor.userId())) {
      throw new PermissionDeniedException(
          v.shared()
              ? "Only admins can change shared views."
              : "That view belongs to someone else.");
    }
  }

  private static void validate(SavedView v) {
    if (v.name() == null || v.name().isBlank() || v.name().trim().length() > 80) {
      throw new ValidationException("view_name_invalid", "name", "Name: 1–80 characters.");
    }
    if (v.query() == null || v.query().length() > 1000) {
      throw new ValidationException("view_query_invalid", "query", "Query: max 1000 characters.");
    }
    QueryParser.parse(v.query()); // throws QueryParseException with the position
    if (v.sort() != null && !v.sort().isBlank()) {
      try {
        Sort.parse(v.sort());
      } catch (IllegalArgumentException e) {
        throw new ValidationException("view_sort_invalid", "sort", e.getMessage());
      }
    }
  }
}
