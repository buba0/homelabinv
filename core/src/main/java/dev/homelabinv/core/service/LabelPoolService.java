package dev.homelabinv.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.util.AssetTags;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.Query;

/**
 * Pre-printed labels (PENDING-LABELS.md, FIXES F-21): a printed label is not an item until it is
 * filled. Every change to a label goes through here, so desktop, CLI and agent behave the same.
 *
 * <p>The label's {@link State} is the generated column {@code tag_pool.state} (V14), computed from
 * the flags older clients still write: filled = claimed_item_id set, retired / voided = voided (+
 * reason), pending = printed, reserved = not printed. Transitions set those flags; {@link
 * #TRANSITIONS} is the only list of allowed moves (2.2).
 */
public final class LabelPoolService {
  /** 2.1 label states. */
  public enum State {
    RESERVED("Not printed"),
    PENDING("Waiting to be filled"),
    FILLED("Filled"),
    VOIDED("Thrown away"),
    RETIRED("Retired");

    private final String label;

    State(String label) {
      this.label = label;
    }

    public String label() {
      return label;
    }

    public String db() {
      return name().toLowerCase(Locale.ROOT);
    }

    public static State of(String db) {
      return valueOf(db.toUpperCase(Locale.ROOT));
    }
  }

  /** 7.7 reasons for throwing a label away. */
  public enum VoidReason {
    MISPRINTED,
    DAMAGED,
    LOST,
    OTHER;

    public String db() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /**
   * 2.2: every allowed move, nothing else. Moves "follows LABEL-REASSIGN" (filled → retired, filled
   * → pending, none → pending, retired → pending) happen inside TagService and are listed so the
   * state-machine test covers them too.
   */
  public static final Map<State, Set<State>> TRANSITIONS;

  static {
    Map<State, Set<State>> t = new EnumMap<>(State.class);
    t.put(State.RESERVED, EnumSet.of(State.PENDING, State.VOIDED, State.FILLED));
    t.put(State.PENDING, EnumSet.of(State.FILLED, State.VOIDED, State.RESERVED));
    t.put(State.VOIDED, EnumSet.of(State.PENDING, State.RESERVED));
    t.put(State.FILLED, EnumSet.of(State.PENDING, State.RETIRED));
    t.put(State.RETIRED, EnumSet.of(State.PENDING));
    TRANSITIONS = java.util.Collections.unmodifiableMap(t);
  }

  /** True when 2.2 allows {@code from → to}. Reserved → filled is "Fill anyway" (5.1). */
  public static boolean allowed(State from, State to) {
    return TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
  }

  /** One label row. */
  public record Label(
      String code,
      State state,
      UUID batchId,
      String batchNote,
      Instant batchCreatedAt,
      LabelDraft draft,
      UUID draftLocationId,
      String draftLocationCode,
      Instant draftUpdatedAt,
      UUID templateId,
      UUID printerId,
      Instant printedAt,
      Instant lastPrintedAt,
      int printCount,
      UUID filledItemId,
      String filledItemName,
      Instant filledAt,
      UUID filledBy,
      String voidedReason,
      String voidedNote,
      Instant voidedAt,
      UUID returnedFromItemId,
      Instant createdAt) {
    /** Days since printed (4.2 "Waiting"); null when never printed. */
    public Long waitingDays(Instant now) {
      return printedAt == null ? null : Duration.between(printedAt, now).toDays();
    }

    public boolean hasDraft() {
      return draft != null && !draft.isEmpty();
    }
  }

  /** One batch with its label counts (3.5). */
  public record Batch(
      UUID id,
      String prefix,
      String firstTag,
      String lastTag,
      int labelCount,
      int copies,
      UUID printerId,
      UUID templateId,
      String note,
      UUID createdBy,
      String createdByName,
      Instant createdAt,
      Instant cancelledAt,
      int reserved,
      int pending,
      int filled,
      int voided) {}

  /**
   * What Print New Labels asks for (3.2). {@code markPrinted}: printer "None (mark as printed)".
   */
  public record BatchRequest(
      int count,
      String prefix,
      int copies,
      UUID printerId,
      UUID templateId,
      LabelDraft draft,
      String note,
      boolean markPrinted) {
    public BatchRequest {
      copies = Math.max(1, copies);
    }
  }

  /** A reserved batch: its codes in order and how many numbers were skipped as already used. */
  public record Reserved(Batch batch, List<String> codes, int skipped) {}

  /** A row of the label's own history (4.2 "Filled and voided"). */
  public record Event(
      UUID id,
      String code,
      String fromState,
      String toState,
      String reason,
      UUID itemId,
      String detail,
      UUID actorId,
      String actorName,
      Instant at) {}

  /** Label list filters (4.2). Null means "any". */
  public record Filter(
      Set<State> states,
      UUID batchId,
      UUID locationId,
      Boolean hasDraft,
      Integer olderThanDays,
      String text,
      int limit) {
    public static Filter waiting() {
      return new Filter(EnumSet.of(State.PENDING), null, null, null, null, null, 5000);
    }

    public static Filter all() {
      return new Filter(null, null, null, null, null, null, 5000);
    }
  }

  /** Dashboard card and badges (4.3, 7.8). */
  public record Counts(int waiting, int notPrinted, int oldestDays, int stale, int blankNoDraft) {}

  /** A number-only lookup hit (7.2). */
  public record Match(String code, String what) {}

  /** The result of a fill. */
  public record Filled(Item item, String code, UUID eventId) {}

  static final ThreadLocal<Boolean> FILLING = ThreadLocal.withInitial(() -> false);
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Duration UNDO_WINDOW = Duration.ofHours(24);
  private static final Duration SAME_USER_EDITS = Duration.ofMinutes(10);
  private static final Pattern TYPED = Pattern.compile("^([A-Za-z]{1,8})-?(\\d{1,9})$");
  private static final Pattern NUMBER = Pattern.compile("^0*(\\d{1,9})$");

  private final Database db;

  public LabelPoolService(Database db) {
    this.db = db;
  }

  // ============================================================== reading

  public Optional<Label> find(String code) {
    return db.jdbi().withHandle(h -> find(h, code, false));
  }

  public static Optional<Label> find(Handle h, String code, boolean lock) {
    return h.createQuery(SELECT + " WHERE p.asset_tag = :c" + (lock ? " FOR UPDATE" : ""))
        .bind("c", code)
        .map((rs, ctx) -> label(rs))
        .findOne();
  }

