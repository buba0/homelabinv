package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.LocationType;
import dev.homelabinv.core.domain.RackNumbering;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.repo.LocationDao;
import dev.homelabinv.core.util.ShortCodes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** The location tree (SPEC 2.4, 4, rules 1–2). */
public final class LocationService {
  public static final int MAX_DEPTH = 9;

  /** Fields of a location form. Null short code = suggest one from the name. */
  public record LocationInput(
      String name,
      String shortCode,
      LocationType type,
      UUID parentId,
      Integer rackUnits,
      RackNumbering rackNumbering,
      String address,
      boolean offsite,
      String notes) {}

  /** A tree node with direct and total (incl. sub-locations) active item counts. */
  public record Node(Location location, int directItems, int totalItems) {}

  private final Database db;

  public LocationService(Database db) {
    this.db = db;
  }

  public static String hex(UUID id) {
    return id.toString().replace("-", "").toLowerCase(Locale.ROOT);
  }

  public Location get(UUID id) {
    return db.jdbi().withHandle(h -> get(h, id));
  }

  public static Location get(Handle h, UUID id) {
    return h.attach(LocationDao.class)
        .findById(id)
        .orElseThrow(() -> new NotFoundException("No location " + id));
  }

  public Location byCode(String code) {
    return db.jdbi().withHandle(h -> byCode(h, code));
  }

  static Location byCode(Handle h, String code) {
    String c = code.trim().toUpperCase(Locale.ROOT);
    return h.attach(LocationDao.class)
        .findByCode(c)
        .orElseThrow(() -> new NotFoundException("No location with code " + c));
  }

  public List<Location> list() {
    return db.jdbi().withExtension(LocationDao.class, LocationDao::list);
  }

  public List<Location> children(UUID parentId) {
    return db.jdbi().withExtension(LocationDao.class, d -> d.children(parentId));
  }

  /** Top level (street or site) → ... → this location. */
  public List<Location> breadcrumb(UUID id) {
    return db.jdbi().withHandle(h -> breadcrumb(h, get(h, id)));
  }

  public static List<Location> breadcrumb(Handle h, Location l) {
    LocationDao dao = h.attach(LocationDao.class);
    List<Location> out = new ArrayList<>();
    for (String part : l.path().split("/")) {
      if (part.isEmpty()) {
        continue;
      }
      UUID id = fromHex(part);
      dao.findAnyById(id).ifPresent(out::add);
    }
    return out;
  }

  static UUID fromHex(String hex) {
    return UUID.fromString(
        hex.substring(0, 8)
            + "-"
            + hex.substring(8, 12)
            + "-"
            + hex.substring(12, 16)
            + "-"
            + hex.substring(16, 20)
            + "-"
            + hex.substring(20));
  }

  /** All locations in tree order (by code) with item counts. */
  public List<Node> tree() {
    return db.jdbi()
        .withHandle(
            h -> {
              LocationDao dao = h.attach(LocationDao.class);
              List<Location> all = dao.list();
              Map<UUID, Integer> direct = dao.itemCounts();
              List<Node> out = new ArrayList<>();
              for (Location l : all) {
                int total = 0;
                for (Location o : all) {
                  if (o.path().startsWith(l.path())) {
                    total += direct.getOrDefault(o.id(), 0);
                  }
                }
                out.add(new Node(l, direct.getOrDefault(l.id(), 0), total));
              }
              return out;
            });
  }

  public static String suggestShortCode(String name) {
    return ShortCodes.suggest(name);
  }

  public Location create(Actor actor, LocationInput in) {
    Permissions.require(actor, Action.EDIT_LOCATIONS);
    return db.tx(
        h -> {
          LocationDao dao = h.attach(LocationDao.class);
          UUID id = Ids.newId();
          Location parent = in.parentId() == null ? null : lockParent(h, in.parentId());
          String name = name(in.name());
          String sc = shortCode(in.shortCode(), name);
          LocationType type = in.type();
          checkType(type, parent);
          checkSibling(dao, in.parentId(), name, id);
          String path = (parent == null ? "/" : parent.path()) + hex(id) + "/";
          int depth = parent == null ? 0 : parent.depth() + 1;
          if (depth > MAX_DEPTH) {
            throw new ValidationException(
                "location_too_deep", "parent", "Locations go at most 10 levels deep.");
          }
          String code = parent == null ? sc : parent.code() + "-" + sc;
          checkCode(dao, code, id);
          Integer units = rackUnits(type, in.rackUnits());
          String address = type.hasAddress() ? blank(in.address(), 300, "address") : null;
          dao.insert(
              id,
              name,
              sc,
              code,
              type.typeColumn(),
              type.kindColumn(),
              in.parentId(),
              path,
              depth,
              units,
              (in.rackNumbering() == null ? RackNumbering.BOTTOM_UP : in.rackNumbering()).db(),
              address,
              in.offsite(),
              blank(in.notes(), 50_000, "notes"),
              actor.userId());
          Map<String, Object> changes = new LinkedHashMap<>();
          changes.put("name", List.of(name));
          changes.put("code", java.util.Arrays.asList(null, code));
          changes.put("type", java.util.Arrays.asList(null, type.db()));
          HistoryRecorder.record(h, actor, "location", id, "create", changes);
          return get(h, id);
        });
  }

