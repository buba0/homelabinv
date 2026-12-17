package dev.homelabinv.core.search;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.Status;
import dev.homelabinv.core.repo.CategoryDao;
import dev.homelabinv.core.repo.ItemDao;
import dev.homelabinv.core.repo.LocationDao;
import dev.homelabinv.core.search.SearchQuery.Filter;
import dev.homelabinv.core.search.SearchQuery.Op;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.util.AssetTags;
import dev.homelabinv.core.util.Bytes;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.Query;

/**
 * Turns a {@link SearchQuery} into SQL with bound parameters only (SPEC 10.2, 10.3). Values are
 * never put in the SQL text; only fixed fragments and generated parameter names are.
 */
public final class ItemSearchDao {
  /** Sortable columns → SQL expression (used in ORDER BY and keyset paging). */
  public static final Map<String, String> SORTS = new LinkedHashMap<>();

  static {
    SORTS.put("asset_tag", "i.asset_tag");
    SORTS.put("name", "i.name");
    SORTS.put("category", "COALESCE(c.name, '')");
    SORTS.put("status", "CAST(i.status AS CHAR)");
    SORTS.put("location", "COALESCE(l.code, '')");
    SORTS.put("serial_number", "COALESCE(i.serial_number, '')");
    SORTS.put("hostname", "COALESCE(i.hostname, '')");
    SORTS.put("model", "COALESCE(i.model, '')");
    SORTS.put("updated_at", "DATE_FORMAT(i.updated_at, '%Y-%m-%d %H:%i:%s.%f')");
    SORTS.put("created_at", "DATE_FORMAT(i.created_at, '%Y-%m-%d %H:%i:%s.%f')");
  }

  /** FIXES F-02: the item's types of its current category, "Label, Laser". */
  static final String TYPES =
      "(SELECT GROUP_CONCAT(ct.name ORDER BY ct.sort_order, ct.name SEPARATOR ', ')"
          + " FROM item_types it2 JOIN category_types ct ON ct.id = it2.type_id"
          + " WHERE it2.item_id = i.id AND ct.category_id = i.category_id)";

  /** LABEL-REASSIGN 6.5: the codes the item had before its current one ("HL-000123, …"). */
  static final String PREVIOUS_CODES =
      "(SELECT GROUP_CONCAT(DISTINCT ath.asset_tag ORDER BY ath.asset_tag SEPARATOR ', ')"
          + " FROM asset_tag_history ath WHERE ath.item_id = i.id AND ath.asset_tag <> i.asset_tag)";

  private static final String FROM =
      " FROM items i"
          + " LEFT JOIN categories c ON c.id = i.category_id"
          + " LEFT JOIN locations l ON l.id = i.location_id"
          + " LEFT JOIN manufacturers m ON m.id = i.manufacturer_id"
          + " LEFT JOIN items pi ON pi.id = i.parent_id";

  /** Sort column plus direction, e.g. "-updated_at" or "name desc". */
  public record Sort(String column, boolean descending) {
    public static Sort parse(String s) {
      if (s == null || s.isBlank()) {
        return new Sort("asset_tag", false);
      }
      String t = s.trim().toLowerCase(Locale.ROOT);
      boolean desc = t.startsWith("-") || t.endsWith(" desc");
      t = t.replaceFirst("^-", "").replaceFirst("\\s+(asc|desc)$", "").trim();
      if (t.equals("updated")) {
        t = "updated_at";
      } else if (t.equals("serial")) {
        t = "serial_number";
      } else if (t.equals("tag")) {
        t = "asset_tag";
      }
      if (!SORTS.containsKey(t)) {
        throw new IllegalArgumentException(
            "Can't sort by '" + s + "' (" + String.join(", ", SORTS.keySet()) + ")");
      }
      return new Sort(t, desc);
    }

    @Override
    public String toString() {
      return (descending ? "-" : "") + column;
    }
  }

  /** Keyset position: the last row's sort value and id. */
  public record Cursor(String sortValue, UUID id) {}

  /** One page plus the cursor for the next (null at the end). */
  public record Page(List<ItemRow> rows, Cursor next) {}

  private final Handle h;
  private final ZoneId zone;
  private final String currency;

  public ItemSearchDao(Handle h, ZoneId displayZone, String defaultCurrency) {
    this.h = h;
    this.zone = displayZone;
    this.currency = defaultCurrency;
  }

