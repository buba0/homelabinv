package dev.homelabinv.core.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.core.service.Permissions;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/**
 * Saved views (FILTERS.md 5): a filter + sort + columns under a name, for one screen. Own, shared
 * (editors and admins can share) and built-in (read-only) views; per-user pins, order, shortcuts
 * and screen preferences. Every save writes the filter as text ({@code query}, read by 1.x clients)
 * and as a tree ({@code spec}, by id, so renames don't break it).
 */
public final class ViewService {
  /** Where a view comes from (5.1 groups). */
  public enum Kind {
    MINE,
    SHARED,
    BUILTIN
  }

  /** A view as one user sees it. */
  public record View(
      UUID id,
      String screen,
      String name,
      UUID ownerId,
      String ownerName,
      Kind kind,
      String query,
      String specJson,
      String sort,
      List<String> columns,
      String grouping,
      boolean warnWhenNotEmpty,
      boolean notifyWhenFound,
      String colour,
      boolean defaultForAll,
      boolean pinned,
      Integer shortcut,
      int position,
      int version,
      boolean shared) {
    public boolean editableBy(Actor a) {
      return switch (kind) {
        case BUILTIN -> false;
        case MINE -> true;
        case SHARED -> a.role() == Role.ADMIN || a.userId().equals(ownerId);
      };
    }
  }

  /** What Save / Save as View asks for (5.2). {@code id} null = new. */
  public record Input(
      UUID id,
      int version,
      String screen,
      String name,
      FilterSpec spec,
      String sort,
      List<String> columns,
      String grouping,
      boolean shared,
      boolean warnWhenNotEmpty,
      boolean notifyWhenFound,
      String colour,
      boolean defaultForAll) {}

  private static final ObjectMapper JSON = new ObjectMapper();
  private final Database db;

  public ViewService(Database db) {
    this.db = db;
  }

  // ================================================================== reading

  /** Every view {@code actor} can open on {@code screen}: own, shared, built-in (5.1). */
  public List<View> list(Actor actor, String screen) {
    Permissions.require(actor, Action.VIEW);
    return db.jdbi().withHandle(h -> list(h, actor, screen, null));
  }

  private static List<View> list(Handle h, Actor actor, String screen, UUID onlyId) {
    String sql =
        "SELECT v.*, u.username AS owner_name, p.view_id AS pinned, p.shortcut, p.position"
            + " FROM saved_views v"
            + " LEFT JOIN app_users u ON u.id = COALESCE(v.user_id, v.created_by)"
            + " LEFT JOIN user_view_pins p ON p.view_id = v.id AND p.user_id = :me"
            + " WHERE v.deleted_at IS NULL"
            + (screen == null ? "" : " AND v.screen = :screen")
            + (onlyId == null ? "" : " AND v.id = :id")
            + " AND (v.user_id = :me OR v.user_id IS NULL OR v.shared)"
            + " ORDER BY v.is_builtin, v.name";
    var q = h.createQuery(sql).bind("me", actor.userId());
    if (screen != null) {
      q.bind("screen", screen);
    }
    if (onlyId != null) {
      q.bind("id", onlyId);
    }
    return q.map((rs, ctx) -> view(rs, actor)).list();
  }

  public Optional<View> find(Actor actor, UUID id) {
    Permissions.require(actor, Action.VIEW);
    return db.jdbi().withHandle(h -> list(h, actor, null, id).stream().findFirst());
  }

  /** A view by name for {@code inv ls --view}: own first, then shared, then built-in. */
  public Optional<View> byName(Actor actor, String screen, String name) {
    return list(actor, screen).stream()
        .filter(v -> v.name().equalsIgnoreCase(name.trim()))
        .min(java.util.Comparator.comparing(View::kind));
  }