  /**
   * Edits a location. Changing the parent or short code rebuilds the paths and codes of everything
   * under it (rule 1); items keep their location_id.
   */
  public Location update(Actor actor, UUID id, int version, LocationInput in) {
    Permissions.require(actor, Action.EDIT_LOCATIONS);
    return db.tx(
        h -> {
          LocationDao dao = h.attach(LocationDao.class);
          Location old = dao.lock(id).orElseThrow(() -> new NotFoundException("No location " + id));
          if (old.version() != version) {
            throw new StaleDataException(
                "Location " + old.code() + " was changed by someone else.");
          }
          String name = name(in.name());
          String sc = shortCode(in.shortCode() == null ? old.shortCode() : in.shortCode(), name);
          LocationType type = in.type() == null ? old.type() : in.type();
          boolean moved = !java.util.Objects.equals(old.parentId(), in.parentId());
          Location parent = in.parentId() == null ? null : lockParent(h, in.parentId());
          if (parent != null && parent.path().startsWith(old.path())) {
            throw new ValidationException(
                "location_cycle",
                "parent",
                "Can't move " + old.code() + " under itself or one of its sub-locations.");
          }
          // Rows an older client wrote (e.g. a building straight under a street, which it sees as
          // a site) stay editable: the type rules are checked only when the type or parent changes.
          if (moved || type != old.type()) {
            checkType(type, parent);
          }
          for (Location child : type == old.type() ? List.<Location>of() : dao.children(id)) {
            if (!child.type().allowsParent(type)) {
              throw new ValidationException(
                  "location_parent_type_invalid",
                  "type",
                  "A " + child.type() + " (" + child.code() + ") can't sit in a " + type + ".");
            }
          }
          checkSibling(dao, in.parentId(), name, id);
          String path = (parent == null ? "/" : parent.path()) + hex(id) + "/";
          int depth = parent == null ? 0 : parent.depth() + 1;
          int subtree = dao.maxDepthUnder(old.path()) - old.depth();
          if (depth + subtree > MAX_DEPTH) {
            throw new ValidationException(
                "location_too_deep", "parent", "Locations go at most 10 levels deep.");
          }
          String code = parent == null ? sc : parent.code() + "-" + sc;
          if (!code.equals(old.code())) {
            checkCode(dao, code, id);
          }
          Integer units = rackUnits(type, in.rackUnits());
          if (type == LocationType.RACK) {
            for (Item it : new ItemDao(h).rackOccupants(id)) {
              if (it.rackUEnd() > units) {
                throw new ValidationException(
                    "rack_units_too_small",
                    "rack_units",
                    it.name() + " (" + it.assetTag() + ") sits at U" + it.rackUEnd() + ".");
              }
            }
          } else if (old.type() == LocationType.RACK
              && !new ItemDao(h).rackOccupants(id).isEmpty()) {
            throw new ValidationException(
                "rack_not_empty", "type", "Take the racked items out before changing the type.");
          }
          String address = type.hasAddress() ? blank(in.address(), 300, "address") : null;
          RackNumbering rn = in.rackNumbering() == null ? old.rackNumbering() : in.rackNumbering();
          String notes = blank(in.notes(), 50_000, "notes");
          dao.update(
              id,
              version,
              name,
              sc,
              code,
              type.typeColumn(),
              type.kindColumn(),
              in.parentId(),
              path,
              depth,
              units,
              rn.db(),
              address,
              in.offsite(),
              notes,
              old.photoId(),
              actor.userId());
          if (!path.equals(old.path()) || !code.equals(old.code())) {
            dao.rebuildDescendants(
                old.path(),
                old.path().length(),
                path,
                old.code().length(),
                code,
                depth - old.depth(),
                actor.userId());
          }
          Map<String, Object> changes =
              HistoryRecorder.diff(
                  "name",
                  old.name(),
                  name,
                  "short_code",
                  old.shortCode(),
                  sc,
                  "code",
                  old.code(),
                  code,
                  "type",
                  old.type().db(),
                  type.db(),
                  "rack_units",
                  old.rackUnits(),
                  units,
                  "rack_numbering",
                  old.rackNumbering().db(),
                  rn.db(),
                  "address",
                  old.address(),
                  address,
                  "is_offsite",
                  old.offsite(),
                  in.offsite(),
                  "notes",
                  old.notes(),
                  notes);
          if (moved) {
            Location oldParent =
                old.parentId() == null ? null : dao.findAnyById(old.parentId()).orElse(null);
            changes.put(
                "parent_id",
                java.util.Arrays.asList(
                    oldParent == null
                        ? null
                        : HistoryRecorder.ref(oldParent.id(), "code", oldParent.code()),
                    parent == null
                        ? null
                        : HistoryRecorder.ref(parent.id(), "code", parent.code())));
          }
          if (!changes.isEmpty()) {
            HistoryRecorder.record(h, actor, "location", id, moved ? "move" : "update", changes);
          }
          return get(h, id);
        });
  }

