package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Manufacturer;
import dev.homelabinv.core.domain.RackFace;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.repo.LocationDao;
import dev.homelabinv.core.repo.ManufacturerDao;
import dev.homelabinv.core.repo.SequenceDao;
import dev.homelabinv.core.repo.TagDao;
import dev.homelabinv.core.repo.TagHistoryDao;
import dev.homelabinv.core.util.AssetTags;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jdbi.v3.core.Handle;

/**
 * Items: create, edit, move, parent/child, tags, delete (SPEC 2.1, 4.4, rules 2–4, 6–8). Status
 * changes live in StatusService, stock in StockService.
 */
public final class ItemService {
  public static final int MAX_ITEM_DEPTH = 5;
  private static final Pattern TAG_NAME = Pattern.compile("^[a-z0-9][a-z0-9:_-]{0,39}$");

  /** Statuses an item may be created in (the rest are reached through the status machine). */
  public static final Set<Status> INITIAL_STATUSES =
      EnumSet.of(
          Status.ORDERED,
          Status.RECEIVED,
          Status.TESTING,
          Status.IN_STOCK,
          Status.SPARE,
          Status.DEPLOYED,
          Status.RETIRED);

  /** Where to put an item in a rack. */
  public record RackPos(int uStart, int uHeight, RackFace face) {}

  private final Database db;

  public ItemService(Database db) {
    this.db = db;
  }

  public Database db() {
    return db;
  }

  // ---------- reads ----------

  public Item get(UUID id) {
    return db.jdbi().withHandle(h -> get(h, id));
  }

  static Item get(Handle h, UUID id) {
    return new ItemDao(h).findById(id).orElseThrow(() -> new NotFoundException("No item " + id));
  }

  /**
   * Resolves what a user typed or scanned: asset tag (padded), serial number or MAC (SPEC 11.1,
   * 7.1).
   */
  public Item resolve(String input) {
    return db.jdbi().withHandle(h -> resolve(h, input));
  }

  static Item resolve(Handle h, String input) {
    return find(h, input)
        .orElseThrow(() -> new NotFoundException("No item matches '" + input.trim() + "'"));
  }

  static Optional<Item> find(Handle h, String input) {
    if (input == null || input.isBlank()) {
      return Optional.empty();
    }
    String t = input.trim();
    ItemDao dao = new ItemDao(h);
    int digits = tagDigits(h);
    Optional<String> tag = AssetTags.normalise(t, digits);
    if (tag.isPresent()) {
      Optional<Item> byTag = dao.findByTag(tag.get());
      if (byTag.isPresent()) {
        return byTag;
      }
    }
    UUID id = ItemFields.uuidOrNull(t);
    if (id != null) {
      Optional<Item> byId = dao.findById(id);
      if (byId.isPresent()) {
        return byId;
      }
    }
    List<Item> bySerial = dao.findBySerial(t);
    List<Item> activeSerial = bySerial.stream().filter(i -> !i.archived()).toList();
    if (activeSerial.size() == 1 || (activeSerial.isEmpty() && bySerial.size() == 1)) {
      return Optional.of(activeSerial.isEmpty() ? bySerial.get(0) : activeSerial.get(0));
    }
    if (activeSerial.size() > 1) {
      throw new ConflictException(
          "Serial "
              + t
              + " is on several items: "
              + String.join(", ", activeSerial.stream().map(Item::assetTag).toList())
              + ". Use the asset tag.");
    }
    Optional<String> mac = dev.homelabinv.core.util.Macs.normalise(t);
    if (mac.isPresent()) {
      List<Item> byMac = dao.findByMac(mac.get());
      if (!byMac.isEmpty()) {
        return Optional.of(byMac.get(0));
      }
    }
    return Optional.empty();
  }

  public List<Item> children(UUID id) {
    return db.jdbi().withHandle(h -> new ItemDao(h).children(id));
  }

  public List<String> tags(UUID id) {
    return db.jdbi().withExtension(TagDao.class, d -> d.namesFor(id));
  }

  /** Other active items with the same serial (warn, don't block: SPEC 2.1). */
  public List<Item> duplicateSerials(String serial, UUID exceptId) {
    if (serial == null || serial.isBlank()) {
      return List.of();
    }
    return db.jdbi().withHandle(h -> new ItemDao(h).activeWithSerial(serial.trim(), exceptId));
  }

  /** Parent chain, direct parent first. */
  public List<Item> ancestors(UUID id) {
    return db.jdbi()
        .withHandle(
            h -> {
              ItemDao dao = new ItemDao(h);
              List<Item> out = new ArrayList<>();
              for (UUID a : dao.ancestorIds(id)) {
                dao.findAnyById(a).ifPresent(out::add);
              }
              return out;
            });
  }

  public List<Item> deleted() {
    return db.jdbi().withHandle(h -> new ItemDao(h).deleted());
  }

  public static int tagDigits(Handle h) {
    return SettingsService.get(h, "tag.digits").map(n -> n.asInt(6)).orElse(6);
  }

  // ---------- create ----------

