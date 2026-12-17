package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.BuiltinField;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldMode;
import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.CategoryDao;
import dev.homelabinv.core.repo.CategoryTypeDao;
import dev.homelabinv.core.repo.CustomFieldDao;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.util.AssetTags;
import dev.homelabinv.core.util.Json;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jdbi.v3.core.Handle;

/** Categories and their custom field definitions (SPEC 2.2, 2.3). Editing is admin only. */
public final class CategoryService {
  private static final Pattern KEY = Pattern.compile("^[a-z][a-z0-9_]{0,39}$");
  private static final Pattern COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");

  private final Database db;

  public CategoryService(Database db) {
    this.db = db;
  }

  public List<Category> list() {
    return db.jdbi().withExtension(CategoryDao.class, CategoryDao::list);
  }

  public Category get(UUID id) {
    return db.jdbi().withHandle(h -> get(h, id));
  }

  static Category get(Handle h, UUID id) {
    return h.attach(CategoryDao.class)
        .findById(id)
        .orElseThrow(() -> new NotFoundException("No category " + id));
  }

  /** By exact name (case-insensitive collation). */
  public Category byName(String name) {
    return db.jdbi().withHandle(h -> byName(h, name));
  }

  static Category byName(Handle h, String name) {
    return h.attach(CategoryDao.class)
        .findByName(name.trim())
        .orElseThrow(() -> new NotFoundException("No category '" + name + "'"));
  }

  /** The category and its ancestors' ids, self first. */
  static List<UUID> lineage(Handle h, UUID categoryId) {
    CategoryDao dao = h.attach(CategoryDao.class);
    List<UUID> out = new ArrayList<>();
    UUID cur = categoryId;
    while (cur != null && !out.contains(cur) && out.size() < 20) {
      out.add(cur);
      cur = dao.findById(cur).map(Category::parentId).orElse(null);
    }
    return out;
  }

  /** Category ids of this category and everything under it (for the cat: filter). */
  public static List<UUID> withDescendants(List<Category> all, UUID root) {
    List<UUID> out = new ArrayList<>();
    out.add(root);
    for (int i = 0; i < out.size(); i++) {
      UUID p = out.get(i);
      for (Category c : all) {
        if (p.equals(c.parentId()) && !out.contains(c.id())) {
          out.add(c.id());
        }
      }
    }
    return out;
  }

  /** Effective fields: inherited from parents (SPEC 2.2); a child's key overrides a parent's. */
  public List<CustomFieldDef> fields(UUID categoryId) {
    return db.jdbi().withHandle(h -> fields(h, categoryId));
  }

  public static List<CustomFieldDef> fields(Handle h, UUID categoryId) {
    CustomFieldDao dao = h.attach(CustomFieldDao.class);
    List<List<CustomFieldDef>> own = new ArrayList<>();
    for (UUID c : lineage(h, categoryId)) {
      own.add(dao.forCategory(c));
    }
    return CategoryForm.merge(own, null);
  }

  /** The item form this category asks for: built-in modes and custom fields (FIXES F-01). */
  public CategoryForm form(UUID categoryId) {
    return db.jdbi().withHandle(h -> form(h, categoryId));
  }

  public static CategoryForm form(Handle h, UUID categoryId) {
    CategoryDao cats = h.attach(CategoryDao.class);
    CustomFieldDao dao = h.attach(CustomFieldDao.class);
    List<Category> chain = new ArrayList<>();
    List<List<CustomFieldDef>> own = new ArrayList<>();
    for (UUID c : lineage(h, categoryId)) {
      chain.add(cats.findById(c).orElseThrow());
      own.add(dao.forCategory(c));
    }
    Set<BuiltinField> inherited = java.util.EnumSet.noneOf(BuiltinField.class);
    Map<BuiltinField, FieldMode> modes = CategoryForm.resolve(chain, inherited);
    Map<String, UUID> owner = new LinkedHashMap<>();
    List<CustomFieldDef> fields = CategoryForm.merge(own, owner);
    return new CategoryForm(chain.get(0), modes, inherited, fields, owner);
  }

  /** Every category's form, for the item form's instant rebuild (one round trip). */
  public Map<UUID, CategoryForm> forms() {
    return db.jdbi()
        .withHandle(
            h -> {
              Map<UUID, CategoryForm> out = new LinkedHashMap<>();
              for (Category c : h.attach(CategoryDao.class).list()) {
                out.put(c.id(), form(h, c.id()));
              }
              return out;
            });
  }

  public List<CustomFieldDef> allFields() {
    return db.jdbi().withExtension(CustomFieldDao.class, CustomFieldDao::all);
  }

  public Category create(Actor actor, Category c) {
    Permissions.require(actor, Action.EDIT_CATEGORIES); // SPEC-MENUS 9.5: editors create
    return db.tx(
        h -> {
          UUID id = Ids.newId();
          Category n = validate(h, withId(c, id));
          h.attach(CategoryDao.class).insert(n, Json.write(n.builtinFields()), actor.userId());
          HistoryRecorder.record(h, actor, "category", id, "create", describe(null, n));
          return get(h, id);
        });
  }