  /** Re-parents only (drag and drop in the tree). */
  public Location move(Actor actor, UUID id, UUID newParentId) {
    Location l = get(id);
    return update(
        actor,
        id,
        l.version(),
        new LocationInput(
            l.name(),
            l.shortCode(),
            l.type(),
            newParentId,
            l.rackUnits(),
            l.rackNumbering(),
            l.address(),
            l.offsite(),
            l.notes()));
  }

  /**
   * Soft delete (SPEC 4.4). Refused while it holds items or sub-locations, unless {@code
   * moveContentsToParent}, which moves them to the parent first.
   */
  public void delete(Actor actor, UUID id, int version, boolean moveContentsToParent) {
    Permissions.require(actor, Action.SOFT_DELETE);
    db.useTransaction(
        h -> {
          LocationDao dao = h.attach(LocationDao.class);
          Location l = dao.lock(id).orElseThrow(() -> new NotFoundException("No location " + id));
          if (l.version() != version) {
            throw new StaleDataException("Location " + l.code() + " was changed by someone else.");
          }
          int items = dao.directItemCount(id);
          int kids = dao.childCount(id);
          UUID req = Ids.newId();
          if (items + kids > 0) {
            if (!moveContentsToParent || l.parentId() == null) {
              throw new ValidationException(
                  "location_not_empty",
                  l.code()
                      + " still holds "
                      + items
                      + " item(s) and "
                      + kids
                      + " sub-location(s). Move them first"
                      + (l.parentId() == null
                          ? "."
                          : ", or tick \"Move contents to the parent\"."));
            }
            Location parent = lockParent(h, l.parentId());
            for (Location child : dao.children(id)) {
              checkType(child.type(), parent);
            }
            ItemDao items2 = new ItemDao(h);
            for (Item it : items2.inLocation(id)) {
              if (it.parentId() != null) {
                continue; // children follow their parent item
              }
              Map<String, Object> cols = new LinkedHashMap<>();
              cols.put("location_id", parent.id());
              cols.put("rack_u_start", null);
              cols.put("rack_u_height", null);
              if (items2.update(it.id(), it.version(), cols, actor.userId()) == 0) {
                throw new StaleDataException(it.assetTag() + " was changed by someone else.");
              }
              items2.setLocationOfDescendants(it.id(), parent.id(), actor.userId());
              HistoryRecorder.record(
                  h,
                  actor,
                  req,
                  "item",
                  it.id(),
                  "move",
                  HistoryRecorder.diff(
                      "location_id",
                      HistoryRecorder.ref(l.id(), "code", l.code()),
                      HistoryRecorder.ref(parent.id(), "code", parent.code())));
            }
            for (Location child : dao.children(id)) {
              moveInTx(h, actor, req, child, parent);
            }
          }
          if (dao.softDelete(id, version, actor.userId()) == 0) {
            throw new StaleDataException("Location " + l.code() + " was changed by someone else.");
          }
          HistoryRecorder.record(
              h,
              actor,
              req,
              "location",
              id,
              "delete",
              HistoryRecorder.diff("code", l.code(), null));
        });
  }