  /** Built WHERE clause and its parameters. */
  record Where(String sql, Map<String, Object> params, Map<String, List<?>> lists) {}

  public Page page(SearchQuery q, Sort sort, Cursor after, int limit) {
    return page(where(q), sort, after, limit);
  }

  /** FILTERS.md 8.3: the Items list for a filter tree, through the field registry. */
  public Page page(dev.homelabinv.core.filter.FilterSpec spec, Sort sort, Cursor after, int limit) {
    return page(where(spec), sort, after, limit);
  }

  public int count(dev.homelabinv.core.filter.FilterSpec spec) {
    Where w = where(spec);
    Query query = h.createQuery("SELECT COUNT(*)" + FROM + " WHERE " + w.sql());
    bind(query, w);
    return query.mapTo(Integer.class).one();
  }

  /**
   * Field labels of conditions that point at deleted locations, categories, items or users: kept in
   * the filter, ignored in the result; the UI shows "Fix filter" (FILTERS 8.5).
   */
  public List<String> broken(dev.homelabinv.core.filter.FilterSpec spec) {
    return new dev.homelabinv.core.filter.FilterCompiler(
            dev.homelabinv.core.filter.ItemFields.registry(h),
            zone,
            dev.homelabinv.core.filter.Resolver.of(h))
        .compile(spec.root())
        .broken();
  }

  /**
   * A filter as a condition on another query's item id (FILTERS 7.2: reports, alerts): {@code
   * <idExpr> IN (SELECT i.id FROM items i … WHERE <filter>)}. The subquery has its own aliases, so
   * the outer query may use {@code i}, {@code l}, {@code p} for anything; the parameters are named
   * {@code f0…}/{@code fl0…}.
   */
  public record Restriction(String sql, Map<String, Object> params, Map<String, List<?>> lists) {
    /** Binds the restriction's parameters on a statement that contains {@link #sql()}. */
    public <S extends org.jdbi.v3.core.statement.SqlStatement<S>> S bind(S q) {
      params.forEach(q::bind);
      lists.forEach(q::bindList);
      return q;
    }
  }

  /** See {@link Restriction}; {@code idExpr} is fixed SQL from the caller, never user input. */
  public Restriction restriction(dev.homelabinv.core.filter.FilterSpec spec, String idExpr) {
    Where w = where(spec);
    return new Restriction(
        idExpr + " IN (SELECT i.id" + FROM + " WHERE " + w.sql() + ")", w.params(), w.lists());
  }

  /** Which of {@code ids} match the filter (rack "Highlight matching", FILTERS 7.2). */
  public java.util.Set<UUID> matching(
      dev.homelabinv.core.filter.FilterSpec spec, java.util.Collection<UUID> ids) {
    java.util.Set<UUID> out = new java.util.HashSet<>();
    List<UUID> all = List.copyOf(ids);
    Where w = where(spec);
    for (int k = 0; k < all.size(); k += 500) {
      List<UUID> chunk = all.subList(k, Math.min(all.size(), k + 500));
      Query q =
          h.createQuery("SELECT i.id" + FROM + " WHERE " + w.sql() + " AND i.id IN (<among_ids>)");
      bind(q, w);
      q.bindList("among_ids", chunk);
      out.addAll(q.mapTo(UUID.class).list());
    }
    return out;
  }

  /** Every row of a filter in the given order (print, export, bulk actions: FILTERS 7.2). */
  public List<ItemRow> all(dev.homelabinv.core.filter.FilterSpec spec, Sort sort) {
    Where w = where(spec);
    List<ItemRow> rows = new ArrayList<>();
    Cursor after = null;
    while (true) {
      Page p = page(w, sort, after, 1000);
      rows.addAll(p.rows());
      if (p.next() == null || p.rows().isEmpty()) {
        return rows;
      }
      after = p.next();
    }
  }

  /** Deleted items never; archived ones only when the filter asks for them (FILTERS 8.3). */
  Where where(dev.homelabinv.core.filter.FilterSpec spec) {
    var compiled =
        new dev.homelabinv.core.filter.FilterCompiler(
                dev.homelabinv.core.filter.ItemFields.registry(h),
                zone,
                dev.homelabinv.core.filter.Resolver.of(h))
            .compile(spec.root());
    String sql = "i.deleted_at IS NULL AND " + compiled.sql();
    if (!compiled.mentionsArchived()) {
      sql += " AND i.archived = FALSE";
    }
    return new Where(sql, compiled.params(), compiled.lists());
  }