  public Category update(Actor actor, Category c) {
    Permissions.require(actor, Action.EDIT_CATEGORIES);
    return db.tx(h -> update(h, actor, c));
  }

  private Category update(org.jdbi.v3.core.Handle h, Actor actor, Category c) {
    Category old = get(h, c.id());
    if (!java.util.Objects.equals(old.parentId(), c.parentId())) {
      Permissions.require(actor, Action.MANAGE_CATEGORIES); // moving stays admin
    }
    Category n = validate(h, c);
    if (h.attach(CategoryDao.class).update(n, Json.write(n.builtinFields()), actor.userId()) == 0) {
      throw new StaleDataException("Category " + old.name() + " was changed by someone else.");
    }
    Map<String, Object> changes = describe(old, n);
    if (!changes.isEmpty()) {
      HistoryRecorder.record(h, actor, "category", c.id(), "update", changes);
    }
    return get(h, c.id());
  }

  /**
   * Sets the default DYMO ({@code dymo} true) or Zebra label template of every category, in one
   * transaction. {@code templateId} null = Automatic. Returns how many categories changed.
   */
  public int setDefaultTemplateForAll(Actor actor, boolean dymo, UUID templateId) {
    Permissions.require(actor, Action.EDIT_CATEGORIES);
    return db.tx(
        h -> {
          int changed = 0;
          for (Category c : h.attach(CategoryDao.class).list()) {
            UUID cur = dymo ? c.defaultTemplateDymoId() : c.defaultTemplateZebraId();
            if (java.util.Objects.equals(cur, templateId)) {
              continue;
            }
            update(
                h,
                actor,
                dymo
                    ? c.withDefaultTemplates(templateId, c.defaultTemplateZebraId())
                    : c.withDefaultTemplates(c.defaultTemplateDymoId(), templateId));
            changed++;
          }
          return changed;
        });
  }

  public void delete(Actor actor, UUID id, int version) {
    Permissions.require(actor, Action.MANAGE_CATEGORIES);
    db.useTransaction(
        h -> {
          CategoryDao dao = h.attach(CategoryDao.class);
          Category c = get(h, id);
          int items = dao.itemCount(id);
          int kids = dao.childCount(id);
          if (items > 0 || kids > 0) {
            throw new ValidationException(
                "category_not_empty",
                c.name() + " still has " + items + " item(s) and " + kids + " sub-categories.");
          }
          if (dao.softDelete(id, version, actor.userId()) == 0) {
            throw new StaleDataException("Category " + c.name() + " was changed by someone else.");
          }
          HistoryRecorder.record(h, actor, "category", id, "delete", Map.of());
        });
  }

  // ---------- SPEC-MENUS 9: hide, merge, restore defaults, field values ----------