  /**
   * Creates {@code count} items from one set of fields (SPEC 11.2 {@code --count}: consecutive
   * tags, names get " #1"…" #n"). {@code fields} use column names (or aliases); references
   * (category, manufacturer, location, parent) may be UUIDs or names / codes / asset tags. Optional
   * keys: status, quantity, is_consumable, asset_tag, rack_u_start, rack_u_height.
   */
  public List<Item> create(
      Actor actor,
      Map<String, ?> fields,
      Map<String, ?> custom,
      Collection<String> tags,
      int count) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    if (count < 1 || count > 500) {
      throw new ValidationException("count_invalid", "count", "Count: 1–500.");
    }
    Map<String, Object> f = ItemFields.normaliseAll(fields);
    return db.tx(
        h -> {
          UUID req = Ids.newId();
          List<Item> out = new ArrayList<>();
          for (int n = 1; n <= count; n++) {
            Map<String, Object> one = new LinkedHashMap<>(f);
            if (count > 1) {
              one.put("name", f.get("name") + " #" + n);
              if (n > 1) {
                one.remove("asset_tag");
                one.remove("serial_number");
              }
            }
            out.add(createOne(h, actor, req, one, custom, tags));
          }
          return out;
        });
  }

  /** Creates one item inside an open transaction (purchases "Create N items"). */
  public Item createIn(Handle h, Actor actor, Map<String, ?> fields) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return createOne(h, actor, Ids.newId(), ItemFields.normaliseAll(fields), Map.of(), List.of());
  }

  /** Creates one item with custom fields and tags inside an open transaction (CSV import). */
  public Item createIn(
      Handle h,
      Actor actor,
      Map<String, ?> fields,
      Map<String, ?> custom,
      Collection<String> tags) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return createOne(h, actor, Ids.newId(), ItemFields.normaliseAll(fields), custom, tags);
  }

  /** Convenience for a single item. */
  public Item create(
      Actor actor, Map<String, ?> fields, Map<String, ?> custom, Collection<String> tags) {
    return create(actor, fields, custom, tags, 1).get(0);
  }

  private Item createOne(
      Handle h,
      Actor actor,
      UUID req,
      Map<String, Object> f,
      Map<String, ?> custom,
      Collection<String> tags) {
    ItemDao dao = new ItemDao(h);
    Map<String, Object> cols = new LinkedHashMap<>();
    if (f.get("name") == null) {
      throw new ValidationException("name_required", "name", "Name is required.");
    }
    Object catRef = f.get("category_id");
    if (catRef == null) {
      throw new ValidationException("category_required", "category_id", "Pick a category.");
    }
    Category cat = category(h, catRef);
    cols.put("category_id", cat.id());
    for (String c :
        List.of(
            "name",
            "model",
            "part_number",
            "serial_number",
            "item_condition",
            "unit",
            "min_quantity",
            "hostname",
            "primary_ip",
            "os",
            "firmware",
            "power_draw_w",
            "description",
            "external_url",
            "slot",
            "rack_face")) {
      if (f.containsKey(c) && f.get(c) != null) {
        cols.put(c, f.get(c));
      }
    }
    if (f.get("manufacturer_id") != null) {
      cols.put("manufacturer_id", manufacturer(h, actor, f.get("manufacturer_id")).id());
    }
    // FIXES F-03: a condition from the table, or the default one
    cols.put(
        "item_condition", ConditionService.resolve(h, f.get("item_condition"), "item_condition"));
    boolean consumable =
        f.get("is_consumable") == null ? cat.consumable() : (Boolean) f.get("is_consumable");
    cols.put("is_consumable", consumable);
    BigDecimal qty = (BigDecimal) f.get("quantity");
    if (!consumable) {
      if (qty != null && qty.compareTo(BigDecimal.ONE) != 0) {
        throw new ValidationException(
            "quantity_not_consumable", "quantity", "Tracked assets have quantity 1.");
      }
      qty = BigDecimal.ONE;
    } else if (qty == null) {
      qty = BigDecimal.ZERO;
    }
    cols.put("quantity", qty);
    Status status = (Status) f.get("status");
    if (status == null) {
      status = Status.IN_STOCK;
    }
    if (!INITIAL_STATUSES.contains(status)) {
      throw new ValidationException(
          "status_initial_invalid",
          "status",
          "New items start as one of: "
              + String.join(", ", INITIAL_STATUSES.stream().map(Status::db).toList()));
    }
    if (consumable && status != Status.IN_STOCK) {
      throw new ValidationException(
          "status_consumable", "status", "Consumables use in_stock, retired or disposed only.");
    }
    cols.put("status", status);
    // FIXES F-01: built-in fields the category marks Required (serial number included)
    requireBuiltins(CategoryService.form(h, cat.id()), cols::get, null);
    // place: parent item or location
    UUID parentId = null;
    UUID locationId = null;
    if (f.get("parent_id") != null) {
      Item parent = itemRef(h, f.get("parent_id"));
      parentId = parent.id();
      int parentDepth = dao.ancestorIds(parent.id()).size() + 1;
      if (parentDepth + 1 > MAX_ITEM_DEPTH) {
        throw new ValidationException(
            "item_too_deep", "parent_id", "Items nest at most " + MAX_ITEM_DEPTH + " levels.");
      }
      locationId = parent.locationId();
      cols.put("parent_id", parentId);
    } else if (f.get("location_id") != null) {
      locationId = location(h, f.get("location_id")).id();
    } else {
      throw new ValidationException(
          "location_required", "location_id", "Pick a location or a parent item.");
    }
    cols.put("location_id", locationId);
    UUID id = Ids.newId();
    Integer uStart = (Integer) f.get("rack_u_start");
    Integer uHeight = (Integer) f.get("rack_u_height");
    if (uStart != null || uHeight != null) {
      if (parentId != null) {
        throw new ValidationException(
            "rack_child", "rack_u_start", "Items inside another item aren't racked themselves.");
      }
      Map<String, Object> customNow = Map.of();
      int height = uHeight != null ? uHeight : defaultHeight(customNow, custom);
      if (uStart == null) {
        throw new ValidationException("rack_u_required", "rack_u_start", "Give the lowest U.");
      }
      RackFace face = f.get("rack_face") == null ? RackFace.FRONT : (RackFace) f.get("rack_face");
      checkRack(h, locationId, id, new RackPos(uStart, height, face));
      cols.put("rack_u_start", uStart);
      cols.put("rack_u_height", height);
      cols.put("rack_face", face);
    }
    if (status == Status.DEPLOYED
        && cols.get("hostname") == null
        && parentId == null
        && cols.get("rack_u_start") == null) {
      throw new ValidationException(
          "status_fields_missing",
          "status",
          "Deployed needs a hostname, a parent item or a rack position.");
    }
    List<CustomFieldDef> defs = CategoryService.fields(h, cat.id());
    Map<String, Object> customVals =
        CustomFields.apply(defs, Map.of(), custom, true, ref -> find(h, ref).map(Item::id));
    cols.put("custom", customVals);
    // asset tag: claimed or next from the sequence (rule 6)
    String tag;
    if (f.get("asset_tag") != null) {
      tag =
          AssetTags.normalise((String) f.get("asset_tag"), tagDigits(h))
              .orElseThrow(
                  () ->
                      new ValidationException(
                          "asset_tag_invalid", "asset_tag", "Asset tag looks like HL-000123."));
      if (dao.findByTag(tag).isPresent()
          || h.createQuery("SELECT COUNT(*) FROM items WHERE asset_tag = :t")
                  .bind("t", tag)
                  .mapTo(Integer.class)
                  .one()
              > 0) {
        throw new ConflictException("Asset tag " + tag + " is already used.");
      }
      var pooled = h.attach(dev.homelabinv.core.repo.TagPoolDao.class).lock(tag);
      if (pooled.isPresent() && pooled.get().voided()) {
        throw new ValidationException(
            "asset_tag_voided", "asset_tag", "Tag " + tag + " was voided and can't be used.");
      }
      // PENDING-LABELS 5.1, 7.1: a label never recorded as printed is filled only on purpose
      if (pooled.isPresent()
          && pooled.get().claimedItemId() == null
          && pooled.get().printedAt() == null
          && !LabelPoolService.filling()
          && !REASSIGNING.get()) {
        throw new ValidationException(
            "label_not_printed",
            "asset_tag",
            tag + " isn't recorded as printed. Fill it from Pending Labels, or mark it printed.");
      }
      // LABEL-REASSIGN 3.1: a retired code comes back only through Reassign Label (admin reuse)
      if (!REASSIGNING.get() && pooled.isEmpty() && TagHistoryDao.hasHistory(h, tag)) {
        throw new ValidationException(
            "asset_tag_retired",
            "asset_tag",
            "Tag " + tag + " was retired. An admin can reuse it with Reassign Label.");
      }
    } else {
      tag = nextTag(h, prefix(h, cat));
    }
    cols.put("asset_tag", tag);
    @SuppressWarnings("unchecked")
    List<String> typeNames = (List<String>) f.get("types");
    List<UUID> typeIds = typeIds(h, actor, cat, typeNames == null ? List.of() : typeNames);
    dao.insert(id, cols, actor.userId());
    for (UUID t : typeIds) {
      h.attach(dev.homelabinv.core.repo.CategoryTypeDao.class).link(id, t);
    }
    if (!typeIds.isEmpty()) {
      cols.put("types", typeNames);
    }
    int claimed =
        h.attach(dev.homelabinv.core.repo.TagPoolDao.class).claim(tag, id); // pre-printed (6.6)
    TagHistoryDao.openIfMissing(
        h, tag, id, (String) cols.get("name"), claimed > 0 ? "claimed" : "created", null);
    if (claimed > 0 && !LabelPoolService.filling()) {
      // a pending label typed into Add Item, a CSV import or Claim Tag: the same as a fill (7.1)
      LabelPoolService.afterClaim(h, actor, tag, id, REASSIGNING.get() ? "reassign" : "claimed");
    }
    Set<String> tagNames = tags == null ? Set.of() : normaliseTags(tags);
    for (String t : tagNames) {
      h.attach(TagDao.class).link(id, tagId(h, actor, t));
    }
    Map<String, Object> changes = new LinkedHashMap<>();
    cols.forEach(
        (k, v) -> {
          if (v != null && !(v instanceof Map<?, ?> m && m.isEmpty())) {
            changes.put(k, Arrays.asList(null, display(h, k, v)));
          }
        });
    if (!tagNames.isEmpty()) {
      changes.put("tags", Arrays.asList(null, List.copyOf(tagNames)));
    }
    HistoryRecorder.record(h, actor, req, "item", id, "create", changes);
    return get(h, id);
  }

  /** Set while {@link TagService} creates the new owner of a code (it writes the history). */
  static final ThreadLocal<Boolean> REASSIGNING = ThreadLocal.withInitial(() -> false);

  static String prefix(Handle h, Category cat) {
    if (cat.tagPrefix() != null) {
      return cat.tagPrefix();
    }
    return SettingsService.getString(
        h, "tag.prefix", dev.homelabinv.core.setup.SetupService.DEFAULT_PREFIX);
  }

  /** SPEC 3 rule 6: one shared sequence, skipping numbers already used in items or the tag pool. */
  public static String nextTag(Handle h, String prefix) {
    SequenceDao seq = h.attach(SequenceDao.class);
    ItemDao dao = new ItemDao(h);
    int digits = tagDigits(h);
    long n = seq.lockNext("asset_tag");
    String tag;
    while (true) {
      boolean used =
          h.createQuery(
                      "SELECT (SELECT COUNT(*) FROM items WHERE asset_tag LIKE CONCAT('%-', :num))"
                          + " + (SELECT COUNT(*) FROM tag_pool WHERE asset_tag LIKE CONCAT('%-', :num))"
                          // LABEL-REASSIGN 7.1: a code that ever had an owner is never handed out
                          + " + (SELECT COUNT(*) FROM asset_tag_history"
                          + " WHERE asset_tag LIKE CONCAT('%-', :num))")
                  .bind("num", String.format(Locale.ROOT, "%0" + digits + "d", n))
                  .mapTo(Integer.class)
                  .one()
              > 0;
      if (!used) {
        tag = AssetTags.format(prefix, n, digits);
        break;
      }
      n++;
    }
    seq.set("asset_tag", n + 1);
    if (dao.tagUsed(tag)) {
      throw new IllegalStateException("asset tag collision: " + tag);
    }
    return tag;
  }

  private static int defaultHeight(Map<String, Object> current, Map<String, ?> custom) {
    Object v =
        custom != null && custom.get("rack_units") != null
            ? custom.get("rack_units")
            : current.get("rack_units");
    if (v == null) {
      return 1;
    }
    try {
      int u = Integer.parseInt(v.toString().trim());
      return u >= 1 && u <= 60 ? u : 1;
    } catch (NumberFormatException e) {
      return 1;
    }
  }

  // ---------- update ----------

  /** Edits plain fields and custom values (SPEC 11.2 {@code inv edit}). */
  public Item update(
      Actor actor, UUID id, int version, Map<String, ?> fields, Map<String, ?> customChanges) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    Map<String, Object> f = ItemFields.normaliseAll(fields == null ? Map.of() : fields);
    for (String k : f.keySet()) {
      if (!ItemFields.EDITABLE.contains(k)) {
        throw new ValidationException(
            "field_not_editable",
            k,
            switch (k) {
              case "status" -> "Use the status change (inv status) for status.";
              case "location_id", "parent_id" -> "Use move (inv mv / inv into) to move items.";
              case "quantity" -> "Use a stock movement (inv stock) to change quantity.";
              default -> "'" + k + "' can't be edited here.";
            });
      }
    }
    return db.tx(
        h -> {
          ItemDao dao = new ItemDao(h);
          Item old = dao.lock(id).orElseThrow(() -> new NotFoundException("No item " + id));
          if (old.version() != version) {
            throw new StaleDataException(old.assetTag() + " was changed by someone else. Reload?");
          }
          Map<String, Object> cols = new LinkedHashMap<>();
          UUID catId = old.categoryId();
          if (f.containsKey("category_id")) {
            if (f.get("category_id") == null) {
              throw new ValidationException("category_required", "category_id", "Pick a category.");
            }
            catId = category(h, f.get("category_id")).id();
          }
          for (Map.Entry<String, Object> e : f.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (k.equals("types")) {
              continue; // FIXES F-02: item_types, below
            }
            switch (k) {
              case "category_id" -> v = catId;
              case "manufacturer_id" -> v = v == null ? null : manufacturer(h, actor, v).id();
              case "item_condition" ->
                  v = v == null ? old.condition() : ConditionService.resolve(h, v, k);
              case "name" -> {
                if (v == null) {
                  throw new ValidationException("name_required", "name", "Name is required.");
                }
              }
              case "min_quantity" -> {
                if (v != null && !old.consumable()) {
                  throw new ValidationException(
                      "min_quantity_not_consumable", k, "Only consumables have a minimum.");
                }
              }
              case "slot" -> {
                if (v != null && old.parentId() == null) {
                  throw new ValidationException(
                      "slot_no_parent", k, "Only items inside another item have a slot.");
                }
              }
              default -> {}
            }
            if (!Objects.equals(current(old, k), v)) {
              cols.put(k, v);
            }
          }
          // FIXES F-01: Required built-in fields. A new category checks all of them; otherwise
          // only the ones being changed, plus the serial number (as before), so editing an older
          // item's name never fails on a field that was made required later.
          Set<String> check = new java.util.HashSet<>(cols.keySet());
          check.add("serial_number");
          requireBuiltins(
              CategoryService.form(h, catId),
              k -> cols.containsKey(k) ? cols.get(k) : current(old, k),
              catId.equals(old.categoryId()) ? check : null);
          boolean catChanged = !catId.equals(old.categoryId());
          if (catChanged || (customChanges != null && !customChanges.isEmpty())) {
            List<CustomFieldDef> defs = CategoryService.fields(h, catId);
            Map<String, Object> base = new LinkedHashMap<>(old.custom());
            if (catChanged) {
              Set<String> keys = new java.util.HashSet<>();
              defs.forEach(d -> keys.add(d.key()));
              keys.add(CustomFields.EXTRA); // one-off fields belong to the item, not the category
              base.keySet().retainAll(keys);
            }
            Map<String, Object> nc =
                CustomFields.apply(
                    defs, base, customChanges, true, ref -> find(h, ref).map(Item::id));
            if (!nc.equals(old.custom())) {
              cols.put("custom", nc);
            }
          }
          // FIXES F-02: types belong to the category, so a new category drops them unless given
          var typeDao = h.attach(dev.homelabinv.core.repo.CategoryTypeDao.class);
          List<String> oldTypes =
              typeDao.ofItem(id).stream()
                  .map(dev.homelabinv.core.domain.CategoryType::name)
                  .toList();
          boolean catChange = !catId.equals(old.categoryId());
          List<String> newTypes = oldTypes;
          if (f.containsKey("types") || catChange) {
            @SuppressWarnings("unchecked")
            List<String> given = (List<String>) f.get("types");
            List<String> want = given != null ? given : catChange ? List.of() : oldTypes;
            Category newCat = CategoryService.get(h, catId);
            List<UUID> ids = typeIds(h, actor, newCat, want);
            newTypes = ids.stream().map(t -> typeDao.findById(t).orElseThrow().name()).toList();
            if (!newTypes.equals(oldTypes) || catChange) {
              typeDao.clearItem(id);
              ids.forEach(t -> typeDao.link(id, t));
            }
          }
          boolean typesChanged = !newTypes.equals(oldTypes);
          if (cols.isEmpty() && !typesChanged) {
            return old;
          }
          if (cols.isEmpty()) {
            cols.put("name", old.name()); // only the types changed: still bump the version
          }
          if (dao.update(id, version, cols, actor.userId()) == 0) {
            throw new StaleDataException(old.assetTag() + " was changed by someone else. Reload?");
          }
          Map<String, Object> changes = new LinkedHashMap<>();
          for (Map.Entry<String, Object> e : cols.entrySet()) {
            String k = e.getKey();
            if (k.equals("custom")) {
              @SuppressWarnings("unchecked")
              Map<String, Object> nc = (Map<String, Object>) e.getValue();
              Set<String> keys = new LinkedHashSet<>(old.custom().keySet());
              keys.addAll(nc.keySet());
              for (String ck : keys) {
                if (!Objects.equals(old.custom().get(ck), nc.get(ck))) {
                  changes.put("custom." + ck, Arrays.asList(old.custom().get(ck), nc.get(ck)));
                }
              }
            } else {
              changes.put(
                  k, Arrays.asList(display(h, k, current(old, k)), display(h, k, e.getValue())));
            }
          }
          changes.remove("name");
          if (!Objects.equals(old.name(), cols.get("name")) && cols.containsKey("name")) {
            changes.put("name", Arrays.asList(old.name(), cols.get("name")));
          }
          if (typesChanged) {
            changes.put("types", Arrays.asList(oldTypes, newTypes));
          }
          HistoryRecorder.record(h, actor, "item", id, "update", changes);
          return get(h, id);
        });
  }

  /**
   * SPEC-MENUS 6.4: undoes an edit. Puts back every editable field (and custom value) of {@code
   * before} that differs on the item now. Refused with "Changed by someone else since" when the
   * item's version is no longer {@code expectedVersion} (the version the edit produced).
   */
  public Item revert(Actor actor, Item before, int expectedVersion) {
    Item now = get(before.id());
    if (now.version() != expectedVersion) {
      throw new dev.homelabinv.core.error.ConflictException(
          "Changed by someone else since: " + now.assetTag());
    }
    Map<String, Object> fields = new LinkedHashMap<>();
    for (String k : ItemFields.EDITABLE) {
      if (k.equals("types")) {
        continue;
      }
      Object was = current(before, k);
      if (!Objects.equals(was, current(now, k))) {
        fields.put(k, was instanceof Enum<?> e ? enumDb(e) : was);
      }
    }
    Map<String, Object> custom = new LinkedHashMap<>();
    Map<String, Object> oldC = before.custom() == null ? Map.of() : before.custom();
    Map<String, Object> newC = now.custom() == null ? Map.of() : now.custom();
    for (String k : oldC.keySet()) {
      if (!Objects.equals(oldC.get(k), newC.get(k))) {
        custom.put(k, oldC.get(k));
      }
    }
    for (String k : newC.keySet()) {
      if (!oldC.containsKey(k)) {
        custom.put(k, null);
      }
    }
    if (fields.isEmpty() && custom.isEmpty()) {
      return now;
    }
    return update(actor, now.id(), now.version(), fields, custom);
  }

  private static Object enumDb(Enum<?> e) {
    try {
      return e.getClass().getMethod("db").invoke(e);
    } catch (ReflectiveOperationException x) {
      return e.name().toLowerCase(java.util.Locale.ROOT);
    }
  }

  /** Current value of a column on a loaded item, typed like {@link ItemFields#normalise}. */
  public static Object current(Item i, String col) {
    return switch (col) {
      case "name" -> i.name();
      case "category_id" -> i.categoryId();
      case "manufacturer_id" -> i.manufacturerId();
      case "model" -> i.model();
      case "part_number" -> i.partNumber();
      case "serial_number" -> i.serialNumber();
      case "item_condition" -> i.condition();
      case "slot" -> i.slot();
      case "rack_face" -> i.rackFace();
      case "unit" -> i.unit();
      case "min_quantity" -> i.minQuantity();
      case "hostname" -> i.hostname();
      case "primary_ip" -> i.primaryIp();
      case "os" -> i.os();
      case "firmware" -> i.firmware();
      case "power_draw_w" -> i.powerDrawW();
      case "description" -> i.description();
      case "external_url" -> i.externalUrl();
      case "status" -> i.status();
      case "location_id" -> i.locationId();
      case "parent_id" -> i.parentId();
      case "rack_u_start" -> i.rackUStart();
      case "rack_u_height" -> i.rackUHeight();
      case "quantity" -> i.quantity();
      default -> throw new IllegalArgumentException(col);
    };
  }

  /** History value: FKs as {id, display} (SPEC 9.3), enums as names, decimals as plain text. */
  static Object display(Handle h, String col, Object v) {
    if (v == null) {
      return null;
    }
    return switch (col) {
      case "location_id" ->
          h.attach(LocationDao.class)
              .findAnyById((UUID) v)
              .map(l -> HistoryRecorder.ref(l.id(), "code", l.code()))
              .orElse(HistoryRecorder.ref((UUID) v, "code", null));
      case "parent_id", "sold_via_item" ->
          new ItemDao(h)
              .findAnyById((UUID) v)
              .map(i -> HistoryRecorder.ref(i.id(), "asset_tag", i.assetTag()))
              .orElse(HistoryRecorder.ref((UUID) v, "asset_tag", null));
      case "category_id" ->
          HistoryRecorder.ref(
              (UUID) v,
              "name",
              h.attach(dev.homelabinv.core.repo.CategoryDao.class)
                  .findById((UUID) v)
                  .map(Category::name)
                  .orElse(null));
      case "manufacturer_id" ->
          HistoryRecorder.ref(
              (UUID) v,
              "name",
              h.attach(ManufacturerDao.class)
                  .findById((UUID) v)
                  .map(Manufacturer::name)
                  .orElse(null));
      default ->
          switch (v) {
            case Enum<?> e -> e.name().toLowerCase(Locale.ROOT);
            case BigDecimal d -> d.stripTrailingZeros().toPlainString();
            case UUID u -> u.toString();
            default -> v;
          };
    };
  }

  // ---------- moves ----------

  /**
   * Moves items to a location (SPEC 4.4). Items inside a parent are taken out. Children follow.
   * {@code pos} places a single item in a rack. One transaction, one request id.
   */
  public List<Item> move(Actor actor, List<UUID> itemIds, UUID locationId, RackPos pos) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    if (itemIds.isEmpty()) {
      return List.of();
    }
    if (pos != null && itemIds.size() != 1) {
      throw new ValidationException(
          "rack_pos_single", "rack_u_start", "A rack position can only be given for one item.");
    }
    return db.tx(
        h -> {
          UUID req = Ids.newId();
          LocationDao locs = h.attach(LocationDao.class);
          Location to =
              locs.lock(locationId)
                  .orElseThrow(() -> new NotFoundException("No location " + locationId));
          List<Item> out = new ArrayList<>();
          for (UUID id : itemIds) {
            out.add(moveOne(h, actor, req, id, to, pos));
          }
          return out;
        });
  }

  private Item moveOne(Handle h, Actor actor, UUID req, UUID id, Location to, RackPos pos) {
    ItemDao dao = new ItemDao(h);
    Item old = dao.lock(id).orElseThrow(() -> new NotFoundException("No item " + id));
    Map<String, Object> cols = new LinkedHashMap<>();
    cols.put("location_id", to.id());
    if (old.parentId() != null) {
      cols.put("parent_id", null);
      cols.put("slot", null);
    }
    if (pos != null) {
      if (!to.isRack()) {
        throw new ValidationException(
            "rack_pos_not_rack", "rack_u_start", to.code() + " is not a rack.");
      }
      int height =
          pos.uHeight() > 0
              ? pos.uHeight()
              : old.rackUHeight() != null ? old.rackUHeight() : defaultHeight(old.custom(), null);
      RackPos p =
          new RackPos(pos.uStart(), height, pos.face() == null ? RackFace.FRONT : pos.face());
      checkRack(h, to.id(), id, p);
      cols.put("rack_u_start", p.uStart());
      cols.put("rack_u_height", p.uHeight());
      cols.put("rack_face", p.face());
    } else if (!to.id().equals(old.locationId()) || old.parentId() != null) {
      cols.put("rack_u_start", null);
      cols.put("rack_u_height", null);
    }
    Map<String, Object> changes = new LinkedHashMap<>();
    for (Map.Entry<String, Object> e : cols.entrySet()) {
      Object before = current(old, e.getKey());
      if (!Objects.equals(before, e.getValue())) {
        changes.put(
            e.getKey(),
            Arrays.asList(display(h, e.getKey(), before), display(h, e.getKey(), e.getValue())));
      }
    }
    if (changes.isEmpty()) {
      return old;
    }
    if (dao.update(id, old.version(), cols, actor.userId()) == 0) {
      throw new StaleDataException(old.assetTag() + " was changed by someone else.");
    }
    dao.setLocationOfDescendants(id, to.id(), actor.userId());
    HistoryRecorder.record(h, actor, req, "item", id, "move", changes);
    return get(h, id);
  }

  /** Puts items inside a parent item (SPEC 4.4 "into"). Refuses cycles and depth > 5. */
  public List<Item> putInto(Actor actor, UUID parentId, List<UUID> childIds, String slot) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    String s = (String) ItemFields.normalise("slot", slot);
    return db.tx(
        h -> {
          UUID req = Ids.newId();
          ItemDao dao = new ItemDao(h);
          Item parent =
              dao.lock(parentId).orElseThrow(() -> new NotFoundException("No item " + parentId));
          List<UUID> parentAncestors = dao.ancestorIds(parentId);
          int parentDepth = parentAncestors.size() + 1;
          List<Item> out = new ArrayList<>();
          for (UUID cid : childIds) {
            Item child = dao.lock(cid).orElseThrow(() -> new NotFoundException("No item " + cid));
            if (cid.equals(parentId) || parentAncestors.contains(cid)) {
              throw new ValidationException(
                  "item_cycle",
                  "parent_id",
                  "Can't put " + child.assetTag() + " inside itself or one of its own parts.");
            }
            if (parentDepth + 1 + dao.subtreeHeight(cid) > MAX_ITEM_DEPTH) {
              throw new ValidationException(
                  "item_too_deep",
                  "parent_id",
                  "Items nest at most " + MAX_ITEM_DEPTH + " levels (" + child.assetTag() + ").");
            }
            Map<String, Object> cols = new LinkedHashMap<>();
            cols.put("parent_id", parentId);
            cols.put("slot", s);
            cols.put("location_id", parent.locationId());
            cols.put("rack_u_start", null);
            cols.put("rack_u_height", null);
            Map<String, Object> changes = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : cols.entrySet()) {
              Object before = current(child, e.getKey());
              if (!Objects.equals(before, e.getValue())) {
                changes.put(
                    e.getKey(),
                    Arrays.asList(
                        display(h, e.getKey(), before), display(h, e.getKey(), e.getValue())));
              }
            }
            if (changes.isEmpty()) {
              out.add(child);
              continue;
            }
            if (dao.update(cid, child.version(), cols, actor.userId()) == 0) {
              throw new StaleDataException(child.assetTag() + " was changed by someone else.");
            }
            dao.setLocationOfDescendants(cid, parent.locationId(), actor.userId());
            HistoryRecorder.record(h, actor, req, "item", cid, "move", changes);
            out.add(get(h, cid));
          }
          return out;
        });
  }

  /** Takes an item out of its parent into a location (default: the parent's location). */
  public Item takeOut(Actor actor, UUID id, UUID locationId) {
    Item it = get(id);
    if (it.parentId() == null) {
      throw new ValidationException(
          "item_no_parent", "parent_id", it.assetTag() + " is not inside another item.");
    }
    UUID loc = locationId != null ? locationId : it.locationId();
    return move(actor, List.of(id), loc, null).get(0);
  }

  /** Changes or clears the rack position of an item already in a rack. */
  public Item setRackPosition(Actor actor, UUID id, RackPos pos) {
    Item it = get(id);
    if (pos == null) {
      Permissions.require(actor, Action.EDIT_ITEMS);
      return db.tx(
          h -> {
            ItemDao dao = new ItemDao(h);
            Item old = dao.lock(id).orElseThrow();
            if (old.rackUStart() == null) {
              return old;
            }
            Map<String, Object> cols = new LinkedHashMap<>();
            cols.put("rack_u_start", null);
            cols.put("rack_u_height", null);
            if (dao.update(id, old.version(), cols, actor.userId()) == 0) {
              throw new StaleDataException(old.assetTag() + " was changed by someone else.");
            }
            HistoryRecorder.record(
                h,
                actor,
                "item",
                id,
                "move",
                HistoryRecorder.diff(
                    "rack_u_start",
                    old.rackUStart(),
                    null,
                    "rack_u_height",
                    old.rackUHeight(),
                    null));
            return get(h, id);
          });
    }
    return move(actor, List.of(id), it.locationId(), pos).get(0);
  }

  /** FIXES F-14: which items the rack's placing panel lists. */
  public enum PlaceScope {
    /** Items in the rack's room (the rack's parent location and everything under it). */
    ROOM,
    /** Items in stock anywhere. */
    STOCK,
    /** Any active item. */
    ANY,
    /** Items already in the rack's location without a U. */
    UNRACKED
  }

  /**
   * FIXES F-14: items that could be mounted in {@code rackId}: not racked, not inside another item,
   * not consumable, not sold, disposed or lost; narrowed by scope, text (name, tag, model) and
   * category. Up to {@code limit}.
   */
  public List<Item> rackCandidates(
      UUID rackId, PlaceScope scope, String text, UUID categoryId, int limit) {
    return db.jdbi()
        .withHandle(
            h -> {
              Location rack = LocationService.get(h, rackId);
              StringBuilder sql =
                  new StringBuilder(
                      "SELECT "
                          + ItemDao.COLS
                          + " FROM items i JOIN locations l ON l.id = i.location_id"
                          + " WHERE i.deleted_at IS NULL AND i.archived = FALSE"
                          + " AND i.parent_id IS NULL AND i.rack_u_start IS NULL"
                          + " AND i.is_consumable = FALSE"
                          + " AND i.status NOT IN ('sold','disposed','lost')");
              Map<String, Object> binds = new LinkedHashMap<>();
              switch (scope) {
                case ROOM -> {
                  String path =
                      rack.parentId() == null
                          ? rack.path()
                          : LocationService.get(h, rack.parentId()).path();
                  sql.append(" AND l.path LIKE CONCAT(:p, '%')");
                  binds.put("p", path);
                }
                case STOCK -> sql.append(" AND i.status = 'in_stock'");
                case UNRACKED -> {
                  sql.append(" AND i.location_id = :rack");
                  binds.put("rack", rackId);
                }
                case ANY -> {}
              }
              if (text != null && !text.isBlank()) {
                sql.append(
                    " AND (i.name LIKE CONCAT('%', :q, '%') OR i.asset_tag LIKE CONCAT('%', :q, '%')"
                        + " OR i.model LIKE CONCAT('%', :q, '%'))");
                binds.put("q", text.strip());
              }
              if (categoryId != null) {
                sql.append(" AND i.category_id = :c");
                binds.put("c", categoryId);
              }
              sql.append(" ORDER BY i.location_id = :self DESC, i.name, i.asset_tag LIMIT :lim");
              binds.put("self", rackId);
              binds.put("lim", limit);
              var q = h.createQuery(sql.toString());
              binds.forEach(q::bind);
              return q.map(ItemDao.MAPPER).list();
            });
  }

  /** FIXES F-15: what Copy Front to Rear did with each item. */
  public record SideCopy(List<Item> done, Map<Item, String> skipped) {}

  /**
   * FIXES F-15: Copy Front to Rear (or Rear to Front). {@code fullDepth}: the items become full
   * depth ({@code both}) and show on both faces. Otherwise new matching items (name, category,
   * type, model, height) are created on the other face at the same U, with new tags. Items whose
   * other side is taken are skipped with the item in the way.
   */
  public SideCopy copySide(
      Actor actor, UUID rackId, List<UUID> itemIds, RackFace to, boolean fullDepth) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    List<Item> done = new ArrayList<>();
    Map<Item, String> skipped = new LinkedHashMap<>();
    for (UUID id : itemIds) {
      Item it = get(id);
      if (!it.racked() || !rackId.equals(it.locationId()) || it.rackFace() == RackFace.BOTH) {
        skipped.put(it, it.rackFace() == RackFace.BOTH ? "already full depth" : "not in this rack");
        continue;
      }
      List<Item> occ = rackOccupants(rackId);
      RackPos other = new RackPos(it.rackUStart(), it.rackUHeight(), to);
      Item blocker = blocker(occ, it.id(), other);
      if (blocker != null) {
        skipped.put(it, "rear position taken by " + blocker.assetTag() + " " + blocker.name());
        continue;
      }
      if (fullDepth) {
        done.add(
            move(
                    actor,
                    List.of(id),
                    rackId,
                    new RackPos(it.rackUStart(), it.rackUHeight(), RackFace.BOTH))
                .get(0));
      } else {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("name", it.name());
        f.put("category_id", it.categoryId());
        if (it.manufacturerId() != null) {
          f.put("manufacturer_id", it.manufacturerId());
        }
        if (it.model() != null) {
          f.put("model", it.model());
        }
        if (it.partNumber() != null) {
          f.put("part_number", it.partNumber());
        }
        f.put("status", it.status());
        f.put("location_id", rackId);
        f.put("rack_u_start", it.rackUStart());
        f.put("rack_u_height", it.rackUHeight());
        f.put("rack_face", to);
        List<String> types = types(it.id());
        if (!types.isEmpty()) {
          f.put("types", types);
        }
        done.add(create(actor, f, Map.of(), List.of()));
      }
    }
    return new SideCopy(done, skipped);
  }

  private static Item blocker(List<Item> occ, UUID selfId, RackPos p) {
    int end = p.uStart() + p.uHeight() - 1;
    for (Item o : occ) {
      if (o.id().equals(selfId) || !o.racked()) {
        continue;
      }
      boolean face =
          o.rackFace() == RackFace.BOTH || p.face() == RackFace.BOTH || o.rackFace() == p.face();
      int oEnd = o.rackUStart() + o.rackUHeight() - 1;
      if (face && o.rackUStart() <= end && oEnd >= p.uStart()) {
        return o;
      }
    }
    return null;
  }

  /**
   * SPEC 3 rule 4: with the rack row locked, refuse a U range that overlaps another item on the
   * same face ({@code both} blocks front and rear).
   */
  static void checkRack(Handle h, UUID rackId, UUID selfId, RackPos p) {
    Location rack =
        h.attach(LocationDao.class)
            .lock(rackId)
            .orElseThrow(() -> new NotFoundException("No location " + rackId));
    if (!rack.isRack()) {
      throw new ValidationException(
          "rack_pos_not_rack", "rack_u_start", rack.code() + " is not a rack.");
    }
    int end = p.uStart() + p.uHeight() - 1;
    if (p.uStart() < 1 || p.uHeight() < 1 || end > rack.rackUnits()) {
      throw new ValidationException(
          "rack_u_out_of_range",
          "rack_u_start",
          "U"
              + p.uStart()
              + "–U"
              + end
              + " doesn't fit in "
              + rack.code()
              + " ("
              + rack.rackUnits()
              + "U).");
    }
    for (Item o : new ItemDao(h).rackOccupants(rackId)) {
      if (o.id().equals(selfId)) {
        continue;
      }
      boolean faces =
          o.rackFace() == RackFace.BOTH || p.face() == RackFace.BOTH || o.rackFace() == p.face();
      boolean overlap =
          o.rackUStart() < p.uStart() + p.uHeight()
              && o.rackUStart() + o.rackUHeight() > p.uStart();
      if (faces && overlap) {
        throw new ConflictException(
            "U"
                + p.uStart()
                + (p.uHeight() > 1 ? "–U" + end : "")
                + " ("
                + p.face()
                + ") is taken by "
                + o.name()
                + " ("
                + o.assetTag()
                + ") at U"
                + o.rackUStart()
                + (o.rackUHeight() > 1 ? "–U" + o.rackUEnd() : "")
                + ".");
      }
    }
  }

  /** The same overlap rule on a list already loaded (the rack view's drag ghost, SPEC 4.3). */
  public static boolean rackFree(int units, List<Item> occupants, UUID selfId, RackPos p) {
    int end = p.uStart() + p.uHeight() - 1;
    if (p.uStart() < 1 || end > units) {
      return false;
    }
    for (Item o : occupants) {
      if (o.id().equals(selfId) || !o.racked()) {
        continue;
      }
      boolean faces =
          o.rackFace() == RackFace.BOTH || p.face() == RackFace.BOTH || o.rackFace() == p.face();
      if (faces
          && o.rackUStart() < p.uStart() + p.uHeight()
          && o.rackUStart() + o.rackUHeight() > p.uStart()) {
        return false;
      }
    }
    return true;
  }

  /** Whether a position is free; for the rack view's drag ghost (no lock, read only). */
  public boolean rackFree(UUID rackId, UUID selfId, RackPos p) {
    return db.jdbi()
        .withHandle(
            h -> {
              Location rack = LocationService.get(h, rackId);
              int end = p.uStart() + p.uHeight() - 1;
              if (!rack.isRack() || p.uStart() < 1 || end > rack.rackUnits()) {
                return false;
              }
              for (Item o : new ItemDao(h).rackOccupants(rackId)) {
                if (o.id().equals(selfId)) {
                  continue;
                }
                boolean faces =
                    o.rackFace() == RackFace.BOTH
                        || p.face() == RackFace.BOTH
                        || o.rackFace() == p.face();
                if (faces
                    && o.rackUStart() < p.uStart() + p.uHeight()
                    && o.rackUStart() + o.rackUHeight() > p.uStart()) {
                  return false;
                }
              }
              return true;
            });
  }

  /**
   * The free U ranges of a rack with {@code units} U (FIXES F-05: the location picker shows them).
   * A U counts as used when any racked item covers it, on either face. Each range is {from, to}.
   */
  public static List<int[]> freeRanges(int units, List<Item> occupants) {
    boolean[] used = new boolean[units + 2];
    for (Item o : occupants) {
      if (!o.racked()) {
        continue;
      }
      for (int u = o.rackUStart(); u < o.rackUStart() + o.rackUHeight() && u <= units; u++) {
        if (u >= 1) {
          used[u] = true;
        }
      }
    }
    List<int[]> out = new ArrayList<>();
    int start = -1;
    for (int u = 1; u <= units + 1; u++) {
      boolean free = u <= units && !used[u];
      if (free && start < 0) {
        start = u;
      } else if (!free && start >= 0) {
        out.add(new int[] {start, u - 1});
        start = -1;
      }
    }
    return out;
  }

  /** "free U1–4, U10–42", "free U7" or "full". */
  public static String freeText(List<int[]> ranges) {
    if (ranges.isEmpty()) {
      return "full";
    }
    StringBuilder b = new StringBuilder("free ");
    for (int k = 0; k < ranges.size(); k++) {
      int[] r = ranges.get(k);
      if (k > 0) {
        b.append(", ");
      }
      b.append('U').append(r[0]);
      if (r[1] > r[0]) {
        b.append("–U").append(r[1]);
      }
    }
    return b.toString();
  }

  /** Free U text for each rack in {@code racks} (racks without a height are left out). */
  public Map<UUID, String> rackFreeText(Collection<Location> racks) {
    Map<UUID, String> out = new LinkedHashMap<>();
    db.jdbi()
        .useHandle(
            h -> {
              ItemDao dao = new ItemDao(h);
              for (Location r : racks) {
                if (r.isRack() && r.rackUnits() != null) {
                  out.put(r.id(), freeText(freeRanges(r.rackUnits(), dao.rackOccupants(r.id()))));
                }
              }
            });
    return out;
  }

  /** Every item inside {@code id}, at any depth (not {@code id} itself). */
  public java.util.Set<UUID> descendantIds(UUID id) {
    return db.jdbi()
        .withHandle(
            h ->
                new java.util.HashSet<>(
                    h.createQuery(
                            "WITH RECURSIVE d (id, lvl) AS ("
                                + " SELECT id, 1 FROM items WHERE parent_id = :r AND deleted_at IS NULL"
                                + " UNION ALL SELECT i.id, d.lvl + 1 FROM items i JOIN d ON i.parent_id = d.id"
                                + " WHERE i.deleted_at IS NULL AND d.lvl < 20)"
                                + " SELECT id FROM d")
                        .bind("r", id)
                        .mapTo(UUID.class)
                        .list()));
  }

  public List<Item> rackOccupants(UUID rackId) {
    return db.jdbi().withHandle(h -> new ItemDao(h).rackOccupants(rackId));
  }

  public List<Item> inLocation(UUID locationId, boolean includeSub) {
    return db.jdbi()
        .withHandle(
            h -> {
              if (!includeSub) {
                return new ItemDao(h).inLocation(locationId);
              }
              return new ItemDao(h).underPath(LocationService.get(h, locationId).path(), true);
            });
  }

  // ---------- tags ----------

  public List<String> addTags(Actor actor, UUID itemId, Collection<String> names) {
    return changeTags(actor, itemId, names, true);
  }

  public List<String> removeTags(Actor actor, UUID itemId, Collection<String> names) {
    return changeTags(actor, itemId, names, false);
  }

  private List<String> changeTags(Actor actor, UUID itemId, Collection<String> names, boolean add) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    Set<String> tags = normaliseTags(names);
    return db.tx(
        h -> {
          Item it =
              new ItemDao(h)
                  .lock(itemId)
                  .orElseThrow(() -> new NotFoundException("No item " + itemId));
          TagDao dao = h.attach(TagDao.class);
          List<String> before = dao.namesFor(itemId);
          for (String t : tags) {
            if (add) {
              dao.link(itemId, tagId(h, actor, t));
            } else {
              dao.findByName(t).ifPresent(tag -> dao.unlink(itemId, tag.id()));
            }
          }
          List<String> after = dao.namesFor(itemId);
          if (!before.equals(after)) {
            HistoryRecorder.record(
                h, actor, "item", it.id(), "update", Map.of("tags", Arrays.asList(before, after)));
          }
          return after;
        });
  }

  static Set<String> normaliseTags(Collection<String> names) {
    Set<String> out = new LinkedHashSet<>();
    for (String n : names) {
      if (n == null || n.isBlank()) {
        continue;
      }
      String t = n.trim().toLowerCase(Locale.ROOT);
      if (!TAG_NAME.matcher(t).matches()) {
        throw new ValidationException(
            "tag_invalid", "tags", "Tag '" + n + "': lower-case a-z, 0-9, ':', '_', '-', max 40.");
      }
      out.add(t);
    }
    return out;
  }

  static UUID tagId(Handle h, Actor actor, String name) {
    TagDao dao = h.attach(TagDao.class);
    return dao.findByName(name)
        .map(dev.homelabinv.core.domain.Tag::id)
        .orElseGet(
            () -> {
              UUID id = Ids.newId();
              dao.insert(id, name, null, actor.userId());
              HistoryRecorder.record(
                  h, actor, "tag", id, "create", HistoryRecorder.diff("name", null, name));
              return id;
            });
  }

  // ---------- delete / restore ----------

  public void delete(Actor actor, UUID id, int version) {
    Permissions.require(actor, Action.SOFT_DELETE);
    db.useTransaction(
        h -> {
          ItemDao dao = new ItemDao(h);
          Item it = dao.lock(id).orElseThrow(() -> new NotFoundException("No item " + id));
          List<Item> kids = dao.children(id);
          if (!kids.isEmpty()) {
            throw new ValidationException(
                "item_has_children",
                it.assetTag()
                    + " still contains "
                    + kids.size()
                    + " item(s). Take them out first.");
          }
          if (dao.softDelete(id, version, actor.userId()) == 0) {
            throw new StaleDataException(it.assetTag() + " was changed by someone else.");
          }
          LinkService.deleteFor(h, id); // FIXES F-04: its links go with it
          HistoryRecorder.record(
              h,
              actor,
              "item",
              id,
              "delete",
              HistoryRecorder.diff("asset_tag", it.assetTag(), null));
        });
  }

  public Item restore(Actor actor, UUID id) {
    Permissions.require(actor, Action.RESTORE_OR_PURGE);
    return db.tx(
        h -> {
          ItemDao dao = new ItemDao(h);
          Item it = dao.findAnyById(id).orElseThrow(() -> new NotFoundException("No item " + id));
          if (it.deletedAt() == null) {
            return it;
          }
          if (it.locationId() != null
              && h.attach(LocationDao.class).findById(it.locationId()).isEmpty()) {
            throw new ValidationException(
                "location_deleted", "Restore or recreate its location first.");
          }
          if (it.parentId() != null && dao.findById(it.parentId()).isEmpty()) {
            throw new ValidationException("parent_deleted", "Restore its parent item first.");
          }
          dao.restore(id, actor.userId());
          LinkService.restoreFor(h, id, it.deletedAt()); // FIXES F-04
          HistoryRecorder.record(h, actor, "item", id, "restore", Map.of());
          return get(h, id);
        });
  }

  // ---------- reference resolution ----------

  static Category category(Handle h, Object ref) {
    UUID id = ItemFields.uuidOrNull(ref);
    if (id != null) {
      return CategoryService.get(h, id);
    }
    return CategoryService.byName(h, ref.toString());
  }

  static Location location(Handle h, Object ref) {
    UUID id = ItemFields.uuidOrNull(ref);
    if (id != null) {
      return LocationService.get(h, id);
    }
    return LocationService.byCode(h, ref.toString());
  }

  static Item itemRef(Handle h, Object ref) {
    UUID id = ItemFields.uuidOrNull(ref);
    if (id != null) {
      return get(h, id);
    }
    return resolve(h, ref.toString());
  }

  /** Finds a manufacturer by id or name, creating it when the name is new. */
  static Manufacturer manufacturer(Handle h, Actor actor, Object ref) {
    ManufacturerDao dao = h.attach(ManufacturerDao.class);
    UUID id = ItemFields.uuidOrNull(ref);
    if (id != null) {
      return dao.findById(id).orElseThrow(() -> new NotFoundException("No manufacturer " + id));
    }
    String name = ref.toString().trim();
    if (name.length() > 80) {
      throw new ValidationException(
          "manufacturer_too_long", "manufacturer_id", "Max 80 characters.");
    }
    return dao.findByName(name)
        .orElseGet(
            () -> {
              UUID nid = Ids.newId();
              dao.insert(nid, name, null, actor.userId());
              HistoryRecorder.record(
                  h,
                  actor,
                  "manufacturer",
                  nid,
                  "create",
                  HistoryRecorder.diff("name", null, name));
              return dao.findById(nid).orElseThrow();
            });
  }

  /**
   * Refuses a save that leaves a Required built-in field empty (FIXES F-01). {@code only} limits
   * the check to those columns (null: all).
   */
  static void requireBuiltins(
      CategoryForm form, java.util.function.Function<String, Object> value, Set<String> only) {
    for (dev.homelabinv.core.domain.BuiltinField f :
        dev.homelabinv.core.domain.BuiltinField.values()) {
      if (form.mode(f) != dev.homelabinv.core.domain.FieldMode.REQUIRED || !f.requirable()) {
        continue;
      }
      if (only != null && !only.contains(f.column())) {
        continue;
      }
      Object v = value.apply(f.column());
      if (v == null || (v instanceof String s && s.isBlank())) {
        String cat = form.category().name();
        if (f == dev.homelabinv.core.domain.BuiltinField.SERIAL_NUMBER) {
          throw new ValidationException(
              "serial_required", "serial_number", cat + " items need a serial number.");
        }
        throw new ValidationException(
            "field_required", f.column(), f.label() + " is required for " + cat + " items.");
      }
    }
  }

  /** The item's types (FIXES F-02), in the category's order. */
  public List<String> types(UUID itemId) {
    return db.jdbi()
        .withExtension(
            dev.homelabinv.core.repo.CategoryTypeDao.class,
            d ->
                d.ofItem(itemId).stream()
                    .map(dev.homelabinv.core.domain.CategoryType::name)
                    .toList());
  }

  /**
   * Type ids for {@code names} in {@code cat} (FIXES F-02): checks Type required and one-only, and
   * adds unknown names to the category when the actor may add fields (editors).
   */
  static List<UUID> typeIds(Handle h, Actor actor, Category cat, List<String> names) {
    var dao = h.attach(dev.homelabinv.core.repo.CategoryTypeDao.class);
    List<dev.homelabinv.core.domain.CategoryType> have = dao.forCategory(cat.id());
    if (names.isEmpty()) {
      if (cat.typesRequired() && !have.isEmpty()) {
        throw new ValidationException(
            "type_required", "types", "Pick a type for " + cat.name() + ".");
      }
      return List.of();
    }
    if (names.size() > 1 && !cat.typesMultiple()) {
      throw new ValidationException(
          "type_one_only", "types", cat.name() + " items have one type only.");
    }
    List<UUID> out = new java.util.ArrayList<>();
    for (String n : names) {
      var hit = have.stream().filter(t -> t.name().equalsIgnoreCase(n)).findFirst();
      if (hit.isPresent()) {
        out.add(hit.get().id());
      } else if (Permissions.allowed(
          actor.role(), dev.homelabinv.core.domain.Action.ADD_CUSTOM_FIELDS)) {
        out.add(CategoryService.addType(h, actor, cat.id(), n).id());
      } else {
        throw new ValidationException(
            "type_unknown", "types", cat.name() + " has no type " + n + ".");
      }
    }
    return out;
  }
}