  /** The view's filter tree: the stored spec, or the text parsed now (views saved before V15). */
  public FilterSpec spec(View v) {
    if (v.specJson() != null) {
      return FilterSpec.parse(v.specJson());
    }
    return db.jdbi()
        .withHandle(
            h ->
                new TextFilter(
                        Screens.registry(h, v.screen()),
                        Resolver.of(h),
                        dev.homelabinv.core.service.ItemService.tagDigits(h))
                    .parse(v.query())
                    .spec());
  }

  /**
   * A name for a new view, made from its filter (5.2): the "Reads:" text of each top-level
   * condition joined with " · " ("Category is Network · warranty end in the next 90 days"), at most
   * 80 characters. "All items" for an empty filter.
   */
  public String suggestName(FilterSpec spec) {
    if (spec == null || spec.isEmpty()) {
      return "All items";
    }
    String name =
        db.jdbi()
            .withHandle(
                h -> {
                  TextFilter tf =
                      new TextFilter(
                          Screens.registry(h, spec.screen()),
                          Resolver.of(h),
                          dev.homelabinv.core.service.ItemService.tagDigits(h));
                  FilterNode.Group root = spec.root();
                  if (root.op() != FilterNode.Op.AND || root.not()) {
                    return plain(tf.reads(spec));
                  }
                  List<String> parts = new ArrayList<>();
                  for (FilterNode n : root.items()) {
                    parts.add(
                        plain(
                            tf.reads(
                                new FilterSpec(spec.v(), spec.screen(), root.with(List.of(n))))));
                  }
                  return String.join(" · ", parts);
                });
    return name.length() <= 80 ? name : name.substring(0, 79).trim() + "…";
  }

  private static String plain(String reads) {
    String s = reads.replace(" (including inside)", "");
    return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
  }

  /** Pinned views in the user's sidebar order (5.3). */
  public List<View> pinned(Actor actor) {
    return list(actor, null).stream()
        .filter(View::pinned)
        .sorted(java.util.Comparator.comparingInt(View::position).thenComparing(View::name))
        .toList();
  }

  /** The view on Mod+Alt+{@code n} (or whatever 2.5 settled on), if any. */
  public Optional<View> byShortcut(Actor actor, int n) {
    return pinned(actor).stream()
        .filter(v -> v.shortcut() != null && v.shortcut() == n)
        .findFirst();
  }

  // ================================================================== writing