  private Page page(Where w, Sort sort, Cursor after, int limit) {
    String expr = SORTS.get(sort.column());
    StringBuilder sql =
        new StringBuilder("SELECT ")
            .append(ItemDao.COLS)
            .append(", c.name AS cat_name, l.code AS loc_code, m.name AS mfr_name,")
            .append(" pi.asset_tag AS parent_tag, ")
            .append(TYPES)
            .append(" AS type_names, ")
            .append(PREVIOUS_CODES)
            .append(" AS prev_codes, ")
            .append(expr)
            .append(" AS sort_val")
            .append(FROM)
            .append(" WHERE ")
            .append(w.sql());
    String cmp = sort.descending() ? "<" : ">";
    if (after != null) {
      sql.append(" AND (")
          .append(expr)
          .append(' ')
          .append(cmp)
          .append(" :after_v OR (")
          .append(expr)
          .append(" = :after_v AND i.id ")
          .append(cmp)
          .append(" :after_id))");
    }
    String dir = sort.descending() ? " DESC" : " ASC";
    sql.append(" ORDER BY ").append(expr).append(dir).append(", i.id").append(dir);
    sql.append(" LIMIT :lim");
    Query query = h.createQuery(sql.toString());
    bind(query, w);
    if (after != null) {
      query.bind("after_v", after.sortValue()).bind("after_id", after.id());
    }
    query.bind("lim", limit + 1);
    List<Object[]> raw =
        query
            .map(
                (rs, ctx) ->
                    new Object[] {
                      new ItemRow(
                          ItemDao.MAPPER.map(rs, ctx),
                          rs.getString("cat_name"),
                          rs.getString("loc_code"),
                          rs.getString("mfr_name"),
                          rs.getString("parent_tag"),
                          rs.getString("type_names"),
                          rs.getString("prev_codes")),
                      rs.getString("sort_val")
                    })
            .list();
    List<ItemRow> rows = new ArrayList<>();
    Cursor next = null;
    for (int k = 0; k < raw.size() && k < limit; k++) {
      rows.add((ItemRow) raw.get(k)[0]);
    }
    if (raw.size() > limit) {
      Object[] last = raw.get(limit - 1);
      next = new Cursor((String) last[1], ((ItemRow) last[0]).item().id());
    }
    return new Page(rows, next);
  }

  public int count(SearchQuery q) {
    Where w = where(q);
    Query query = h.createQuery("SELECT COUNT(*)" + FROM + " WHERE " + w.sql());
    bind(query, w);
    return query.mapTo(Integer.class).one();
  }

  private static void bind(Query q, Where w) {
    w.params().forEach(q::bind);
    w.lists().forEach(q::bindList);
  }