  /** 4.2 label list. */
  public List<Label> list(Filter f) {
    return db.jdbi()
        .withHandle(
            h -> {
              StringBuilder sql = new StringBuilder(SELECT + " WHERE 1 = 1");
              Map<String, Object> b = new LinkedHashMap<>();
              if (f.states() != null && !f.states().isEmpty()) {
                List<String> s = f.states().stream().map(State::db).toList();
                sql.append(" AND p.state IN (<states>)");
                b.put("states", s);
              }
              if (f.batchId() != null) {
                sql.append(" AND p.batch_id = :batch");
                b.put("batch", f.batchId());
              }
              if (f.locationId() != null) {
                sql.append(" AND p.draft_location_id = :loc");
                b.put("loc", f.locationId());
              }
              if (Boolean.TRUE.equals(f.hasDraft())) {
                sql.append(" AND p.draft IS NOT NULL");
              } else if (Boolean.FALSE.equals(f.hasDraft())) {
                sql.append(" AND p.draft IS NULL");
              }
              if (f.olderThanDays() != null) {
                sql.append(" AND p.printed_at < UTC_TIMESTAMP(6) - INTERVAL :days DAY");
                b.put("days", f.olderThanDays());
              }
              if (f.text() != null && !f.text().isBlank()) {
                String t = f.text().trim();
                Matcher n = NUMBER.matcher(t);
                if (n.matches()) {
                  sql.append(" AND p.asset_tag LIKE :num");
                  b.put("num", "%-%" + n.group(1));
                } else {
                  sql.append(" AND (p.asset_tag LIKE :like OR CAST(p.draft AS CHAR) LIKE :like)");
                  b.put("like", "%" + t.replace("%", "\\%").replace("_", "\\_") + "%");
                }
              }
              sql.append(" ORDER BY p.asset_tag LIMIT ").append(Math.max(1, f.limit()));
              Query q = h.createQuery(sql.toString());
              b.forEach(
                  (k, v) -> {
                    if (v instanceof List<?> l) {
                      q.bindList(k, l);
                    } else {
                      q.bind(k, v);
                    }
                  });
              return q.map((rs, ctx) -> label(rs)).list();
            });
  }

  /**
   * The label list for a filter (FILTERS.md 7.1): Pending Labels' fields, sorted by an allowed
   * field (null: by code). Without a state condition only labels waiting to be filled are listed.
   */
  public List<Label> list(dev.homelabinv.core.filter.FilterSpec spec, String sort, int limit) {
    return db.jdbi()
        .withHandle(
            h ->
                new dev.homelabinv.core.filter.ListQuery(
                        h, dev.homelabinv.core.filter.PendingLabelFields.SCREEN)
                    .list(COLS, spec, sort, 0, limit, (rs, ctx) -> label(rs)));
  }

  /** How many labels the filter gives (FILTERS.md 7.1). */
  public int count(dev.homelabinv.core.filter.FilterSpec spec) {
    return db.jdbi()
        .withHandle(
            h ->
                new dev.homelabinv.core.filter.ListQuery(
                        h, dev.homelabinv.core.filter.PendingLabelFields.SCREEN)
                    .count(spec));
  }