  /** Save / Save as New (5.2). Returns the saved view. */
  public View save(Actor actor, Input in) {
    Permissions.require(actor, Action.VIEW);
    String name = in.name() == null ? "" : in.name().trim();
    if (name.isEmpty() || name.length() > 80) {
      throw new ValidationException("view_name_invalid", "name", "Name: 1–80 characters.");
    }
    if (in.shared() && !Permissions.allowed(actor.role(), Action.EDIT_ITEMS)) {
      throw new PermissionDeniedException("Viewers can't share views.");
    }
    if (in.defaultForAll() && actor.role() != Role.ADMIN) {
      throw new PermissionDeniedException("Only admins can make a view the default for everyone.");
    }
    String screen = in.screen() == null ? "items" : in.screen();
    if (Screens.key(screen).isEmpty()) {
      throw new ValidationException("view_screen_invalid", "screen", "No list called " + screen);
    }
    if (in.sort() != null && !in.sort().isBlank() && "items".equals(screen)) {
      try {
        dev.homelabinv.core.search.ItemSearchDao.Sort.parse(in.sort());
      } catch (IllegalArgumentException e) {
        throw new ValidationException("view_sort_invalid", "sort", e.getMessage());
      }
    }
    if (in.spec() == null) {
      throw new ValidationException(
          "view_filter_missing", "spec", "A view needs a filter (it may be empty).");
    }
    return db.tx(
        h -> {
          FieldRegistry reg = Screens.registry(h, screen);
          if (!"items".equals(screen) && !ListQuery.sortable(reg, in.sort())) {
            throw new ValidationException(
                "view_sort_invalid", "sort", "Can't sort this list by " + in.sort());
          }
          new FilterCompiler(reg, java.time.ZoneOffset.UTC).compile(in.spec().root()); // checks
          String text =
              new TextFilter(
                      reg, Resolver.of(h), dev.homelabinv.core.service.ItemService.tagDigits(h))
                  .print(in.spec());
          if (text.length() > 1000) {
            throw new ValidationException(
                "view_query_invalid",
                "query",
                "This filter is too long to save (1000 characters as text).");
          }
          int clash =
              h.createQuery(
                      "SELECT COUNT(*) FROM saved_views WHERE deleted_at IS NULL AND screen = :s"
                          + " AND LOWER(name) = LOWER(:n) AND user_id <=> :o AND (:id IS NULL OR id <> :id)")
                  .bind("s", screen)
                  .bind("n", name)
                  .bind("o", in.id() == null ? actor.userId() : ownerOf(h, in.id()))
                  .bind("id", in.id())
                  .mapTo(Integer.class)
                  .one();
          if (clash > 0) {
            throw new ValidationException(
                "view_name_taken", "name", "You already have a view called " + name + ".");
          }
          String cols = in.columns() == null || in.columns().isEmpty() ? null : json(in.columns());
          UUID id;
          if (in.id() == null) {
            id = Ids.newId();
            h.createUpdate(
                    "INSERT INTO saved_views (id, user_id, screen, name, query, spec, columns, sort,"
                        + " is_pinned, shared, group_by, warn_when_not_empty, notify, colour,"
                        + " is_default_for_all, created_by, updated_by) VALUES (:id, :u, :s, :n, :q,"
                        + " :spec, :c, :sort, FALSE, :sh, :g, :w, :nt, :col, :d, :u, :u)")
                .bind("id", id)
                .bind("u", actor.userId())
                .bind("s", screen)
                .bind("n", name)
                .bind("q", text)
                .bind("spec", in.spec().json())
                .bind("c", cols)
                .bind("sort", blank(in.sort()))
                .bind("sh", in.shared())
                .bind("g", blank(in.grouping()))
                .bind("w", in.warnWhenNotEmpty())
                .bind("nt", in.notifyWhenFound())
                .bind("col", blank(in.colour()))
                .bind("d", in.defaultForAll())
                .execute();
          } else {
            View old =
                list(h, actor, null, in.id()).stream()
                    .findFirst()
                    .orElseThrow(() -> new NotFoundException("No such view."));
            if (!old.editableBy(actor)) {
              throw new PermissionDeniedException(
                  old.kind() == Kind.BUILTIN
                      ? "Built-in views can't be changed. Duplicate it to make your own."
                      : "This view belongs to " + old.ownerName() + ". Use Save as New.");
            }
            id = in.id();
            int n =
                h.createUpdate(
                        "UPDATE saved_views SET name = :n, query = :q, spec = :spec, columns = :c,"
                            + " sort = :sort, shared = :sh, group_by = :g, warn_when_not_empty = :w,"
                            + " notify = :nt, colour = :col, is_default_for_all = :d, updated_by = :u,"
                            + " version = version + 1 WHERE id = :id AND version = :v")
                    .bind("n", name)
                    .bind("q", text)
                    .bind("spec", in.spec().json())
                    .bind("c", cols)
                    .bind("sort", blank(in.sort()))
                    .bind("sh", in.shared() || old.ownerId() == null)
                    .bind("g", blank(in.grouping()))
                    .bind("w", in.warnWhenNotEmpty())
                    .bind("nt", in.notifyWhenFound())
                    .bind("col", blank(in.colour()))
                    .bind("d", in.defaultForAll())
                    .bind("u", actor.userId())
                    .bind("id", id)
                    .bind("v", in.version())
                    .execute();
            if (n == 0) {
              throw new StaleDataException("View " + old.name() + " was changed by someone else.");
            }
          }
          if (in.defaultForAll()) {
            h.createUpdate(
                    "UPDATE saved_views SET is_default_for_all = FALSE WHERE screen = :s AND id <> :id")
                .bind("s", screen)
                .bind("id", id)
                .execute();
          }
          return list(h, actor, null, id).get(0);
        });
  }