  Where where(SearchQuery q) {
    List<String> parts = new ArrayList<>();
    Map<String, Object> params = new LinkedHashMap<>();
    Map<String, List<?>> lists = new LinkedHashMap<>();
    parts.add("i.deleted_at IS NULL");
    boolean includeArchived = false;
    int[] n = {0};
    java.util.function.Function<Object, String> p =
        v -> {
          String name = "p" + n[0]++;
          params.put(name, v);
          return ":" + name;
        };
    java.util.function.Function<List<?>, String> pl =
        v -> {
          String name = "l" + n[0]++;
          lists.put(name, v);
          return "<" + name + ">";
        };
    for (Filter f : q.filters()) {
      String cond =
          switch (f.key()) {
            case "status" -> {
              List<String> st = new ArrayList<>();
              for (String v : f.values()) {
                Status s = parseOr(f, () -> Status.parse(v));
                st.add(s.db());
                if (s.archived()) {
                  includeArchived = true;
                }
              }
              yield "i.status IN (" + pl.apply(st) + ")";
            }
            case "cond" -> {
              // FIXES F-03: from the conditions table; cond:faulty = every condition that counts
              // as faulty (so "Dead on arrival" lands in the Faulty saved view)
              String eff =
                  dev.homelabinv.core.repo.ConditionDao.effective(
                      "i.condition_id", "i.item_condition");
              List<String> ors = new ArrayList<>();
              List<String> codes = new ArrayList<>();
              for (String v : f.values()) {
                String code = Condition.slug(v);
                if (code.equals("faulty")) {
                  ors.add(eff + " IN (SELECT code FROM conditions WHERE counts_as_faulty)");
                } else {
                  var known =
                      h.attach(dev.homelabinv.core.repo.ConditionDao.class).list().stream()
                          .filter(
                              d -> d.code().equals(code) || Condition.slug(d.label()).equals(code))
                          .findFirst()
                          .orElseThrow(
                              () ->
                                  new QueryParseException(
                                      "No condition '" + v + "'", v, f.position()));
                  codes.add(known.code());
                }
              }
              if (!codes.isEmpty()) {
                ors.add(eff + " IN (" + pl.apply(codes) + ")");
              }
              yield "(" + String.join(" OR ", ors) + ")";
            }
            case "cat" -> {
              List<Category> all = h.attach(CategoryDao.class).list();
              Category cat =
                  all.stream()
                      .filter(c -> c.name().equalsIgnoreCase(f.value()))
                      .findFirst()
                      .or(
                          () ->
                              all.stream()
                                  .filter(
                                      c ->
                                          c.name()
                                              .toLowerCase(Locale.ROOT)
                                              .startsWith(f.value().toLowerCase(Locale.ROOT)))
                                  .findFirst())
                      .orElseThrow(
                          () ->
                              new QueryParseException(
                                  "No category '" + f.value() + "'", f.value(), f.position()));
              yield "i.category_id IN ("
                  + pl.apply(CategoryService.withDescendants(all, cat.id()))
                  + ")";
            }
            case "loc" -> {
              var loc =
                  h.attach(LocationDao.class)
                      .findByCode(f.value().toUpperCase(Locale.ROOT))
                      .orElseThrow(
                          () ->
                              new QueryParseException(
                                  "No location '" + f.value() + "'", f.value(), f.position()));
              yield "l.path LIKE CONCAT(" + p.apply(loc.path()) + ", '%')";
            }
            case "type" ->
                "EXISTS (SELECT 1 FROM item_types ity JOIN category_types cty"
                    + " ON cty.id = ity.type_id AND cty.category_id = i.category_id"
                    + " WHERE ity.item_id = i.id AND cty.name IN ("
                    + pl.apply(f.values())
                    + "))";
            case "tag" ->
                "EXISTS (SELECT 1 FROM item_tags it JOIN tags t ON t.id = it.tag_id"
                    + " WHERE it.item_id = i.id AND t.name IN ("
                    + pl.apply(f.values().stream().map(v -> v.toLowerCase(Locale.ROOT)).toList())
                    + "))";
            // FIXES F-04: linked:HL-000230, link:paired_with, separated:true
            case "linked" -> {
              List<String> ors = new ArrayList<>();
              for (String v : f.values()) {
                // HL-230 → HL-000230, like parent: and inv links (FIXES 4.7)
                String tag = AssetTags.normalise(v, tagDigits()).orElse(v.toUpperCase(Locale.ROOT));
                String other =
                    "(SELECT o.id FROM items o WHERE o.asset_tag = "
                        + p.apply(tag)
                        + " AND o.deleted_at IS NULL)";
                ors.add(
                    "EXISTS (SELECT 1 FROM item_links lk WHERE lk.deleted_at IS NULL AND"
                        + " ((lk.a_item_id = i.id AND lk.b_item_id IN "
                        + other
                        + ") OR (lk.b_item_id = i.id AND lk.a_item_id IN "
                        + other
                        + ")))");
              }
              yield "(" + String.join(" OR ", ors) + ")";
            }
            case "link" ->
                "EXISTS (SELECT 1 FROM item_links lk JOIN link_types lt ON lt.id = lk.type_id"
                    + " WHERE lk.deleted_at IS NULL AND (lk.a_item_id = i.id OR lk.b_item_id = i.id)"
                    + " AND lt.code IN ("
                    + pl.apply(f.values().stream().map(v -> v.toLowerCase(Locale.ROOT)).toList())
                    + "))";
            case "separated" -> {
              String sep =
                  "EXISTS (SELECT 1 FROM item_links lk JOIN link_types lt ON lt.id = lk.type_id"
                      + " JOIN items o ON o.id = IF(lk.a_item_id = i.id, lk.b_item_id, lk.a_item_id)"
                      + " WHERE lk.deleted_at IS NULL AND (lk.a_item_id = i.id OR lk.b_item_id = i.id)"
                      + " AND lt.move_together IN ('ask_on','always') AND o.deleted_at IS NULL"
                      + " AND i.status <> 'deployed' AND o.status <> 'deployed'"
                      + " AND i.location_id IS NOT NULL AND o.location_id IS NOT NULL"
                      + " AND i.location_id <> o.location_id)";
              boolean yes = f.value().equalsIgnoreCase("true") || f.value().equalsIgnoreCase("yes");
              yield yes ? sep : "NOT " + sep;
            }
            // SPEC-MENUS 6.2: "Show these 14 items" (pasted asset tags)
            case "asset" ->
                "i.asset_tag IN ("
                    + pl.apply(f.values().stream().map(v -> v.toUpperCase(Locale.ROOT)).toList())
                    + ")";
            case "mfr" -> {
              List<String> ors = new ArrayList<>();
              for (String v : f.values()) {
                ors.add("m.name LIKE CONCAT(" + p.apply(v) + ", '%')");
              }
              yield "(" + String.join(" OR ", ors) + ")";
            }
            case "parent" -> {
              if (f.value().equalsIgnoreCase("none")) {
                yield "i.parent_id IS NULL";
              }
              String tag =
                  AssetTags.normalise(f.value(), tagDigits())
                      .orElseThrow(
                          () ->
                              new QueryParseException(
                                  "parent: needs an asset tag or none", f.value(), f.position()));
              yield "pi.asset_tag = " + p.apply(tag);
            }
            case "warranty" -> warranty(f, p);
            case "bought" -> bought(f, p);
            case "price" -> {
              BigDecimal v = parseOr(f, () -> new BigDecimal(f.value().replace(',', '.')));
              yield "EXISTS (SELECT 1 FROM purchase_lines pl JOIN purchases pu ON pu.id = pl.purchase_id"
                  + " WHERE pl.item_id = i.id AND pu.deleted_at IS NULL AND pu.currency = "
                  + p.apply(currency)
                  + " AND pl.unit_price "
                  + f.op().sql
                  + " "
                  + p.apply(v)
                  + ")";
            }
            case "has" -> {
              List<String> ors = new ArrayList<>();
              for (String v : f.values()) {
                ors.add(has(f, v));
              }
              yield "(" + String.join(" AND ", ors) + ")";
            }
            // LABEL-REASSIGN 6.5: every item that ever had the code (sold ones too)
            case "code-history" -> {
              includeArchived = true;
              List<String> codes = new ArrayList<>();
              for (String v : f.values()) {
                codes.add(AssetTags.normalise(v, tagDigits()).orElse(v.toUpperCase(Locale.ROOT)));
              }
              yield "EXISTS (SELECT 1 FROM asset_tag_history ath WHERE ath.item_id = i.id"
                  + " AND ath.asset_tag IN ("
                  + pl.apply(codes)
                  + "))";
            }
            // LABEL-REASSIGN 2.3: label:needed (seeded view "Needs a label"), none, printed,
            // outdated
            case "label" -> {
              List<String> ors = new ArrayList<>();
              for (String v : f.values()) {
                String k = v.toLowerCase(Locale.ROOT);
                switch (k) {
                  case "needed" ->
                      ors.add(
                          "(i.label_state IN ('none','outdated')"
                              + " AND i.status NOT IN ('sold','disposed','lost'))");
                  case "none", "printed", "outdated" -> ors.add("i.label_state = " + p.apply(k));
                  default ->
                      throw new QueryParseException(
                          "label: one of needed, none, printed, outdated", v, f.position());
                }
              }
              yield "(" + String.join(" OR ", ors) + ")";
            }
            case "archived" -> {
              boolean b = f.value().equalsIgnoreCase("true") || f.value().equalsIgnoreCase("yes");
              if (b) {
                includeArchived = true;
                yield "TRUE";
              }
              yield "i.archived = FALSE";
            }
            default -> custom(f, p);
          };
      parts.add(f.negated() ? "NOT (" + cond + ")" : cond);
    }
    if (!includeArchived && !q.has("archived")) {
      parts.add("i.archived = FALSE");
    }
    for (String w : q.words()) {
      parts.add(word(w, p));
    }
    return new Where(String.join(" AND ", parts), params, lists);
  }