  public void restore(Actor actor, UUID id) {
    Permissions.require(actor, Action.RESTORE_OR_PURGE);
    db.useTransaction(
        h -> {
          LocationDao dao = h.attach(LocationDao.class);
          Location l = dao.findAnyById(id).orElseThrow(() -> new NotFoundException("No location"));
          if (l.parentId() != null && dao.findById(l.parentId()).isEmpty()) {
            throw new ValidationException(
                "location_parent_deleted", "Restore the parent location first.");
          }
          checkCode(dao, l.code(), id);
          checkSibling(dao, l.parentId(), l.name(), id);
          dao.restore(id, actor.userId());
          HistoryRecorder.record(h, actor, "location", id, "restore", Map.of());
        });
  }

  private static void moveInTx(Handle h, Actor actor, UUID req, Location l, Location parent) {
    LocationDao dao = h.attach(LocationDao.class);
    String path = parent.path() + hex(l.id()) + "/";
    String code = parent.code() + "-" + l.shortCode();
    checkCode(dao, code, l.id());
    checkSibling(dao, parent.id(), l.name(), l.id());
    dao.update(
        l.id(),
        l.version(),
        l.name(),
        l.shortCode(),
        code,
        l.type().typeColumn(),
        l.type().kindColumn(),
        parent.id(),
        path,
        parent.depth() + 1,
        l.rackUnits(),
        l.rackNumbering().db(),
        l.address(),
        l.offsite(),
        l.notes(),
        l.photoId(),
        actor.userId());
    dao.rebuildDescendants(
        l.path(),
        l.path().length(),
        path,
        l.code().length(),
        code,
        parent.depth() + 1 - l.depth(),
        actor.userId());
    HistoryRecorder.record(
        h, actor, req, "location", l.id(), "move", HistoryRecorder.diff("code", l.code(), code));
  }

  private static Location lockParent(Handle h, UUID parentId) {
    return h.attach(LocationDao.class)
        .lock(parentId)
        .orElseThrow(() -> new NotFoundException("No parent location " + parentId));
  }

  private static void checkType(LocationType type, Location parent) {
    if (type == null) {
      throw new ValidationException("location_type_required", "type", "Pick a type.");
    }
    if (!type.allowsParent(parent == null ? null : parent.type())) {
      List<String> opts = new ArrayList<>();
      if (LocationType.TOP_LEVEL.contains(type)) {
        opts.add("top level");
      }
      type.allowedParents().forEach(t -> opts.add(t.db()));
      String allowed = String.join(", ", opts);
      throw new ValidationException(
          "location_parent_type_invalid",
          "parent",
          "A "
              + type
              + (parent == null ? " needs a parent" : " can't sit in a " + parent.type())
              + " (allowed: "
              + allowed
              + ").");
    }
  }

  private static void checkSibling(LocationDao dao, UUID parentId, String name, UUID self) {
    if (dao.siblingsNamed(parentId, name, self) > 0) {
      throw new ValidationException(
          "location_name_taken", "name", "There is already a " + name + " here.");
    }
  }

  private static void checkCode(LocationDao dao, String code, UUID self) {
    if (code.length() > 120) {
      throw new ValidationException("location_code_too_long", "short_code", "Code too long.");
    }
    dao.findByCode(code)
        .filter(o -> !o.id().equals(self))
        .ifPresent(
            o -> {
              throw new ValidationException(
                  "location_code_taken", "short_code", "Code " + code + " is already used.");
            });
  }

  private static String name(String n) {
    String t = n == null ? "" : n.trim();
    if (t.isEmpty() || t.length() > 80) {
      throw new ValidationException("location_name_invalid", "name", "Name: 1–80 characters.");
    }
    return t;
  }

  private static String shortCode(String sc, String name) {
    String c =
        sc == null || sc.isBlank() ? ShortCodes.suggest(name) : sc.trim().toUpperCase(Locale.ROOT);
    if (!ShortCodes.valid(c)) {
      throw new ValidationException(
          "short_code_invalid", "short_code", "Short code: 2–8 characters, A–Z and 0–9.");
    }
    return c;
  }

  private static Integer rackUnits(LocationType type, Integer units) {
    if (type != LocationType.RACK) {
      if (units != null) {
        throw new ValidationException(
            "rack_units_not_rack", "rack_units", "Only racks have rack units.");
      }
      return null;
    }
    int u = units == null ? 42 : units;
    if (u < 1 || u > 60) {
      throw new ValidationException("rack_units_invalid", "rack_units", "Rack units: 1–60.");
    }
    return u;
  }

  private static String blank(String s, int max, String field) {
    if (s == null || s.isBlank()) {
      return null;
    }
    String t = s.trim();
    if (t.length() > max) {
      throw new ValidationException(field + "_too_long", field, "Max " + max + " characters.");
    }
    return t;
  }
}