  /** Hidden categories: left out of the New Item picker and filters, still shown on items. */
  public java.util.Set<UUID> hidden() {
    return db.jdbi()
        .withHandle(
            h ->
                new java.util.HashSet<>(
                    h.createQuery(
                            "SELECT id FROM categories WHERE hidden = TRUE AND deleted_at IS NULL")
                        .map(
                            (rs, c) ->
                                dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                                    rs.getBytes(1)))
                        .list()));
  }

  /** How many items of the category (and below) have a value for {@code key}. */
  public int valueCount(UUID categoryId, String key) {
    return db.jdbi()
        .withHandle(
            h -> {
              int n = 0;
              for (UUID c : subtree(h, categoryId)) {
                n +=
                    h.createQuery(
                            "SELECT COUNT(*) FROM items WHERE category_id = :c AND deleted_at IS NULL"
                                + " AND JSON_CONTAINS_PATH(custom, 'one', CONCAT('$.\"', :k, '\"'))")
                        .bind("c", c)
                        .bind("k", key)
                        .mapTo(Integer.class)
                        .one();
              }
              return n;
            });
  }

  /** Hides or shows a category (editor). */
  public void setHidden(Actor actor, UUID id, boolean hide) {
    Permissions.require(actor, Action.EDIT_CATEGORIES);
    db.useTransaction(
        h -> {
          Category c = get(h, id);
          int n =
              h.createUpdate(
                      "UPDATE categories SET hidden = :hd, updated_by = :by WHERE id = :id AND hidden <> :hd")
                  .bind("hd", hide)
                  .bind("by", actor.userId())
                  .bind("id", id)
                  .execute();
          if (n > 0) {
            HistoryRecorder.record(
                h, actor, "category", id, "update", HistoryRecorder.diff("hidden", !hide, hide));
          }
          if (c == null) {
            throw new NotFoundException("No category " + id);
          }
        });
  }

  /** This category and every sub-category below it. */
  static List<UUID> subtree(Handle h, UUID root) {
    List<UUID> out = new ArrayList<>();
    java.util.ArrayDeque<UUID> todo = new java.util.ArrayDeque<>(List.of(root));
    while (!todo.isEmpty()) {
      UUID c = todo.pop();
      out.add(c);
      todo.addAll(
          h.createQuery("SELECT id FROM categories WHERE parent_id = :p AND deleted_at IS NULL")
              .bind("p", c)
              .map(
                  (rs, x) ->
                      dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(rs.getBytes(1)))
              .list());
    }
    return out;
  }

  /** Moves {@code keys}' values on the category's items under {@code _removed} (with the date). */
  static int removeValues(Handle h, UUID categoryId, List<String> keys) {
    int n = 0;
    for (var row :
        h.createQuery(
                "SELECT id, CAST(custom AS CHAR) FROM items WHERE category_id = :c AND custom IS NOT NULL")
            .bind("c", categoryId)
            .map(
                (rs, x) ->
                    Map.entry(
                        dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                            rs.getBytes(1)),
                        rs.getString(2)))
            .list()) {
      Map<String, Object> custom = new java.util.LinkedHashMap<>(Json.readMap(row.getValue()));
      @SuppressWarnings("unchecked")
      Map<String, Object> removed =
          custom.get("_removed") instanceof Map<?, ?> m
              ? new java.util.LinkedHashMap<>((Map<String, Object>) m)
              : new java.util.LinkedHashMap<>();
      boolean changed = false;
      for (String k : keys) {
        if (custom.containsKey(k)) {
          removed.put(
              k,
              Map.of(
                  "value",
                  custom.remove(k),
                  "removed_at",
                  java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString()));
          changed = true;
        }
      }
      if (changed) {
        custom.put("_removed", removed);
        h.createUpdate(
                "UPDATE items SET custom = CAST(:j AS JSON), version = version + 1 WHERE id = :id")
            .bind("j", Json.write(custom))
            .bind("id", row.getKey())
            .execute();
        n++;
      }
    }
    return n;
  }

  /** Drops {@code _removed} values older than {@code days} (the purge job, SPEC-MENUS 9.3). */
  public static int purgeRemovedValues(Database db, int days) {
    java.time.LocalDate cut = java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(days);
    return db.jdbi()
        .inTransaction(
            h -> {
              int n = 0;
              for (var row :
                  h.createQuery(
                          "SELECT id, CAST(custom AS CHAR) FROM items WHERE JSON_CONTAINS_PATH(custom, 'one', '$._removed')")
                      .map(
                          (rs, x) ->
                              Map.entry(
                                  dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                                      rs.getBytes(1)),
                                  rs.getString(2)))
                      .list()) {
                Map<String, Object> custom =
                    new java.util.LinkedHashMap<>(Json.readMap(row.getValue()));
                if (!(custom.get("_removed") instanceof Map<?, ?> m)) {
                  continue;
                }
                Map<Object, Object> keep = new java.util.LinkedHashMap<>();
                m.forEach(
                    (k, v) -> {
                      if (v instanceof Map<?, ?> e
                          && e.get("removed_at") != null
                          && java.time.LocalDate.parse(e.get("removed_at").toString())
                              .isAfter(cut)) {
                        keep.put(k, v);
                      }
                    });
                if (keep.size() == m.size()) {
                  continue;
                }
                if (keep.isEmpty()) {
                  custom.remove("_removed");
                } else {
                  custom.put("_removed", keep);
                }
                h.createUpdate("UPDATE items SET custom = CAST(:j AS JSON) WHERE id = :id")
                    .bind("j", Json.write(custom))
                    .bind("id", row.getKey())
                    .execute();
                n++;
              }
              return n;
            });
  }

  /**
   * A field's type change (SPEC-MENUS 9.3): every existing value must convert cleanly; otherwise
   * refused, listing up to 10 items that would fail. Converted values are written back.
   */
  static void convertValues(Handle h, CustomFieldDef old, CustomFieldDef d) {
    List<String> failing = new ArrayList<>();
    Map<UUID, Map<String, Object>> updates = new java.util.LinkedHashMap<>();
    for (UUID cat : subtree(h, old.categoryId())) {
      for (var row :
          h.createQuery(
                  "SELECT id, asset_tag, CAST(custom AS CHAR) FROM items WHERE category_id = :c"
                      + " AND JSON_CONTAINS_PATH(custom, 'one', CONCAT('$.\"', :k, '\"'))")
              .bind("c", cat)
              .bind("k", old.key())
              .map(
                  (rs, x) ->
                      new Object[] {
                        dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                            rs.getBytes(1)),
                        rs.getString(2),
                        rs.getString(3)
                      })
              .list()) {
        Map<String, Object> custom = new java.util.LinkedHashMap<>(Json.readMap((String) row[2]));
        Object v = custom.get(old.key());
        if (v == null) {
          continue;
        }
        try {
          custom.put(
              old.key(),
              CustomFields.convert(
                  d,
                  v instanceof java.util.Collection<?> ? v : String.valueOf(v),
                  ref -> java.util.Optional.empty()));
          updates.put((UUID) row[0], custom);
        } catch (RuntimeException e) {
          failing.add((String) row[1]);
        }
      }
    }
    if (!failing.isEmpty()) {
      throw new ValidationException(
          "field_type_unconvertible",
          "type",
          failing.size()
              + " item(s) have values that are not a valid "
              + d.type().db()
              + ": "
              + String.join(", ", failing.stream().limit(10).toList())
              + (failing.size() > 10 ? " …" : ""));
    }
    updates.forEach(
        (id, custom) ->
            h.createUpdate(
                    "UPDATE items SET custom = CAST(:j AS JSON), version = version + 1 WHERE id = :id")
                .bind("j", Json.write(custom))
                .bind("id", id)
                .execute());
  }

  /**
   * Merges category {@code from} into {@code into} (admin): items move to {@code into}; values of
   * fields with the same key carry over, others go under {@code _removed}; sub-categories move
   * under {@code into}; then {@code from} is deleted. One history event per item.
   */
  public int merge(Actor actor, UUID from, UUID into) {
    Permissions.require(actor, Action.MANAGE_CATEGORIES);
    if (from.equals(into)) {
      throw new ValidationException(
          "merge_self", "category", "Pick another category to merge into.");
    }
    return db.tx(
        h -> {
          Category a = get(h, from);
          Category b = get(h, into);
          if (subtree(h, from).contains(into)) {
            throw new ValidationException(
                "merge_into_child", "category", b.name() + " is inside " + a.name() + ".");
          }
          java.util.Set<String> keep = new java.util.HashSet<>();
          for (CustomFieldDef d : fields(h, into)) {
            keep.add(d.key());
          }
          java.util.Set<String> drop = new java.util.HashSet<>();
          for (CustomFieldDef d : fields(h, from)) {
            if (!keep.contains(d.key())) {
              drop.add(d.key());
            }
          }
          removeValues(h, from, List.copyOf(drop));
          List<UUID> ids =
              h.createQuery("SELECT id FROM items WHERE category_id = :c AND deleted_at IS NULL")
                  .bind("c", from)
                  .map(
                      (rs, x) ->
                          dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(
                              rs.getBytes(1)))
                  .list();
          h.createUpdate(
                  "UPDATE items SET category_id = :b, version = version + 1, updated_by = :by WHERE category_id = :a")
              .bind("a", from)
              .bind("b", into)
              .bind("by", actor.userId())
              .execute();
          for (UUID id : ids) {
            HistoryRecorder.record(
                h,
                actor,
                "item",
                id,
                "update",
                HistoryRecorder.diff("category", a.name(), b.name()));
          }
          h.createUpdate(
                  "UPDATE categories SET parent_id = :b WHERE parent_id = :a AND deleted_at IS NULL")
              .bind("a", from)
              .bind("b", into)
              .execute();
          h.createUpdate("DELETE FROM custom_field_defs WHERE category_id = :a")
              .bind("a", from)
              .execute();
          h.createUpdate(
                  "UPDATE categories SET deleted_at = UTC_TIMESTAMP(6), name = CONCAT(name, ' (merged ', LEFT(HEX(id), 8), ')') WHERE id = :a")
              .bind("a", from)
              .execute();
          HistoryRecorder.record(
              h,
              actor,
              "category",
              from,
              "delete",
              HistoryRecorder.diff("merged_into", null, b.name()));
          return ids.size();
        });
  }

  /**
   * Restore default categories (admin): un-deletes and un-hides the seeded ones (created by the
   * migration, so without a creator). Never touches categories users made.
   */
  public int restoreDefaults(Actor actor) {
    Permissions.require(actor, Action.MANAGE_CATEGORIES);
    return db.tx(
        h -> {
          int n =
              h.createUpdate(
                      "UPDATE categories SET deleted_at = NULL, hidden = FALSE,"
                          + " name = SUBSTRING_INDEX(name, ' (merged ', 1)"
                          + " WHERE created_by IS NULL AND (deleted_at IS NOT NULL OR hidden = TRUE)")
                  .execute();
          return n;
        });
  }

  private static Category withId(Category c, UUID id) {
    return new Category(
        id,
        c.name(),
        c.parentId(),
        c.icon(),
        c.color(),
        c.tagPrefix(),
        c.consumable(),
        c.requiresSerial(),
        c.defaultTemplateDymoId(),
        c.defaultTemplateZebraId(),
        c.version(),
        c.builtinFields(),
        c.typesRequired(),
        c.typesMultiple());
  }

  private static Category validate(Handle h, Category c) {
    String name = c.name() == null ? "" : c.name().trim();
    if (name.isEmpty() || name.length() > 80) {
      throw new ValidationException("category_name_invalid", "name", "Name: 1–80 characters.");
    }
    CategoryDao dao = h.attach(CategoryDao.class);
    dao.findByName(name)
        .filter(o -> !o.id().equals(c.id()))
        .ifPresent(
            o -> {
              throw new ValidationException(
                  "category_name_taken", "name", "A category named " + name + " exists.");
            });
    if (c.parentId() != null) {
      if (c.parentId().equals(c.id()) || lineage(h, c.parentId()).contains(c.id())) {
        throw new ValidationException(
            "category_cycle", "parent", "A category can't sit under itself.");
      }
      get(h, c.parentId());
    }
    String prefix = blank(c.tagPrefix());
    if (prefix != null && !AssetTags.validPrefix(prefix.toUpperCase(java.util.Locale.ROOT))) {
      throw new ValidationException(
          "tag_prefix_invalid", "tag_prefix", "Tag prefix: 1–6 letters A–Z.");
    }
    String color = blank(c.color());
    if (color != null && !COLOR.matcher(color).matches()) {
      throw new ValidationException("color_invalid", "color", "Colour: #rrggbb.");
    }
    // FIXES F-01: built-in field choices. A required serial is also requires_serial, which older
    // clients read and write; an old-style call with only requires_serial set keeps working.
    Map<String, String> builtin = new java.util.TreeMap<>();
    c.builtinFields()
        .forEach(
            (k, v) -> {
              BuiltinField f = BuiltinField.byKey(k);
              FieldMode m = FieldMode.fromDb(v);
              if (f == null || m == null) {
                throw new ValidationException(
                    "builtin_field_invalid",
                    "builtin_fields",
                    "Unknown field choice " + k + "=" + v);
              }
              if (m == FieldMode.REQUIRED && !f.requirable()) {
                throw new ValidationException(
                    "builtin_field_not_requirable",
                    "builtin_fields",
                    f.label() + " can be shown or hidden, not required.");
              }
              builtin.put(k, m.db());
            });
    String serialKey = BuiltinField.SERIAL_NUMBER.key();
    if (!builtin.containsKey(serialKey) && c.requiresSerial()) {
      builtin.put(serialKey, FieldMode.REQUIRED.db());
    }
    boolean requiresSerial = FieldMode.REQUIRED.db().equals(builtin.get(serialKey));
    return new Category(
        c.id(),
        name,
        c.parentId(),
        blank(c.icon()),
        color,
        prefix == null ? null : prefix.toUpperCase(java.util.Locale.ROOT),
        c.consumable(),
        requiresSerial,
        c.defaultTemplateDymoId(),
        c.defaultTemplateZebraId(),
        c.version(),
        builtin,
        c.typesRequired(),
        c.typesMultiple());
  }

  private static Map<String, Object> describe(Category o, Category n) {
    return HistoryRecorder.diff(
        "name",
        o == null ? null : o.name(),
        n.name(),
        "parent_id",
        o == null ? null : str(o.parentId()),
        str(n.parentId()),
        "icon",
        o == null ? null : o.icon(),
        n.icon(),
        "color",
        o == null ? null : o.color(),
        n.color(),
        "tag_prefix",
        o == null ? null : o.tagPrefix(),
        n.tagPrefix(),
        "is_consumable",
        o == null ? null : o.consumable(),
        n.consumable(),
        "requires_serial",
        o == null ? null : o.requiresSerial(),
        n.requiresSerial(),
        "default_template_dymo_id",
        o == null ? null : str(o.defaultTemplateDymoId()),
        str(n.defaultTemplateDymoId()),
        "default_template_zebra_id",
        o == null ? null : str(o.defaultTemplateZebraId()),
        str(n.defaultTemplateZebraId()),
        "builtin_fields",
        o == null ? null : o.builtinFields(),
        n.builtinFields(),
        "types_required",
        o == null ? null : o.typesRequired(),
        n.typesRequired(),
        "types_multiple",
        o == null ? null : o.typesMultiple(),
        n.typesMultiple());
  }

  // ---------- custom field definitions ----------

  public CustomFieldDef addField(Actor actor, CustomFieldDef d) {
    Permissions.require(actor, Action.ADD_CUSTOM_FIELDS); // editors (FIXES B-04)
    return db.tx(
        h -> {
          validateField(h, d, true);
          UUID id = Ids.newId();
          h.attach(CustomFieldDao.class)
              .insert(
                  id,
                  d.categoryId(),
                  d.key(),
                  d.label().trim(),
                  d.type().db(),
                  blank(d.unit()),
                  optionsJson(d),
                  d.required(),
                  d.showOnLabel(),
                  d.showInList(),
                  d.sortOrder(),
                  defaultJson(d),
                  blank(d.groupName()),
                  blank(d.helpText()),
                  d.showOnCreate(),
                  d.typeId(),
                  actor.userId());
          HistoryRecorder.record(
              h,
              actor,
              "custom_field_def",
              id,
              "create",
              HistoryRecorder.diff("field_key", null, d.key(), "type", null, d.type().db()));
          return h.attach(CustomFieldDao.class).findById(id).orElseThrow();
        });
  }

  public CustomFieldDef updateField(Actor actor, CustomFieldDef d) {
    Permissions.require(actor, Action.EDIT_CATEGORIES);
    return db.tx(
        h -> {
          CustomFieldDao dao = h.attach(CustomFieldDao.class);
          CustomFieldDef old =
              dao.findById(d.id()).orElseThrow(() -> new NotFoundException("No field " + d.id()));
          if (old.type() != d.type()) {
            // SPEC-MENUS 9.3: admin, and only if every existing value converts cleanly
            Permissions.require(actor, Action.MANAGE_CUSTOM_FIELDS);
            convertValues(h, old, d);
          }
          validateField(h, d, false);
          int n =
              dao.update(
                  d.id(),
                  d.version(),
                  d.label().trim(),
                  d.type().db(),
                  blank(d.unit()),
                  optionsJson(d),
                  d.required(),
                  d.showOnLabel(),
                  d.showInList(),
                  d.sortOrder(),
                  defaultJson(d),
                  blank(d.groupName()),
                  blank(d.helpText()),
                  d.showOnCreate(),
                  d.typeId(),
                  actor.userId());
          if (n == 0) {
            throw new StaleDataException("Field " + old.key() + " was changed by someone else.");
          }
          HistoryRecorder.record(
              h,
              actor,
              "custom_field_def",
              d.id(),
              "update",
              HistoryRecorder.diff(
                  "label",
                  old.label(),
                  d.label().trim(),
                  "type",
                  old.type().db(),
                  d.type().db(),
                  "unit",
                  old.unit(),
                  blank(d.unit()),
                  "options",
                  old.options(),
                  d.options(),
                  "required",
                  old.required(),
                  d.required(),
                  "show_on_label",
                  old.showOnLabel(),
                  d.showOnLabel(),
                  "show_in_list",
                  old.showInList(),
                  d.showInList(),
                  "sort_order",
                  old.sortOrder(),
                  d.sortOrder(),
                  "default_value",
                  old.defaultValue(),
                  d.defaultValue(),
                  "group_name",
                  old.groupName(),
                  blank(d.groupName()),
                  "help_text",
                  old.helpText(),
                  blank(d.helpText()),
                  "show_on_create",
                  old.showOnCreate(),
                  d.showOnCreate()));
          return dao.findById(d.id()).orElseThrow();
        });
  }

  public void deleteField(Actor actor, UUID id) {
    Permissions.require(actor, Action.MANAGE_CUSTOM_FIELDS);
    db.useTransaction(
        h -> {
          CustomFieldDao dao = h.attach(CustomFieldDao.class);
          CustomFieldDef old =
              dao.findById(id).orElseThrow(() -> new NotFoundException("No field " + id));
          // SPEC-MENUS 9.3: values stay under _removed.<key> for 30 days (the purge job drops them)
          for (UUID cat : subtree(h, old.categoryId())) {
            removeValues(h, cat, List.of(old.key()));
          }
          dao.delete(id);
          HistoryRecorder.record(
              h,
              actor,
              "custom_field_def",
              id,
              "delete",
              HistoryRecorder.diff("field_key", old.key(), null));
        });
  }

  /**
   * New order and groups after a drag in the category editor (FIXES F-01): {@code ids} in their new
   * order, each with its group (null: no group). Only this category's own fields move.
   */
  public void placeFields(Actor actor, UUID categoryId, List<UUID> ids, List<String> groups) {
    Permissions.require(actor, Action.MANAGE_CUSTOM_FIELDS);
    db.useTransaction(
        h -> {
          CustomFieldDao dao = h.attach(CustomFieldDao.class);
          for (int i = 0; i < ids.size(); i++) {
            CustomFieldDef d =
                dao.findById(ids.get(i)).orElseThrow(() -> new NotFoundException("No field"));
            if (!d.categoryId().equals(categoryId)) {
              continue; // an inherited field keeps its parent's place
            }
            dao.place(d.id(), (i + 1) * 10, blank(groups.get(i)), actor.userId());
          }
          HistoryRecorder.record(
              h, actor, "category", categoryId, "reorder_fields", Map.of("count", ids.size()));
        });
  }

  /**
   * Reset to parent (FIXES F-01): removes this category's own definition of {@code key}, so the
   * parent's applies again. Refused when no parent defines the key.
   */
  public void resetField(Actor actor, UUID categoryId, String key) {
    Permissions.require(actor, Action.MANAGE_CUSTOM_FIELDS);
    db.useTransaction(
        h -> {
          Category c = get(h, categoryId);
          CustomFieldDao dao = h.attach(CustomFieldDao.class);
          CustomFieldDef own =
              dao.forCategory(categoryId).stream()
                  .filter(d -> d.key().equals(key))
                  .findFirst()
                  .orElseThrow(() -> new NotFoundException(c.name() + " has no own field " + key));
          boolean parentHas =
              c.parentId() != null
                  && fields(h, c.parentId()).stream().anyMatch(d -> d.key().equals(key));
          if (!parentHas) {
            throw new ValidationException(
                "field_not_inherited", "field_key", key + " is not inherited from a parent.");
          }
          dao.delete(own.id());
          HistoryRecorder.record(
              h,
              actor,
              "custom_field_def",
              own.id(),
              "delete",
              HistoryRecorder.diff("field_key", key, null));
        });
  }

  /**
   * Copy fields from… (SPEC M9.2, FIXES F-01): copies {@code from}'s effective custom fields (with
   * defaults, groups and help) and its built-in field choices into {@code to}. Keys {@code to}
   * already has are left alone. Returns how many fields were added.
   */
  public int copyFields(Actor actor, UUID from, UUID to) {
    Permissions.require(actor, Action.ADD_CUSTOM_FIELDS); // adding fields: editors (SPEC-MENUS 9.2)
    List<CustomFieldDef> src = fields(from);
    Set<String> have = new HashSet<>();
    fields(to).forEach(d -> have.add(d.key()));
    int added = 0;
    for (CustomFieldDef d : src) {
      if (have.add(d.key())) {
        addField(actor, d.forCategory(to));
        added++;
      }
    }
    Category source = get(from);
    Category target = get(to);
    Map<String, String> merged = new java.util.TreeMap<>(target.builtinFields());
    for (BuiltinField f : BuiltinField.values()) {
      FieldMode m = source.ownMode(f);
      if (m != null && !merged.containsKey(f.key())) {
        merged.put(f.key(), m.db());
      }
    }
    if (!merged.equals(target.builtinFields())) {
      update(actor, target.withBuiltinFields(merged));
    }
    return added;
  }

  private static String defaultJson(CustomFieldDef d) {
    Object v = d.defaultValue();
    if (v == null || (v instanceof String s && s.isBlank())) {
      return null;
    }
    return Json.write(v instanceof String s ? s.trim() : v);
  }

  private static void validateField(Handle h, CustomFieldDef d, boolean isNew) {
    if (isNew && (d.key() == null || !KEY.matcher(d.key()).matches())) {
      throw new ValidationException(
          "field_key_invalid", "field_key", "Key: snake_case, starts with a letter, max 40.");
    }
    if (d.label() == null || d.label().isBlank() || d.label().trim().length() > 80) {
      throw new ValidationException("field_label_invalid", "label", "Label: 1–80 characters.");
    }
    if (d.typeId() != null) {
      boolean ok =
          h.attach(CategoryTypeDao.class).forCategory(d.categoryId()).stream()
              .anyMatch(t -> t.id().equals(d.typeId()));
      if (!ok) {
        throw new ValidationException(
            "field_type_unknown", "type_id", "That type doesn't belong to this category.");
      }
    }
    if (d.groupName() != null && d.groupName().trim().length() > 40) {
      throw new ValidationException("field_group_invalid", "group_name", "Group: max 40.");
    }
    if (d.helpText() != null && d.helpText().trim().length() > 200) {
      throw new ValidationException("field_help_invalid", "help_text", "Help text: max 200.");
    }
    if (d.defaultValue() instanceof String s
        && (d.type() == FieldType.SELECT)
        && !s.isBlank()
        && d.options() != null
        && d.options().stream().noneMatch(o -> o.equalsIgnoreCase(s.trim()))) {
      throw new ValidationException(
          "field_default_invalid", "default_value", "The default must be one of the options.");
    }
    if (d.type() == null) {
      throw new ValidationException("field_type_required", "type", "Pick a type.");
    }
    boolean select = d.type() == FieldType.SELECT || d.type() == FieldType.MULTI_SELECT;
    if (select && (d.options() == null || d.options().isEmpty())) {
      throw new ValidationException(
          "field_options_required", "options", "Select fields need at least one option.");
    }
    if (d.options() != null) {
      Set<String> seen = new HashSet<>();
      for (String o : d.options()) {
        if (o == null || o.isBlank() || !seen.add(o.toLowerCase(java.util.Locale.ROOT))) {
          throw new ValidationException(
              "field_options_invalid", "options", "Options must be unique and not empty.");
        }
      }
    }
    if (isNew) {
      get(h, d.categoryId());
      boolean taken =
          h.attach(CustomFieldDao.class).forCategory(d.categoryId()).stream()
              .anyMatch(o -> o.key().equals(d.key()));
      if (taken) {
        throw new ValidationException(
            "field_key_taken", "field_key", "This category already has a field " + d.key());
      }
    }
  }

  private static String optionsJson(CustomFieldDef d) {
    boolean select = d.type() == FieldType.SELECT || d.type() == FieldType.MULTI_SELECT;
    return select ? Json.write(d.options()) : null;
  }

  private static String blank(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }

  private static String str(UUID u) {
    return u == null ? null : u.toString();
  }

  // ---------- types (FIXES F-02) ----------

  public List<dev.homelabinv.core.domain.CategoryType> types(UUID categoryId) {
    return db.jdbi().withExtension(CategoryTypeDao.class, d -> d.forCategory(categoryId));
  }

  /** Every category's types, for the item form. */
  public Map<UUID, List<dev.homelabinv.core.domain.CategoryType>> allTypes() {
    return db.jdbi()
        .withHandle(
            h -> {
              Map<UUID, List<dev.homelabinv.core.domain.CategoryType>> out = new LinkedHashMap<>();
              for (Category c : h.attach(CategoryDao.class).list()) {
                out.put(c.id(), h.attach(CategoryTypeDao.class).forCategory(c.id()));
              }
              return out;
            });
  }

  /** Adds a type (editors may, like a custom field: FIXES F-02 "type a new name"). */
  public dev.homelabinv.core.domain.CategoryType addType(
      Actor actor, UUID categoryId, String name) {
    Permissions.require(actor, Action.ADD_CUSTOM_FIELDS);
    return db.tx(h -> addType(h, actor, categoryId, name));
  }

  static dev.homelabinv.core.domain.CategoryType addType(
      Handle h, Actor actor, UUID categoryId, String name) {
    Category c = get(h, categoryId);
    String n = typeName(name);
    CategoryTypeDao dao = h.attach(CategoryTypeDao.class);
    List<dev.homelabinv.core.domain.CategoryType> have = dao.forCategory(categoryId);
    for (var t : have) {
      if (t.name().equalsIgnoreCase(n)) {
        return t;
      }
    }
    UUID id = Ids.newId();
    dao.insert(id, categoryId, n, (have.size() + 1) * 10);
    HistoryRecorder.record(
        h, actor, "category", categoryId, "add_type", Map.of("type", n, "category", c.name()));
    return dao.findById(id).orElseThrow();
  }

  public void renameType(Actor actor, UUID typeId, String name) {
    Permissions.require(actor, Action.MANAGE_CATEGORIES);
    db.useTransaction(
        h -> {
          CategoryTypeDao dao = h.attach(CategoryTypeDao.class);
          var t = dao.findById(typeId).orElseThrow(() -> new NotFoundException("No type"));
          String n = typeName(name);
          if (dao.forCategory(t.categoryId()).stream()
              .anyMatch(o -> !o.id().equals(typeId) && o.name().equalsIgnoreCase(n))) {
            throw new ValidationException("type_name_taken", "name", "There is a type " + n + ".");
          }
          dao.rename(typeId, n);
          HistoryRecorder.record(
              h,
              actor,
              "category",
              t.categoryId(),
              "rename_type",
              HistoryRecorder.diff("type", t.name(), n));
        });
  }

  /** Deletes an unused type; one that items use is refused with the count (use merge). */
  public void deleteType(Actor actor, UUID typeId) {
    Permissions.require(actor, Action.MANAGE_CATEGORIES);
    db.useTransaction(
        h -> {
          CategoryTypeDao dao = h.attach(CategoryTypeDao.class);
          var t = dao.findById(typeId).orElseThrow(() -> new NotFoundException("No type"));
          int n = dao.itemCount(typeId);
          if (n > 0) {
            throw new ValidationException(
                "type_in_use",
                "type",
                t.name() + " is used by " + n + " item(s). Merge it into another type instead.");
          }
          dao.delete(typeId);
          HistoryRecorder.record(
              h, actor, "category", t.categoryId(), "delete_type", Map.of("type", t.name()));
        });
  }

  /** Merge into…: moves every item of {@code from} to {@code to}, then deletes {@code from}. */
  public int mergeType(Actor actor, UUID from, UUID to) {
    Permissions.require(actor, Action.MANAGE_CATEGORIES);
    return db.tx(
        h -> {
          CategoryTypeDao dao = h.attach(CategoryTypeDao.class);
          var a = dao.findById(from).orElseThrow(() -> new NotFoundException("No type"));
          var b = dao.findById(to).orElseThrow(() -> new NotFoundException("No type"));
          if (!a.categoryId().equals(b.categoryId()) || a.id().equals(b.id())) {
            throw new ValidationException(
                "type_merge_invalid", "type", "Merge into another type of the same category.");
          }
          int moved = dao.moveItems(from, to);
          dao.dropItems(from);
          h.createUpdate("UPDATE custom_field_defs SET type_id = :to WHERE type_id = :from")
              .bind("to", to)
              .bind("from", from)
              .execute();
          dao.delete(from);
          HistoryRecorder.record(
              h,
              actor,
              "category",
              a.categoryId(),
              "merge_type",
              Map.of("from", a.name(), "into", b.name(), "items", moved));
          return moved;
        });
  }

  private static String typeName(String name) {
    String n = name == null ? "" : name.trim();
    if (n.isEmpty() || n.length() > 60) {
      throw new ValidationException("type_name_invalid", "name", "Type: 1–60 characters.");
    }
    return n;
  }
}