  private String word(String w, java.util.function.Function<Object, String> p) {
    String like = "%" + w.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    String lk = p.apply(like);
    String exact = p.apply(w);
    String ft = w.replaceAll("[^\\p{L}\\p{N}]", "");
    List<String> ors = new ArrayList<>();
    if (ft.length() >= 2) {
      ors.add(
          "MATCH(i.asset_tag, i.name, i.model, i.part_number, i.serial_number, i.hostname,"
              + " i.description) AGAINST("
              + p.apply("+" + ft + "*")
              + " IN BOOLEAN MODE)");
    }
    ors.add("i.name LIKE " + lk);
    ors.add("i.asset_tag LIKE " + lk);
    ors.add("i.serial_number LIKE " + lk);
    ors.add("i.model LIKE " + lk);
    ors.add("i.part_number LIKE " + lk);
    ors.add("i.hostname LIKE " + lk);
    ors.add("i.primary_ip = " + exact);
    ors.add("l.code LIKE " + lk);
    ors.add("l.name LIKE " + lk);
    ors.add(
        "EXISTS (SELECT 1 FROM item_tags it JOIN tags t ON t.id = it.tag_id"
            + " WHERE it.item_id = i.id AND t.name = "
            + exact
            + ")");
    ors.add(
        "EXISTS (SELECT 1 FROM interfaces f WHERE f.item_id = i.id AND (f.mac = "
            + p.apply(w.toLowerCase(Locale.ROOT))
            + " OR f.ip = "
            + exact
            + "))");
    return "(" + String.join(" OR ", ors) + ")";
  }