  /** 3.5 batches, newest first. */
  public List<Batch> batches() {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT b.*, u.username,"
                            + " (SELECT COUNT(*) FROM tag_pool p WHERE p.batch_id = b.id AND p.state = 'reserved') AS n_res,"
                            + " (SELECT COUNT(*) FROM tag_pool p WHERE p.batch_id = b.id AND p.state = 'pending') AS n_pen,"
                            + " (SELECT COUNT(*) FROM tag_pool p WHERE p.batch_id = b.id AND p.state = 'filled') AS n_fil,"
                            + " (SELECT COUNT(*) FROM tag_pool p WHERE p.batch_id = b.id AND p.state IN ('voided','retired')) AS n_voi"
                            + " FROM tag_batches b LEFT JOIN app_users u ON u.id = b.created_by"
                            + " ORDER BY b.created_at DESC")
                    .map(
                        (rs, ctx) ->
                            new Batch(
                                uuid(rs, "id"),
                                rs.getString("prefix"),
                                rs.getString("first_tag"),
                                rs.getString("last_tag"),
                                rs.getInt("label_count"),
                                rs.getInt("copies"),
                                uuid(rs, "printer_id"),
                                uuid(rs, "template_id"),
                                rs.getString("note"),
                                uuid(rs, "created_by"),
                                rs.getString("username"),
                                instant(rs, "created_at"),
                                instant(rs, "cancelled_at"),
                                rs.getInt("n_res"),
                                rs.getInt("n_pen"),
                                rs.getInt("n_fil"),
                                rs.getInt("n_voi")))
                    .list());
  }

  public Optional<Batch> batch(UUID id) {
    return batches().stream().filter(b -> b.id().equals(id)).findFirst();
  }

  /** The label's own history, newest first. */
  public List<Event> events(String code) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT e.*, u.username FROM tag_pool_events e"
                            + " LEFT JOIN app_users u ON u.id = e.actor_id"
                            + " WHERE e.asset_tag = :c ORDER BY e.occurred_at DESC, e.id")
                    .bind("c", code)
                    .map((rs, ctx) -> event(rs))
                    .list());
  }

  /** 4.2 "Filled and voided": labels that left the pending list, newest first. */
  public List<Event> leftThePendingList(int limit) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT e.*, u.username FROM tag_pool_events e"
                            + " LEFT JOIN app_users u ON u.id = e.actor_id"
                            + " WHERE e.to_state IN ('filled','voided','retired')"
                            + " ORDER BY e.occurred_at DESC LIMIT "
                            + Math.max(1, limit))
                    .map((rs, ctx) -> event(rs))
                    .list());
  }

  /** Dashboard card, sidebar badge and reminders (4.3, 7.8). */
  public Counts counts() {
    return db.jdbi()
        .withHandle(
            h -> {
              int stale = settingInt(h, "labels.stale_days", 30);
              return h.createQuery(
                      "SELECT SUM(state = 'pending') AS w, SUM(state = 'reserved') AS r,"
                          + " COALESCE(MAX(CASE WHEN state = 'pending'"
                          + " THEN DATEDIFF(UTC_TIMESTAMP(6), printed_at) END), 0) AS o,"
                          + " SUM(state = 'pending' AND printed_at < UTC_TIMESTAMP(6) - INTERVAL :s DAY) AS st,"
                          + " SUM(state = 'pending' AND draft IS NULL) AS nd FROM tag_pool")
                  .bind("s", stale)
                  .map(
                      (rs, ctx) ->
                          new Counts(
                              rs.getInt("w"),
                              rs.getInt("r"),
                              rs.getInt("o"),
                              rs.getInt("st"),
                              rs.getInt("nd")))
                  .one();
            });
  }

  /** 4.3 "3 pending labels tagged here". */
  public int taggedAt(UUID locationId) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT COUNT(*) FROM tag_pool WHERE draft_location_id = :l"
                            + " AND state IN ('pending','reserved')")
                    .bind("l", locationId)
                    .mapTo(Integer.class)
                    .one());
  }

  // ============================================================== typed codes (5.1, 7.2)

  /**
   * The codes a typed value can mean: {@code HL-000612} as is; {@code hl-612}, {@code HL612}
   * normalised; a bare number matches that number under every prefix (labels and items). Empty when
   * the input isn't a code at all.
   */
  public List<String> resolveTyped(String typed) {
    return db.jdbi().withHandle(h -> resolveTyped(h, typed));
  }

  public static List<String> resolveTyped(Handle h, String typed) {
    if (typed == null) {
      return List.of();
    }
    String t = typed.trim();
    int digits = ItemService.tagDigits(h);
    Matcher m = TYPED.matcher(t);
    if (m.matches()) {
      String code = format(m.group(1), m.group(2), digits);
      return code == null ? List.of() : List.of(code);
    }
    Matcher n = NUMBER.matcher(t);
    if (!n.matches() || n.group(1).length() > digits) {
      return List.of();
    }
    String num = String.format(Locale.ROOT, "%0" + digits + "d", Long.parseLong(n.group(1)));
    Set<String> out = new LinkedHashSet<>();
    out.addAll(
        h.createQuery("SELECT asset_tag FROM tag_pool WHERE asset_tag LIKE :n ORDER BY asset_tag")
            .bind("n", "%-" + num)
            .mapTo(String.class)
            .list());
    out.addAll(
        h.createQuery("SELECT asset_tag FROM items WHERE asset_tag LIKE :n ORDER BY asset_tag")
            .bind("n", "%-" + num)
            .mapTo(String.class)
            .list());
    return List.copyOf(out);
  }

  /** Pure form of the 5.1 table (no database): {@code hl612} → {@code HL-000612}; null if junk. */
  public static String normaliseTyped(String typed, int digits) {
    if (typed == null) {
      return null;
    }
    Matcher m = TYPED.matcher(typed.trim());
    return m.matches() ? format(m.group(1), m.group(2), digits) : null;
  }

  private static String format(String prefix, String number, int digits) {
    String p = prefix.toUpperCase(Locale.ROOT);
    if (!AssetTags.validPrefix(p) || number.length() > digits) {
      return null;
    }
    return AssetTags.format(p, Long.parseLong(number), digits);
  }

  /** 7.2 picker rows: each code with what it is now. */
  public List<Match> describe(List<String> codes) {
    return db.jdbi()
        .withHandle(
            h -> {
              List<Match> out = new ArrayList<>();
              for (String c : codes) {
                Optional<Label> l = find(h, c, false);
                if (l.isPresent() && l.get().state() != State.FILLED) {
                  String d = l.get().hasDraft() ? " · draft: " + l.get().draft().summary(null) : "";
                  out.add(
                      new Match(
                          c, c + " · " + l.get().state().label().toLowerCase(Locale.ROOT) + d));
                } else {
                  String name =
                      h.createQuery("SELECT name FROM items WHERE asset_tag = :c")
                          .bind("c", c)
                          .mapTo(String.class)
                          .findOne()
                          .orElse(null);
                  out.add(new Match(c, c + (name == null ? "" : " · item: " + name)));
                }
              }
              return out;
            });
  }

  // ============================================================== batches (3.3)

  /** Reserves a batch in one transaction; the caller prints it (3.3 step 2). */
  public Reserved reserve(Actor actor, BatchRequest req) {
    check(actor, req);
    return db.tx(h -> reserveIn(h, actor, req));
  }

  private static void check(Actor actor, BatchRequest req) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    if (req.count() < 1 || req.count() > 500) {
      throw new ValidationException("count_invalid", "count", "How many: 1–500.");
    }
    if (req.copies() > 3) {
      throw new ValidationException("copies_invalid", "copies", "Copies per label: 1–3.");
    }
    if (req.draft() != null) {
      req.draft().checkSize();
    }
    if (req.note() != null && req.note().length() > 255) {
      throw new ValidationException("note_too_long", "note", "Note: at most 255 characters.");
    }
  }

  private static Reserved reserveIn(Handle h, Actor actor, BatchRequest req) {
    {
      {
        String pfx =
            req.prefix() != null && !req.prefix().isBlank()
                ? req.prefix().trim().toUpperCase(Locale.ROOT)
                : SettingsService.getString(
                    h, "tag.prefix", dev.homelabinv.core.setup.SetupService.DEFAULT_PREFIX);
        if (!AssetTags.validPrefix(pfx)) {
          throw new ValidationException("prefix_invalid", "prefix", "Prefix: 1–6 letters.");
        }
        UUID batch = Ids.newId();
        List<String> codes = new ArrayList<>();
        long first = -1;
        long last = -1;
        for (int i = 0; i < req.count(); i++) {
          String code = ItemService.nextTag(h, pfx); // locks the sequence row (8.3, 7.9)
          long n = AssetTags.number(code);
          if (first < 0) {
            first = n;
          }
          last = n;
          codes.add(code);
        }
        int skipped = (int) (last - first + 1) - codes.size();
        LabelDraft draft = req.draft() == null || req.draft().isEmpty() ? null : req.draft();
        h.createUpdate(
                "INSERT INTO tag_batches (id, prefix, first_tag, last_tag, label_count, copies,"
                    + " printer_id, template_id, draft, note, created_by)"
                    + " VALUES (:id, :p, :f, :l, :n, :c, :pr, :t, :d, :note, :by)")
            .bind("id", batch)
            .bind("p", pfx)
            .bind("f", codes.get(0))
            .bind("l", codes.get(codes.size() - 1))
            .bind("n", codes.size())
            .bind("c", req.copies())
            .bind("pr", req.printerId())
            .bind("t", req.templateId())
            .bind("d", draft == null ? null : draft.json())
            .bind("note", blank(req.note()))
            .bind("by", actor.userId())
            .execute();
        for (String c : codes) {
          h.createUpdate(
                  "INSERT INTO tag_pool (asset_tag, batch_id, template_id, printer_id, draft,"
                      + " draft_location_id, draft_updated_at, draft_updated_by, printed_at,"
                      + " last_printed_at, print_count)"
                      + " VALUES (:c, :b, :t, :pr, :d, :dl, :du, :dby, :pa, :pa, :pc)")
              .bind("c", c)
              .bind("b", batch)
              .bind("t", req.templateId())
              .bind("pr", req.printerId())
              .bind("d", draft == null ? null : draft.json())
              .bind("dl", draft == null ? null : draft.id(LabelDraft.LOCATION))
              .bind("du", draft == null ? null : Instant.now())
              .bind("dby", draft == null ? null : actor.userId())
              .bind("pa", req.markPrinted() ? Instant.now() : null)
              .bind("pc", req.markPrinted() ? 1 : 0)
              .execute();
          event(
              h,
              c,
              null,
              req.markPrinted() ? State.PENDING : State.RESERVED,
              "batch",
              null,
              null,
              actor.userId());
        }
        Batch b =
            new Batch(
                batch,
                pfx,
                codes.get(0),
                codes.get(codes.size() - 1),
                codes.size(),
                req.copies(),
                req.printerId(),
                req.templateId(),
                blank(req.note()),
                actor.userId(),
                actor.username(),
                Instant.now(),
                null,
                req.markPrinted() ? 0 : codes.size(),
                req.markPrinted() ? codes.size() : 0,
                0,
                0);
        return new Reserved(b, codes, skipped);
      }
    }
  }

  /** Previews the numbers a batch would take, without reserving (3.2 summary, --dry-run). */
  public Reserved preview(Actor actor, BatchRequest req) {
    check(actor, req);
    try {
      db.jdbi()
          .inTransaction(
              h -> {
                throw new Preview(reserveIn(h, actor, req)); // rolled back: nothing is kept
              });
    } catch (Preview p) {
      return p.r;
    }
    throw new IllegalStateException("unreachable");
  }

  private static final class Preview extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final transient Reserved r;

    Preview(Reserved r) {
      super(null, null, false, false);
      this.r = r;
    }
  }

  /**
   * Cancel batch (3.5): voids every reserved and pending label without a draft; returns those left.
   */
  public List<String> cancelBatch(Actor actor, UUID batchId) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return db.tx(
        h -> {
          UUID owner =
              h.createQuery("SELECT created_by FROM tag_batches WHERE id = :b FOR UPDATE")
                  .bind("b", batchId)
                  .map((rs, ctx) -> uuid(rs, "created_by"))
                  .findOne()
                  .orElseThrow(() -> new NotFoundException("No such batch."));
          if (actor.role() != Role.ADMIN && !actor.userId().equals(owner)) {
            throw new PermissionDeniedException(
                "Only the person who made a batch, or an admin, can cancel it.");
          }
          List<Label> rows =
              h.createQuery(
                      SELECT
                          + " WHERE p.batch_id = :b AND p.state IN ('reserved','pending') FOR UPDATE")
                  .bind("b", batchId)
                  .map((rs, ctx) -> label(rs))
                  .list();
          List<String> kept = new ArrayList<>();
          for (Label l : rows) {
            if (l.hasDraft()) {
              kept.add(l.code());
              continue;
            }
            setVoided(h, l, VoidReason.OTHER, "batch cancelled", actor);
          }
          h.createUpdate("UPDATE tag_batches SET cancelled_at = UTC_TIMESTAMP(6) WHERE id = :b")
              .bind("b", batchId)
              .execute();
          return kept;
        });
  }

  // ============================================================== printed / not printed

  /**
   * Codes came out of the printer (3.3 step 3, 3.6): reserved → pending, print count up. Called by
   * whoever sees the job finish, inside its transaction.
   */
  public static int printed(Handle h, Collection<String> codes, UUID templateId, UUID printerId) {
    int n = 0;
    for (String c : codes) {
      Optional<Label> before = find(h, c, true);
      if (before.isEmpty()
          || (before.get().state() != State.RESERVED && before.get().state() != State.PENDING)) {
        continue;
      }
      n +=
          h.createUpdate(
                  "UPDATE tag_pool SET printed_at = COALESCE(printed_at, UTC_TIMESTAMP(6)),"
                      + " last_printed_at = UTC_TIMESTAMP(6), print_count = print_count + 1,"
                      + " template_id = COALESCE(:t, template_id),"
                      + " printer_id = COALESCE(:p, printer_id) WHERE asset_tag = :c")
              .bind("t", templateId)
              .bind("p", printerId)
              .bind("c", c)
              .execute();
      if (before.get().state() == State.RESERVED) {
        event(h, c, State.RESERVED, State.PENDING, "printed", null, null, null);
      }
    }
    return n;
  }

  /**
   * A finished print job: its blank-label targets are printed (called from TagService.jobPrinted).
   */
  public static void jobPrinted(Handle h, UUID jobId) {
    List<String> codes =
        h.createQuery(
                "SELECT p.asset_tag FROM tag_pool p JOIN label_jobs j ON j.id = :j"
                    + " WHERE JSON_CONTAINS(j.target_ids, JSON_QUOTE(p.asset_tag))")
            .bind("j", jobId)
            .mapTo(String.class)
            .list();
    if (codes.isEmpty()) {
      return;
    }
    Map<String, Object> job =
        h.createQuery("SELECT template_id, printer_id FROM label_jobs WHERE id = :j")
            .bind("j", jobId)
            .map(
                (rs, ctx) -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  m.put("t", uuid(rs, "template_id"));
                  m.put("p", uuid(rs, "printer_id"));
                  return m;
                })
            .one();
    printed(h, codes, (UUID) job.get("t"), (UUID) job.get("p"));
  }

  /** Mark as printed (labels printed outside the app, 2.2). */
  public int markPrinted(Actor actor, Collection<String> codes) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return db.tx(h -> printedBy(h, codes, actor));
  }

  private static int printedBy(Handle h, Collection<String> codes, Actor actor) {
    int n = 0;
    for (String c : codes) {
      Label l = require(h, c);
      if (l.state() != State.RESERVED) {
        continue;
      }
      n +=
          h.createUpdate(
                  "UPDATE tag_pool SET printed_at = UTC_TIMESTAMP(6), last_printed_at = UTC_TIMESTAMP(6),"
                      + " print_count = print_count + 1 WHERE asset_tag = :c")
              .bind("c", c)
              .execute();
      event(h, c, State.RESERVED, State.PENDING, "marked_printed", null, null, actor.userId());
    }
    return n;
  }

  /** Mark as not printed (the printer jammed part-way, 3.4): pending → reserved. */
  public int markNotPrinted(Actor actor, Collection<String> codes) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return db.tx(
        h -> {
          int n = 0;
          for (String c : codes) {
            Label l = require(h, c);
            if (l.state() != State.PENDING) {
              throw wrongState(l, "marked as not printed");
            }
            n +=
                h.createUpdate("UPDATE tag_pool SET printed_at = NULL WHERE asset_tag = :c")
                    .bind("c", c)
                    .execute();
            event(
                h,
                c,
                State.PENDING,
                State.RESERVED,
                "marked_not_printed",
                null,
                null,
                actor.userId());
          }
          return n;
        });
  }

  // ============================================================== void / bring back

  /** Void… (7.7): reserved or pending → voided; the draft stays in the record. */
  public int voidLabels(Actor actor, Collection<String> codes, VoidReason reason, String note) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    if (reason == null) {
      throw new ValidationException("reason_required", "reason", "Pick a reason.");
    }
    if (reason == VoidReason.OTHER && (note == null || note.isBlank())) {
      throw new ValidationException("note_required", "note", "Say why it was thrown away.");
    }
    return db.tx(
        h -> {
          int n = 0;
          for (String c : codes) {
            Label l = require(h, c);
            if (!allowed(l.state(), State.VOIDED)) {
              throw wrongState(l, "voided");
            }
            setVoided(h, l, reason, note, actor);
            n++;
          }
          return n;
        });
  }

  private static void setVoided(Handle h, Label l, VoidReason reason, String note, Actor actor) {
    h.createUpdate(
            "UPDATE tag_pool SET voided = TRUE, voided_at = UTC_TIMESTAMP(6), voided_reason = :r,"
                + " voided_note = :n WHERE asset_tag = :c")
        .bind("r", reason.db())
        .bind("n", blank(note))
        .bind("c", l.code())
        .execute();
    Map<String, Object> d = new LinkedHashMap<>();
    d.put("reason", reason.db());
    if (note != null && !note.isBlank()) {
      d.put("note", note);
    }
    if (l.hasDraft()) {
      d.put("draft", l.draft().json());
    }
    event(h, l.code(), l.state(), State.VOIDED, "void", null, d, actor.userId());
  }

  /** Bring back (admin, 7.7): voided → pending, or reserved when it was never printed. */
  public int bringBack(Actor actor, Collection<String> codes) {
    Permissions.require(actor, Action.ADMIN_LABELS);
    return db.tx(
        h -> {
          int n = 0;
          for (String c : codes) {
            Label l = require(h, c);
            if (l.state() != State.VOIDED) {
              throw wrongState(l, "brought back");
            }
            h.createUpdate(
                    "UPDATE tag_pool SET voided = FALSE, voided_at = NULL, voided_reason = NULL,"
                        + " voided_note = NULL WHERE asset_tag = :c")
                .bind("c", c)
                .execute();
            event(
                h,
                c,
                State.VOIDED,
                l.printedAt() == null ? State.RESERVED : State.PENDING,
                "bring_back",
                null,
                null,
                actor.userId());
            n++;
          }
          return n;
        });
  }

  // ============================================================== drafts (5.4)

  /**
   * Saves a label's draft. {@code expectedUpdatedAt}: the draft time the editor loaded (7.4
   * optimistic lock); null skips the check (Overwrite).
   */
  public Label saveDraft(Actor actor, String code, LabelDraft draft, Instant expectedUpdatedAt) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    LabelDraft d = draft == null || draft.isEmpty() ? null : draft;
    if (d != null) {
      d.checkSize();
    }
    return db.tx(
        h -> {
          Label l = require(h, code);
          if (l.state() != State.PENDING && l.state() != State.RESERVED) {
            throw wrongState(l, "given a draft");
          }
          if (expectedUpdatedAt != null
              && l.draftUpdatedAt() != null
              && l.draftUpdatedAt().isAfter(expectedUpdatedAt.plusMillis(1))) {
            String who =
                h.createQuery(
                        "SELECT u.username FROM tag_pool p JOIN app_users u ON u.id = p.draft_updated_by"
                            + " WHERE p.asset_tag = :c")
                    .bind("c", code)
                    .mapTo(String.class)
                    .findOne()
                    .orElse("Someone");
            throw new ConflictException(who + " changed this draft.");
          }
          if (d != null) {
            checkDraft(h, d);
          }
          writeDraft(h, code, d, actor);
          event(
              h,
              code,
              l.state(),
              l.state(),
              d == null ? "draft_cleared" : "draft",
              null,
              null,
              actor.userId());
          return find(h, code, false).orElseThrow();
        });
  }

  /** Set Draft Fields… on several labels: non-empty values are laid over each draft. */
  public int setDraftFields(Actor actor, Collection<String> codes, LabelDraft fields) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return db.tx(
        h -> {
          checkDraft(h, fields);
          int n = 0;
          for (String c : codes) {
            Label l = require(h, c);
            if (l.state() != State.PENDING && l.state() != State.RESERVED) {
              throw wrongState(l, "given a draft");
            }
            LabelDraft merged = (l.draft() == null ? LabelDraft.empty() : l.draft()).merge(fields);
            merged.checkSize();
            writeDraft(h, c, merged, actor);
            event(h, c, l.state(), l.state(), "draft", null, null, actor.userId());
            n++;
          }
          return n;
        });
  }

  /**
   * Move mode / Tag &amp; Place: sets only the draft location (and U, face); returns the old one.
   */
  public UUID tagAt(Actor actor, String code, UUID locationId, Integer rackU, String face) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return db.tx(
        h -> {
          Label l = require(h, code);
          if (l.state() == State.RESERVED) {
            printedBy(h, List.of(code), actor); // you're holding it (6.2)
            l = require(h, code);
          }
          if (l.state() != State.PENDING) {
            throw wrongState(l, "tagged");
          }
          LabelDraft d =
              (l.draft() == null ? LabelDraft.empty() : l.draft())
                  .with(LabelDraft.LOCATION, locationId)
                  .with(LabelDraft.RACK_U, rackU)
                  .with(
                      LabelDraft.RACK_FACE, rackU == null ? null : (face == null ? "front" : face));
          checkDraft(h, d);
          writeDraft(h, code, d, actor);
          Map<String, Object> det = new LinkedHashMap<>();
          det.put("from", l.draftLocationId() == null ? null : l.draftLocationId().toString());
          det.put("to", locationId == null ? null : locationId.toString());
          event(h, code, State.PENDING, State.PENDING, "tagged", null, det, actor.userId());
          return l.draftLocationId();
        });
  }

  private static void writeDraft(Handle h, String code, LabelDraft d, Actor actor) {
    h.createUpdate(
            "UPDATE tag_pool SET draft = :d, draft_location_id = :l,"
                + " draft_updated_at = UTC_TIMESTAMP(6), draft_updated_by = :u WHERE asset_tag = :c")
        .bind("d", d == null ? null : d.json())
        .bind("l", d == null ? null : d.id(LabelDraft.LOCATION))
        .bind("u", actor.userId())
        .bind("c", code)
        .execute();
  }

  /** Loose check (8.2): ids that are given must exist; required fields are not checked. */
  static void checkDraft(Handle h, LabelDraft d) {
    if (d == null) {
      return;
    }
    exists(h, "categories", d, LabelDraft.CATEGORY, "category");
    exists(h, "locations", d, LabelDraft.LOCATION, "location");
    exists(h, "category_types", d, LabelDraft.TYPE, "type");
    if (d.text(LabelDraft.RACK_FACE) != null
        && !Set.of("front", "rear", "both").contains(d.text(LabelDraft.RACK_FACE))) {
      throw new ValidationException(
          "rack_face_invalid", "rack_face", "Rack face: front, rear or both.");
    }
  }

  private static void exists(Handle h, String table, LabelDraft d, String key, String what) {
    if (d.text(key) == null) {
      return;
    }
    UUID id = d.id(key);
    boolean ok =
        id != null
            && h.createQuery("SELECT COUNT(*) FROM " + table + " WHERE id = :i")
                    .bind("i", id)
                    .mapTo(Integer.class)
                    .one()
                > 0;
    if (!ok) {
      throw new ValidationException(
          key + "_invalid", key, "The draft's " + what + " doesn't exist.");
    }
  }

  // ============================================================== fill (5.3)

  /**
   * Fills a label into a new item: {@code fields}/{@code custom}/{@code tags} as for Add Item; the
   * code is the label's. {@code fillAnyway}: a not-printed label is marked printed and filled
   * (5.1). Locks the label row, so a second fill of the same label gets a conflict (7.4).
   */
  public Filled fill(
      Actor actor,
      String code,
      Map<String, ?> fields,
      Map<String, ?> custom,
      Collection<String> tags,
      boolean fillAnyway) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return db.tx(h -> fillIn(h, actor, code, fields, custom, tags, fillAnyway));
  }

  Filled fillIn(
      Handle h,
      Actor actor,
      String code,
      Map<String, ?> fields,
      Map<String, ?> custom,
      Collection<String> tags,
      boolean fillAnyway) {
    Label l =
        find(h, code, true)
            .orElseThrow(() -> new NotFoundException("No label " + code + " has been printed."));
    switch (l.state()) {
      case PENDING -> {}
      case RESERVED -> {
        if (!fillAnyway) {
          throw new ValidationException(
              "label_not_printed",
              "asset_tag",
              code + " isn't recorded as printed. Fill it anyway?");
        }
        printedBy(h, List.of(code), actor);
      }
      case FILLED -> {
        String who =
            h.createQuery(
                    "SELECT CONCAT(COALESCE(u.username, 'Someone'), ' filled ', p.asset_tag,"
                        + " ' as ', i.name) FROM tag_pool p JOIN items i ON i.id = p.claimed_item_id"
                        + " LEFT JOIN app_users u ON u.id = p.filled_by WHERE p.asset_tag = :c")
                .bind("c", code)
                .mapTo(String.class)
                .findOne()
                .orElse(code + " is already filled");
        throw new ConflictException(who + ".");
      }
      default -> throw wrongState(l, "filled");
    }
    Map<String, Object> f = new LinkedHashMap<>(fields == null ? Map.of() : fields);
    f.put("asset_tag", code);
    Item item;
    FILLING.set(true);
    try {
      item =
          new ItemService(db)
              .createIn(
                  h, actor, f, custom == null ? Map.of() : custom, tags == null ? List.of() : tags);
    } finally {
      FILLING.set(false);
    }
    UUID ev = afterClaim(h, actor, code, item.id(), "fill");
    return new Filled(item, code, ev);
  }

  /**
   * Bookkeeping once an item took a label's code (fill, Add Item with a typed pending code, CSV
   * import, old Claim Tag): label state, draft photos, draft note, filled_by, the event. Called by
   * ItemService in the create transaction. Returns the event id.
   */
  static UUID afterClaim(Handle h, Actor actor, String code, UUID itemId, String reason) {
    Label l = find(h, code, false).orElseThrow();
    h.createUpdate(
            "UPDATE items i JOIN tag_pool p ON p.asset_tag = :c SET i.label_state = 'printed',"
                + " i.label_template_id = p.template_id,"
                + " i.label_printed_at = COALESCE(p.last_printed_at, p.printed_at)"
                + " WHERE i.id = :i AND p.printed_at IS NOT NULL")
        .bind("c", code)
        .bind("i", itemId)
        .execute();
    UUID owner = labelOwnerId(code);
    int photos =
        h.createUpdate(
                "UPDATE attachments SET owner_type = 'item', owner_id = :i"
                    + " WHERE owner_type = 'pending_label' AND owner_id = :o")
            .bind("i", itemId)
            .bind("o", owner)
            .execute();
    UUID noteId = null;
    if (l.hasDraft() && l.draft().text(LabelDraft.NOTE) != null) {
      noteId = Ids.newId();
      h.createUpdate(
              "INSERT INTO notes (id, item_id, kind, body, created_by, updated_by)"
                  + " VALUES (:id, :i, 'note', :b, :u, :u)")
          .bind("id", noteId)
          .bind("i", itemId)
          .bind("b", l.draft().text(LabelDraft.NOTE))
          .bind("u", actor.userId())
          .execute();
    }
    h.createUpdate(
            "UPDATE tag_pool SET filled_by = :u, draft = NULL, draft_location_id = NULL"
                + " WHERE asset_tag = :c")
        .bind("u", actor.userId())
        .bind("c", code)
        .execute();
    Map<String, Object> d = new LinkedHashMap<>();
    if (l.hasDraft()) {
      d.put("draft", l.draft().json());
    }
    if (noteId != null) {
      d.put("note_id", noteId.toString());
    }
    d.put("photos", photos);
    return event(
        h,
        code,
        l.state() == State.FILLED ? State.PENDING : l.state(),
        State.FILLED,
        reason,
        itemId,
        d,
        actor.userId());
  }

  /** True while a fill runs (ItemService lets a not-printed label through only then). */
  static boolean filling() {
    return FILLING.get();
  }

  /** The attachments owner id of a label's draft photos (8.1): stable per code. */
  public static UUID labelOwnerId(String code) {
    return UUID.nameUUIDFromBytes(
        ("pending_label:" + code).getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  // ============================================================== undo fill (7.5)

  /**
   * Why the item can't be un-filled, or empty when it is still "untouched" (7.5): no new notes,
   * photos, links, children, loans, stock or status changes, moves, or edits by another user
   * (same-user edits within 10 minutes are part of filling).
   */
  public Optional<String> touched(String code) {
    return db.jdbi().withHandle(h -> touched(h, code));
  }

  static Optional<String> touched(Handle h, String code) {
    Label l =
        find(h, code, false).orElseThrow(() -> new NotFoundException("No label " + code + "."));
    if (l.state() != State.FILLED || l.filledItemId() == null) {
      return Optional.of(code + " isn't filled.");
    }
    UUID item = l.filledItemId();
    Map<String, Object> fill = lastFill(h, code);
    Instant at = (Instant) fill.get("at");
    UUID by = (UUID) fill.get("by");
    String fillNote = (String) fill.get("note_id");
    List<String> what = new ArrayList<>();
    count(
        h,
        what,
        "note",
        "SELECT COUNT(*) FROM notes WHERE item_id = :i AND deleted_at IS NULL"
            + (fillNote == null
                ? ""
                : " AND id <> UUID_TO_BIN('" + UUID.fromString(fillNote) + "')"),
        item);
    count(
        h,
        what,
        "photo",
        "SELECT COUNT(*) FROM attachments WHERE owner_type = 'item' AND owner_id = :i"
            + " AND created_at > :at",
        item,
        at);
    count(
        h,
        what,
        "link",
        "SELECT COUNT(*) FROM item_links WHERE a_item_id = :i OR b_item_id = :i",
        item);
    count(h, what, "child", "SELECT COUNT(*) FROM items WHERE parent_id = :i", item);
    count(h, what, "loan", "SELECT COUNT(*) FROM loans WHERE item_id = :i", item);
    count(h, what, "stock change", "SELECT COUNT(*) FROM stock_movements WHERE item_id = :i", item);
    count(h, what, "connection", "SELECT COUNT(*) FROM connections WHERE cable_item_id = :i", item);
    count(h, what, "purchase", "SELECT COUNT(*) FROM purchase_lines WHERE item_id = :i", item);
    count(
        h,
        what,
        "maintenance log",
        "SELECT COUNT(*) FROM maintenance_logs WHERE item_id = :i",
        item);
    List<Map<String, Object>> ev =
        h.createQuery(
                "SELECT action, actor_id, occurred_at FROM history_events"
                    + " WHERE entity_type = 'item' AND entity_id = :i AND action <> 'create'")
            .bind("i", item)
            .map(
                (rs, ctx) -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  m.put("action", rs.getString("action"));
                  m.put("by", uuid(rs, "actor_id"));
                  m.put("at", instant(rs, "occurred_at"));
                  return m;
                })
            .list();
    int moves = 0;
    int other = 0;
    for (Map<String, Object> e : ev) {
      String a = (String) e.get("action");
      boolean sameUserEdit =
          "update".equals(a)
              && by != null
              && by.equals(e.get("by"))
              && at != null
              && !((Instant) e.get("at")).isAfter(at.plus(SAME_USER_EDITS));
      if (sameUserEdit || "print".equals(a)) {
        continue;
      }
      if ("move".equals(a)) {
        moves++;
      } else {
        other++;
      }
    }
    if (moves > 0) {
      what.add(moves + (moves == 1 ? " move" : " moves"));
    }
    if (other > 0) {
      what.add(other + (other == 1 ? " change" : " changes"));
    }
    if (what.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        code
            + " has been used since it was filled ("
            + String.join(", ", what)
            + "). Use Reassign or Retire instead.");
  }

  private static void count(Handle h, List<String> what, String noun, String sql, UUID item) {
    count(h, what, noun, sql, item, null);
  }

  private static void count(
      Handle h, List<String> what, String noun, String sql, UUID item, Instant at) {
    Query q = h.createQuery(sql).bind("i", item);
    if (at != null) {
      q.bind("at", at);
    }
    int n;
    try {
      n = q.mapTo(Integer.class).one();
    } catch (org.jdbi.v3.core.statement.UnableToExecuteStatementException e) {
      return; // table or column missing in this schema: nothing to count
    }
    if (n > 0) {
      what.add(n + " " + noun + (n == 1 ? "" : "s"));
    }
  }

  private static Map<String, Object> lastFill(Handle h, String code) {
    return h.createQuery(
            "SELECT occurred_at, actor_id, detail FROM tag_pool_events WHERE asset_tag = :c"
                + " AND to_state = 'filled' ORDER BY occurred_at DESC LIMIT 1")
        .bind("c", code)
        .map(
            (rs, ctx) -> {
              Map<String, Object> m = new LinkedHashMap<>();
              m.put("at", instant(rs, "occurred_at"));
              m.put("by", uuid(rs, "actor_id"));
              String det = rs.getString("detail");
              try {
                var n = det == null ? null : JSON.readTree(det);
                m.put(
                    "draft", n == null || !n.hasNonNull("draft") ? null : n.get("draft").asText());
                m.put(
                    "note_id",
                    n == null || !n.hasNonNull("note_id") ? null : n.get("note_id").asText());
              } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                m.put("draft", null);
                m.put("note_id", null);
              }
              return m;
            })
        .findOne()
        .orElseGet(
            () -> {
              Map<String, Object> m = new LinkedHashMap<>();
              m.put("at", null);
              m.put("by", null);
              m.put("draft", null);
              m.put("note_id", null);
              return m;
            });
  }

  /** True when {@code actor} may undo this fill: who filled it within 24 h, or an admin. */
  public boolean mayUndo(Actor actor, Label l) {
    if (actor.role() == Role.ADMIN) {
      return true;
    }
    return Permissions.allowed(actor.role(), Action.EDIT_ITEMS)
        && actor.userId().equals(l.filledBy())
        && l.filledAt() != null
        && Duration.between(l.filledAt(), Instant.now()).compareTo(UNDO_WINDOW) <= 0;
  }

  /**
   * Undo fill (7.5): the item's data goes back into the draft, photos move back, the item is
   * removed for good, the label is pending again. Refused once the item was used.
   */
  public Label undoFill(Actor actor, String code) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    return db.tx(
        h -> {
          Label l = require(h, code);
          if (l.state() != State.FILLED || l.filledItemId() == null) {
            throw wrongState(l, "un-filled");
          }
          if (!mayUndo(actor, l)) {
            throw new PermissionDeniedException(
                "Only who filled it (within 24 hours) or an admin can undo this fill.");
          }
          UUID item = l.filledItemId();
          h.createQuery("SELECT id FROM items WHERE id = :i FOR UPDATE")
              .bind("i", item)
              .mapTo(UUID.class)
              .findOne();
          Optional<String> why = touched(h, code);
          if (why.isPresent()) {
            throw new ValidationException("item_used", "asset_tag", why.get());
          }
          Map<String, Object> fill = lastFill(h, code);
          LabelDraft draft = LabelDraft.parse((String) fill.get("draft"));
          draft =
              (draft == null ? LabelDraft.empty() : draft)
                  .merge(draftFromItem(h, item, (String) fill.get("note_id")));
          String name =
              h.createQuery("SELECT name FROM items WHERE id = :i")
                  .bind("i", item)
                  .mapTo(String.class)
                  .one();
          h.createUpdate(
                  "UPDATE attachments SET owner_type = 'pending_label', owner_id = :o"
                      + " WHERE owner_type = 'item' AND owner_id = :i")
              .bind("o", labelOwnerId(code))
              .bind("i", item)
              .execute();
          h.createUpdate(
                  "UPDATE tag_pool SET claimed_item_id = NULL, claimed_at = NULL, filled_by = NULL WHERE asset_tag = :c")
              .bind("c", code)
              .execute();
          for (String sql :
              List.of(
                  "DELETE FROM notes WHERE item_id = :i",
                  "DELETE FROM asset_tag_history WHERE item_id = :i",
                  "DELETE FROM history_events WHERE entity_type = 'item' AND entity_id = :i",
                  "DELETE FROM items WHERE id = :i")) {
            h.createUpdate(sql).bind("i", item).execute();
          }
          writeDraft(h, code, draft.isEmpty() ? null : draft, actor);
          Map<String, Object> d = new LinkedHashMap<>();
          d.put("item_name", name);
          event(h, code, State.FILLED, State.PENDING, "undo_fill", item, d, actor.userId());
          Map<String, Object> ch = new LinkedHashMap<>();
          ch.put("asset_tag", code);
          ch.put("item_name", name);
          h.createUpdate(
                  "INSERT INTO history_events (id, entity_type, entity_id, action, changes, actor_id, source)"
                      + " VALUES (:id, 'label', :e, 'fill_undone', :c, :a, 'desktop')")
              .bind("id", Ids.newId())
              .bind("e", labelOwnerId(code))
              .bind("c", json(ch))
              .bind("a", actor.userId())
              .execute();
          return find(h, code, false).orElseThrow();
        });
  }

  private static LabelDraft draftFromItem(Handle h, UUID item, String fillNoteId) {
    Map<String, Object> v =
        h.createQuery(
                "SELECT i.name, i.category_id, i.location_id, i.rack_u_start, i.rack_face, i.model,"
                    + " i.serial_number, i.custom, m.name AS mfr FROM items i"
                    + " LEFT JOIN manufacturers m ON m.id = i.manufacturer_id WHERE i.id = :i")
            .bind("i", item)
            .map(
                (rs, ctx) -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  m.put(LabelDraft.NAME, rs.getString("name"));
                  UUID cat = uuid(rs, "category_id");
                  m.put(LabelDraft.CATEGORY, cat == null ? null : cat.toString());
                  UUID loc = uuid(rs, "location_id");
                  m.put(LabelDraft.LOCATION, loc == null ? null : loc.toString());
                  int u = rs.getInt("rack_u_start");
                  m.put(LabelDraft.RACK_U, rs.wasNull() ? null : u);
                  m.put(
                      LabelDraft.RACK_FACE,
                      rs.getObject("rack_u_start") == null ? null : rs.getString("rack_face"));
                  m.put(LabelDraft.MODEL, rs.getString("model"));
                  m.put(LabelDraft.SERIAL, rs.getString("serial_number"));
                  m.put(LabelDraft.MANUFACTURER, rs.getString("mfr"));
                  try {
                    String c = rs.getString("custom");
                    Map<?, ?> cm = c == null ? Map.of() : JSON.readValue(c, Map.class);
                    m.put(LabelDraft.CUSTOM, cm.isEmpty() ? null : cm);
                  } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                    m.put(LabelDraft.CUSTOM, null);
                  }
                  return m;
                })
            .one();
    UUID type =
        h.createQuery("SELECT type_id FROM item_types WHERE item_id = :i LIMIT 1")
            .bind("i", item)
            .map((rs, ctx) -> uuid(rs, "type_id"))
            .findOne()
            .orElse(null);
    v.put(LabelDraft.TYPE, type == null ? null : type.toString());
    String note =
        h.createQuery(
                "SELECT body FROM notes WHERE item_id = :i AND deleted_at IS NULL ORDER BY created_at LIMIT 1")
            .bind("i", item)
            .mapTo(String.class)
            .findOne()
            .orElse(null);
    v.put(LabelDraft.NOTE, fillNoteId == null ? null : note);
    return LabelDraft.of(v);
  }

  // ============================================================== helpers

  private static final String COLS =
      "p.*, b.note AS batch_note, b.created_at AS batch_created_at, l.code AS draft_loc_code,"
          + " i.name AS filled_item_name";

  private static final String SELECT =
      "SELECT " + COLS + " FROM " + dev.homelabinv.core.filter.PendingLabelFields.FROM;

  private static Label label(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new Label(
        rs.getString("asset_tag"),
        State.of(rs.getString("state")),
        uuid(rs, "batch_id"),
        rs.getString("batch_note"),
        instant(rs, "batch_created_at"),
        LabelDraft.parse(rs.getString("draft")),
        uuid(rs, "draft_location_id"),
        rs.getString("draft_loc_code"),
        instant(rs, "draft_updated_at"),
        uuid(rs, "template_id"),
        uuid(rs, "printer_id"),
        instant(rs, "printed_at"),
        instant(rs, "last_printed_at"),
        rs.getInt("print_count"),
        uuid(rs, "claimed_item_id"),
        rs.getString("filled_item_name"),
        instant(rs, "claimed_at"),
        uuid(rs, "filled_by"),
        rs.getString("voided_reason"),
        rs.getString("voided_note"),
        instant(rs, "voided_at"),
        uuid(rs, "returned_from_item_id"),
        instant(rs, "created_at"));
  }

  private static Event event(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new Event(
        uuid(rs, "id"),
        rs.getString("asset_tag"),
        rs.getString("from_state"),
        rs.getString("to_state"),
        rs.getString("reason"),
        uuid(rs, "item_id"),
        rs.getString("detail"),
        uuid(rs, "actor_id"),
        rs.getString("username"),
        instant(rs, "occurred_at"));
  }

  /** Writes one row of the label's history; returns its id. Used by TagService too. */
  public static UUID event(
      Handle h,
      String code,
      State from,
      State to,
      String reason,
      UUID itemId,
      Map<String, Object> detail,
      UUID actor) {
    UUID id = Ids.newId();
    h.createUpdate(
            "INSERT INTO tag_pool_events (id, asset_tag, from_state, to_state, reason, item_id,"
                + " detail, actor_id, occurred_at) VALUES (:id, :c, :f, :t, :r, :i, :d, :a, UTC_TIMESTAMP(6))")
        .bind("id", id)
        .bind("c", code)
        .bind("f", from == null ? null : from.db())
        .bind("t", to.db())
        .bind("r", reason)
        .bind("i", itemId)
        .bind("d", detail == null || detail.isEmpty() ? null : json(detail))
        .bind("a", actor)
        .execute();
    return id;
  }

  private static String json(Object o) {
    try {
      return JSON.writeValueAsString(o);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Label require(Handle h, String code) {
    return find(h, code, true).orElseThrow(() -> new NotFoundException("No label " + code + "."));
  }

  private static ValidationException wrongState(Label l, String verb) {
    String why =
        switch (l.state()) {
          case FILLED ->
              l.code()
                  + " is already filled"
                  + (l.filledItemName() == null ? "" : " (" + l.filledItemName() + ")");
          case VOIDED ->
              l.code()
                  + " was thrown away"
                  + (l.voidedReason() == null ? "" : " (" + l.voidedReason() + ")");
          case RETIRED -> l.code() + " is retired";
          case RESERVED -> l.code() + " isn't printed yet";
          case PENDING -> l.code() + " is waiting to be filled";
        };
    return new ValidationException(
        "label_state", "asset_tag", why + ", so it can't be " + verb + ".");
  }

  static int settingInt(Handle h, String key, int def) {
    try {
      return Integer.parseInt(SettingsService.getString(h, key, String.valueOf(def)).trim());
    } catch (NumberFormatException e) {
      return def;
    }
  }

  private static String blank(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }

  private static UUID uuid(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
    byte[] b = rs.getBytes(col);
    return b == null ? null : dev.homelabinv.core.repo.mapper.UuidArgumentFactory.fromBytes(b);
  }

  private static Instant instant(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
    java.sql.Timestamp t = rs.getTimestamp(col);
    return t == null ? null : t.toInstant();
  }
}