  private static UUID ownerOf(Handle h, UUID id) {
    return h.createQuery("SELECT user_id FROM saved_views WHERE id = :id")
        .bind("id", id)
        .mapTo(UUID.class)
        .findOne()
        .orElse(null);
  }

  /** How many other users pinned it (asked before deleting a shared view, 5.4). */
  public int pinnedByOthers(Actor actor, UUID viewId) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT COUNT(*) FROM user_view_pins WHERE view_id = :v AND user_id <> :me")
                    .bind("v", viewId)
                    .bind("me", actor.userId())
                    .mapTo(Integer.class)
                    .one());
  }

  public void delete(Actor actor, UUID id) {
    Permissions.require(actor, Action.VIEW);
    db.useTransaction(
        h -> {
          View v =
              list(h, actor, null, id).stream()
                  .findFirst()
                  .orElseThrow(() -> new NotFoundException("No such view."));
          if (!v.editableBy(actor)) {
            throw new PermissionDeniedException(
                v.kind() == Kind.BUILTIN
                    ? "Built-in views can't be deleted."
                    : "This view isn't yours.");
          }
          h.createUpdate(
                  "UPDATE saved_views SET deleted_at = UTC_TIMESTAMP(6), updated_by = :u WHERE id = :id")
              .bind("u", actor.userId())
              .bind("id", id)
              .execute();
          h.createUpdate("DELETE FROM user_view_pins WHERE view_id = :id").bind("id", id).execute();
        });
  }

  // ===================================================================== pins

  /** Pins a view to the user's sidebar (at the end), or unpins it. */
  public void pin(Actor actor, UUID viewId, boolean pinned) {
    Permissions.require(actor, Action.VIEW);
    db.useTransaction(
        h -> {
          if (!pinned) {
            h.createUpdate("DELETE FROM user_view_pins WHERE user_id = :u AND view_id = :v")
                .bind("u", actor.userId())
                .bind("v", viewId)
                .execute();
            return;
          }
          if (list(h, actor, null, viewId).isEmpty()) {
            throw new NotFoundException("No such view.");
          }
          h.createUpdate(
                  "INSERT IGNORE INTO user_view_pins (user_id, view_id, position)"
                      + " SELECT :u, :v, COALESCE(MAX(position), 0) + 1 FROM user_view_pins WHERE user_id = :u")
              .bind("u", actor.userId())
              .bind("v", viewId)
              .execute();
        });
  }

  /** Sidebar order after a drag (5.3). */
  public void reorder(Actor actor, List<UUID> viewIds) {
    db.useTransaction(
        h -> {
          int pos = 1;
          for (UUID v : viewIds) {
            h.createUpdate(
                    "UPDATE user_view_pins SET position = :p WHERE user_id = :u AND view_id = :v")
                .bind("p", pos++)
                .bind("u", actor.userId())
                .bind("v", v)
                .execute();
          }
        });
  }

  /** Gives a pinned view shortcut {@code n} (1–9), taking it from any other view; null clears. */
  public void shortcut(Actor actor, UUID viewId, Integer n) {
    if (n != null && (n < 1 || n > 9)) {
      throw new ValidationException("shortcut_invalid", "shortcut", "Shortcut: 1–9.");
    }
    db.useTransaction(
        h -> {
          if (n != null) {
            h.createUpdate(
                    "UPDATE user_view_pins SET shortcut = NULL WHERE user_id = :u AND shortcut = :n")
                .bind("u", actor.userId())
                .bind("n", n)
                .execute();
          }
          int done =
              h.createUpdate(
                      "UPDATE user_view_pins SET shortcut = :n WHERE user_id = :u AND view_id = :v")
                  .bind("n", n)
                  .bind("u", actor.userId())
                  .bind("v", viewId)
                  .execute();
          if (done == 0) {
            throw new ValidationException("view_not_pinned", "shortcut", "Pin the view first.");
          }
        });
  }

  /** The next free shortcut for a new view (5.2 default), or null if 1–9 are all taken. */
  public Integer nextFreeShortcut(Actor actor) {
    List<Integer> used =
        pinned(actor).stream().map(View::shortcut).filter(java.util.Objects::nonNull).toList();
    for (int i = 1; i <= 9; i++) {
      if (!used.contains(i)) {
        return i;
      }
    }
    return null;
  }

  // ============================================================ last used (5.6)

  /**
   * Records that {@code actor} opened a view now (Manage Views "last used", FILTERS 5.6). On a
   * database before V17 nothing is recorded; a view deleted meanwhile is ignored.
   */
  public void markUsed(Actor actor, UUID viewId) {
    try {
      db.useTransaction(
          h ->
              h.createUpdate(
                      "INSERT INTO user_view_usage (user_id, view_id, last_used_at)"
                          + " SELECT :u, v.id, UTC_TIMESTAMP(6) FROM saved_views v"
                          + " WHERE v.id = :v AND v.deleted_at IS NULL"
                          + " ON DUPLICATE KEY UPDATE last_used_at = UTC_TIMESTAMP(6)")
                  .bind("u", actor.userId())
                  .bind("v", viewId)
                  .execute());
    } catch (org.jdbi.v3.core.JdbiException e) {
      if (!noUsageTable(e)) {
        throw e;
      }
    }
  }

  /** When {@code actor} last opened each view (5.6); empty on a database before V17. */
  public java.util.Map<UUID, java.time.Instant> lastUsed(Actor actor) {
    Permissions.require(actor, Action.VIEW);
    try {
      return db.jdbi()
          .withHandle(
              h -> {
                java.util.Map<UUID, java.time.Instant> out = new java.util.HashMap<>();
                h.createQuery(
                        "SELECT view_id, last_used_at FROM user_view_usage WHERE user_id = :u")
                    .bind("u", actor.userId())
                    .map((rs, ctx) -> java.util.Map.entry(uuid(rs, "view_id"), rs.getTimestamp(2)))
                    .forEach(e -> out.put(e.getKey(), e.getValue().toInstant()));
                return out;
              });
    } catch (org.jdbi.v3.core.JdbiException e) {
      if (noUsageTable(e)) {
        return java.util.Map.of();
      }
      throw e;
    }
  }

  /** MySQL 1146 "table doesn't exist": a database before V17. */
  private static boolean noUsageTable(Throwable e) {
    for (Throwable c = e; c != null; c = c.getCause()) {
      if (c instanceof SQLException s && s.getErrorCode() == 1146) {
        return true;
      }
    }
    return false;
  }

  // ============================================================ screen prefs

  /** Last filter/sort/columns on a screen (7.3), as JSON; empty if none. */
  public Optional<String> lastState(Actor actor, String screen) {
    return pref(actor, screen, "last_state");
  }

  public void saveLastState(Actor actor, String screen, String json) {
    putPref(actor, screen, "last_state", json);
  }

  /** Quick chip field keys (2.4), or the default set. */
  public List<String> quickChips(Actor actor, String screen) {
    return pref(actor, screen, "quick_chips")
        .map(ViewService::stringList)
        .orElse(Screens.quickChips(screen));
  }

  public void saveQuickChips(Actor actor, String screen, List<String> keys) {
    putPref(actor, screen, "quick_chips", json(keys));
  }

  /**
   * The views the user put on the dashboard as cards (FILTERS 7.2 "Add card from view"), in their
   * order. Kept per user in {@code user_screen_prefs} (screen {@code dashboard}, {@code last_state
   * = {"cards": [ids]}}), so no schema change.
   */
  public List<UUID> dashboardCards(Actor actor) {
    return pref(actor, "dashboard", "last_state")
        .map(
            j -> {
              List<UUID> out = new java.util.ArrayList<>();
              try {
                for (var n : JSON.readTree(j).path("cards")) {
                  out.add(UUID.fromString(n.asText()));
                }
              } catch (JsonProcessingException | IllegalArgumentException e) {
                return List.<UUID>of();
              }
              return out;
            })
        .orElse(List.of());
  }

  public void saveDashboardCards(Actor actor, List<UUID> viewIds) {
    ObjectNode o = JSON.createObjectNode();
    var a = o.putArray("cards");
    new java.util.LinkedHashSet<>(viewIds).forEach(id -> a.add(id.toString()));
    putPref(actor, "dashboard", "last_state", o.toString());
  }

  /** Adds a view as a dashboard card (at the end; no-op if it is there). */
  public void addDashboardCard(Actor actor, UUID viewId) {
    find(actor, viewId).orElseThrow(() -> new NotFoundException("View not found."));
    List<UUID> cards = new java.util.ArrayList<>(dashboardCards(actor));
    if (!cards.contains(viewId)) {
      cards.add(viewId);
      saveDashboardCards(actor, cards);
    }
  }

  public void removeDashboardCard(Actor actor, UUID viewId) {
    List<UUID> cards = new java.util.ArrayList<>(dashboardCards(actor));
    if (cards.remove(viewId)) {
      saveDashboardCards(actor, cards);
    }
  }

  /** The view a screen opens with: the user's own default, else an admin's default for all. */
  public Optional<View> defaultView(Actor actor, String screen) {
    Optional<UUID> own =
        db.jdbi()
            .withHandle(
                h ->
                    h.createQuery(
                            "SELECT default_view_id FROM user_screen_prefs WHERE user_id = :u AND screen = :s")
                        .bind("u", actor.userId())
                        .bind("s", screen)
                        .mapTo(UUID.class)
                        .findOne());
    List<View> all = list(actor, screen);
    if (own.isPresent()) {
      return all.stream().filter(v -> v.id().equals(own.get())).findFirst();
    }
    return all.stream().filter(View::defaultForAll).findFirst();
  }

  public void setDefaultView(Actor actor, String screen, UUID viewId) {
    db.useTransaction(
        h ->
            h.createUpdate(
                    "INSERT INTO user_screen_prefs (user_id, screen, default_view_id) VALUES (:u, :s, :v)"
                        + " ON DUPLICATE KEY UPDATE default_view_id = :v")
                .bind("u", actor.userId())
                .bind("s", screen)
                .bind("v", viewId)
                .execute());
  }

  private Optional<String> pref(Actor actor, String screen, String col) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT "
                            + col
                            + " FROM user_screen_prefs WHERE user_id = :u AND screen = :s")
                    .bind("u", actor.userId())
                    .bind("s", screen)
                    .mapTo(String.class)
                    .findOne());
  }

  private void putPref(Actor actor, String screen, String col, String json) {
    // col is one of two fixed names above, never user input
    db.useTransaction(
        h ->
            h.createUpdate(
                    "INSERT INTO user_screen_prefs (user_id, screen, "
                        + col
                        + ") VALUES (:u, :s, :j)"
                        + " ON DUPLICATE KEY UPDATE "
                        + col
                        + " = :j")
                .bind("u", actor.userId())
                .bind("s", screen)
                .bind("j", json)
                .execute());
  }

  // ========================================================= import / export

  /** A view as a {@code *.homelabinv-view.json} file (5.7). */
  public String export(View v) {
    ObjectNode o = JSON.createObjectNode();
    o.put("format", "homelabinv-view");
    o.put("v", 1);
    o.put("name", v.name());
    o.put("screen", v.screen());
    o.set("spec", readTree(spec(v).json()));
    if (v.sort() != null) {
      o.put("sort", v.sort());
    }
    if (v.columns() != null) {
      o.set("columns", JSON.valueToTree(v.columns()));
    }
    return o.toPrettyString();
  }

  /** The result of reading a view file: the input to save plus what was dropped. */
  public record Imported(Input input, List<String> dropped) {}

  /** Reads a view file; conditions on unknown fields are dropped and listed (5.7). */
  public Imported read(String json) {
    JsonNode o = readTree(json);
    if (!"homelabinv-view".equals(o.path("format").asText())) {
      throw new ValidationException("view_file_invalid", "file", "Not a HomelabInv view file.");
    }
    FilterSpec spec = FilterSpec.parse(o.path("spec").toString());
    List<String> dropped = new ArrayList<>();
    FilterSpec kept =
        db.jdbi()
            .withHandle(
                h ->
                    new FilterSpec(
                        spec.v(),
                        spec.screen(),
                        keepKnown(
                            Screens.registry(h, o.path("screen").asText(spec.screen())),
                            spec.root(),
                            dropped)));
    List<String> cols = o.has("columns") ? stringList(o.get("columns").toString()) : null;
    return new Imported(
        new Input(
            null,
            0,
            o.path("screen").asText("items"),
            o.path("name").asText("Imported view"),
            kept,
            o.has("sort") ? o.get("sort").asText() : null,
            cols,
            null,
            false,
            false,
            false,
            null,
            false),
        dropped);
  }

  private static FilterNode.Group keepKnown(
      FieldRegistry reg, FilterNode.Group g, List<String> dropped) {
    List<FilterNode> out = new ArrayList<>();
    for (FilterNode n : g.items()) {
      switch (n) {
        case FilterNode.Group sub -> out.add(keepKnown(reg, sub, dropped));
        case FilterNode.Cond c -> {
          if (reg.byKey(c.field()).isPresent()) {
            out.add(c);
          } else {
            dropped.add(c.field());
          }
        }
      }
    }
    return g.with(out);
  }

  // =================================================================== helpers

  private static View view(ResultSet rs, Actor actor) throws SQLException {
    UUID owner = uuid(rs, "user_id");
    UUID creator = uuid(rs, "created_by");
    boolean builtin = rs.getBoolean("is_builtin");
    Kind kind = builtin ? Kind.BUILTIN : actor.userId().equals(owner) ? Kind.MINE : Kind.SHARED;
    int shortcut = rs.getInt("shortcut");
    Integer sc = rs.wasNull() ? null : shortcut;
    return new View(
        uuid(rs, "id"),
        rs.getString("screen"),
        rs.getString("name"),
        owner != null ? owner : creator,
        rs.getString("owner_name"),
        kind,
        rs.getString("query"),
        rs.getString("spec"),
        rs.getString("sort"),
        rs.getString("columns") == null ? null : stringList(rs.getString("columns")),
        rs.getString("group_by"),
        rs.getBoolean("warn_when_not_empty"),
        rs.getBoolean("notify"),
        rs.getString("colour"),
        rs.getBoolean("is_default_for_all"),
        rs.getBytes("pinned") != null,
        sc,
        rs.getInt("position"),
        rs.getInt("version"),
        rs.getBoolean("shared"));
  }

  private static UUID uuid(ResultSet rs, String col) throws SQLException {
    byte[] b = rs.getBytes(col);
    return b == null ? null : dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(b);
  }

  private static List<String> stringList(String json) {
    try {
      List<String> out = new ArrayList<>();
      JSON.readTree(json)
          .forEach(n -> out.add(n.isTextual() ? n.asText() : n.path("field").asText()));
      return out;
    } catch (JsonProcessingException e) {
      return List.of();
    }
  }

  private static JsonNode readTree(String json) {
    try {
      return JSON.readTree(json);
    } catch (JsonProcessingException e) {
      throw new ValidationException("json_invalid", "file", "Not valid JSON.");
    }
  }

  private static String json(Object o) {
    try {
      return JSON.writeValueAsString(o);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String blank(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }
}