  private String warranty(Filter f, java.util.function.Function<Object, String> p) {
    String end = "(SELECT MAX(pl.warranty_end) FROM purchase_lines pl WHERE pl.item_id = i.id)";
    String v = f.value().toLowerCase(Locale.ROOT);
    LocalDate today = LocalDate.now(zone);
    if (v.equals("expired")) {
      return end + " < " + p.apply(today);
    }
    if (v.equals("active") || v.equals("valid")) {
      return end + " >= " + p.apply(today);
    }
    if (v.equals("none")) {
      return end + " IS NULL";
    }
    LocalDate limit = today.plusDays(days(f, v));
    return switch (f.op()) {
      case LT, LE ->
          end + " >= " + p.apply(today) + " AND " + end + " " + f.op().sql + " " + p.apply(limit);
      case GT, GE -> end + " " + f.op().sql + " " + p.apply(limit);
      case EQ -> end + " = " + p.apply(limit);
    };
  }

  private static long days(Filter f, String v) {
    try {
      if (v.endsWith("d")) {
        return Long.parseLong(v.substring(0, v.length() - 1));
      }
      if (v.endsWith("w")) {
        return 7 * Long.parseLong(v.substring(0, v.length() - 1));
      }
      if (v.endsWith("m")) {
        return 30 * Long.parseLong(v.substring(0, v.length() - 1));
      }
      if (v.endsWith("y")) {
        return 365 * Long.parseLong(v.substring(0, v.length() - 1));
      }
      return Long.parseLong(v);
    } catch (NumberFormatException e) {
      throw new QueryParseException(
          "warranty: use <90d, >1y, expired, active or none", f.value(), f.position());
    }
  }

  private String bought(Filter f, java.util.function.Function<Object, String> p) {
    String exists =
        "EXISTS (SELECT 1 FROM purchase_lines pl JOIN purchases pu ON pu.id = pl.purchase_id"
            + " WHERE pl.item_id = i.id AND pu.deleted_at IS NULL AND ";
    String v = f.value().toLowerCase(Locale.ROOT);
    if (v.equals("this_year")) {
      int y = LocalDate.now(zone).getYear();
      return exists
          + "pu.order_date >= "
          + p.apply(LocalDate.of(y, 1, 1))
          + " AND pu.order_date < "
          + p.apply(LocalDate.of(y + 1, 1, 1))
          + ")";
    }
    if (v.matches("\\d{4}")) {
      int y = Integer.parseInt(v);
      LocalDate from = LocalDate.of(y, 1, 1);
      LocalDate to = LocalDate.of(y + 1, 1, 1);
      return switch (f.op()) {
        case EQ ->
            exists
                + "pu.order_date >= "
                + p.apply(from)
                + " AND pu.order_date < "
                + p.apply(to)
                + ")";
        case LT -> exists + "pu.order_date < " + p.apply(from) + ")";
        case LE -> exists + "pu.order_date < " + p.apply(to) + ")";
        case GT -> exists + "pu.order_date >= " + p.apply(to) + ")";
        case GE -> exists + "pu.order_date >= " + p.apply(from) + ")";
      };
    }
    LocalDate d = parseOr(f, () -> LocalDate.parse(v));
    return exists + "pu.order_date " + f.op().sql + " " + p.apply(d) + ")";
  }

  private String has(Filter f, String v) {
    return switch (v.toLowerCase(Locale.ROOT)) {
      case "photo" -> "i.photo_id IS NOT NULL";
      case "serial" -> "(i.serial_number IS NOT NULL AND i.serial_number <> '')";
      case "location" -> "i.location_id IS NOT NULL";
      case "parent" -> "i.parent_id IS NOT NULL";
      case "hostname" -> "(i.hostname IS NOT NULL AND i.hostname <> '')";
      case "ip" -> "(i.primary_ip IS NOT NULL AND i.primary_ip <> '')";
      case "tags", "tag" -> "EXISTS (SELECT 1 FROM item_tags it WHERE it.item_id = i.id)";
      case "purchase" -> "EXISTS (SELECT 1 FROM purchase_lines pl WHERE pl.item_id = i.id)";
      case "warranty" ->
          "EXISTS (SELECT 1 FROM purchase_lines pl WHERE pl.item_id = i.id AND pl.warranty_end IS NOT NULL)";
      case "invoice" ->
          "EXISTS (SELECT 1 FROM purchase_lines pl JOIN purchases pu ON pu.id = pl.purchase_id"
              + " WHERE pl.item_id = i.id AND pu.invoice_attachment_id IS NOT NULL)";
      case "notes", "note" ->
          "EXISTS (SELECT 1 FROM notes nt WHERE nt.item_id = i.id AND nt.deleted_at IS NULL)";
      case "children" ->
          "EXISTS (SELECT 1 FROM items ch WHERE ch.parent_id = i.id AND ch.deleted_at IS NULL)";
      case "rack" -> "i.rack_u_start IS NOT NULL";
      default ->
          throw new QueryParseException(
              "has: one of photo, serial, location, parent, hostname, ip, tags, purchase, warranty,"
                  + " invoice, notes, children, rack",
              v,
              f.position());
    };
  }

  private String custom(Filter f, java.util.function.Function<Object, String> p) {
    String key = f.key().substring("custom.".length());
    String path = p.apply("$." + key);
    String val = "JSON_UNQUOTE(JSON_EXTRACT(i.custom, " + path + "))";
    if (f.op() == Op.EQ && f.values().size() >= 1 && !looksNumeric(f.value())) {
      List<String> ors = new ArrayList<>();
      for (String v : f.values()) {
        String pv = p.apply(v);
        // multi_select values are JSON arrays: match membership too
        ors.add(
            "("
                + val
                + " = "
                + pv
                + " OR JSON_CONTAINS(JSON_EXTRACT(i.custom, "
                + path
                + "), JSON_QUOTE("
                + pv
                + ")))");
      }
      return "(" + String.join(" OR ", ors) + ")";
    }
    BigDecimal num = number(f);
    return "CAST(JSON_EXTRACT(i.custom, "
        + path
        + ") AS DECIMAL(30,3)) "
        + f.op().sql
        + " "
        + p.apply(num)
        + " AND JSON_TYPE(JSON_EXTRACT(i.custom, "
        + path
        + ")) IN ('INTEGER', 'DECIMAL', 'DOUBLE', 'UNSIGNED INTEGER')";
  }

  private static boolean looksNumeric(String v) {
    return v.matches("(?i)\\s*[0-9]+([.,][0-9]+)?\\s*([KMGTP]I?B?|B)?\\s*");
  }

  private static BigDecimal number(Filter f) {
    String v = f.value();
    if (v.matches("(?i).*[KMGTP]I?B?$|.*B$")) {
      try {
        return BigDecimal.valueOf(Bytes.parse(v));
      } catch (IllegalArgumentException e) {
        throw new QueryParseException("Not a size: " + v, v, f.position());
      }
    }
    try {
      return new BigDecimal(v.replace(',', '.'));
    } catch (NumberFormatException e) {
      throw new QueryParseException("Not a number: " + v, v, f.position());
    }
  }

  private int tagDigits() {
    return dev.homelabinv.core.service.SettingsService.get(h, "tag.digits")
        .map(x -> x.asInt(6))
        .orElse(6);
  }

  private static <T> T parseOr(Filter f, java.util.function.Supplier<T> s) {
    try {
      return s.get();
    } catch (RuntimeException e) {
      throw new QueryParseException(
          e.getMessage() == null ? "Bad value" : e.getMessage(), f.value(), f.position());
    }
  }
}
