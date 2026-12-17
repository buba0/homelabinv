package dev.homelabinv.desktop.views;

import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.util.Background;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/**
 * Live counts of saved views (FILTERS.md 5.3, 8.6), counted off the EDT. A view is counted at most
 * once every 10 s; one whose count took over 500 ms shows "…" and is not counted again
 * automatically, only when asked with {@code force} (after it was saved, or Refresh Count in the
 * sidebar or the Views menu); a count asked for shows its number even when it was slow.
 */
public final class ViewCounts {
  /** One cache per user and database: the sidebar and every Views menu share it. */
  private static final Map<String, ViewCounts> SHARED = new HashMap<>();

  /** The counts of {@code ctx}'s user. EDT. */
  public static ViewCounts shared(AppContext ctx) {
    String key = System.identityHashCode(ctx.db()) + "/" + ctx.actor().userId();
    return SHARED.computeIfAbsent(key, k -> new ViewCounts(ctx));
  }

  /** Minimum time between two automatic counts of one view. */
  public static final long MIN_INTERVAL_MS = 10_000;

  /** A count slower than this shows "…" and stops refreshing by itself. */
  public static final long SLOW_MS = 500;

  /**
   * What a badge shows: a number, or "…" while loading or when slow. {@code asked}: counted because
   * the user asked (Refresh Count), so the number shows even when it was slow.
   */
  public record Count(Integer value, boolean slow, boolean asked) {
    public Count(Integer value, boolean slow) {
      this(value, slow, false);
    }

    public String text() {
      return value == null || slow && !asked ? "…" : value > 999 ? "999+" : String.valueOf(value);
    }
  }

  private final AppContext ctx;
  private final Map<UUID, Long> last = new HashMap<>();
  private final Map<UUID, Count> counts = new HashMap<>();
  private final Set<UUID> running = new HashSet<>();
  private LongSupplier clock = System::currentTimeMillis;
  private long slowMs = SLOW_MS;

  public ViewCounts(AppContext ctx) {
    this.ctx = ctx;
  }

  /** Tests: a fake clock and slow threshold. */
  void testing(LongSupplier clock, long slowMs) {
    this.clock = clock;
    this.slowMs = slowMs;
  }

  /** The last known count of a view, or null if never counted. EDT. */
  public Count get(UUID viewId) {
    return counts.get(viewId);
  }

  /**
   * Counts {@code views} (only those of screens that can be counted) that are due, then calls
   * {@code done} on the EDT for each one. {@code force} ignores the 10 s and slow rules.
   */
  public void refresh(List<View> views, boolean force, BiConsumer<View, Count> done) {
    long now = clock.getAsLong();
    for (View v : views) {
      if (!countable(v) || running.contains(v.id())) {
        continue;
      }
      Count c = counts.get(v.id());
      Long at = last.get(v.id());
      if (!force && c != null && (c.slow() || at != null && now - at < MIN_INTERVAL_MS)) {
        continue;
      }
      running.add(v.id());
      last.put(v.id(), now);
      Background.run(
          () -> {
            long t0 = System.nanoTime();
            ViewService vs = new ViewService(ctx.db());
            int n = count(ctx, v.screen(), vs.spec(v));
            long ms = (System.nanoTime() - t0) / 1_000_000;
            return new Count(n, ms > slowMs, force);
          },
          c2 -> {
            running.remove(v.id());
            counts.put(v.id(), c2);
            done.accept(v, c2);
          },
          e -> {
            running.remove(v.id());
            Count err = new Count(null, true);
            counts.put(v.id(), err);
            done.accept(v, err);
          });
    }
  }

  /** Whether a view's last count was slow ("…" until refreshed by hand). EDT. */
  public boolean slow(UUID viewId) {
    Count c = counts.get(viewId);
    return c != null && c.slow();
  }

  /** Forgets a view's count (it was saved or deleted). */
  public void forget(UUID viewId) {
    counts.remove(viewId);
    last.remove(viewId);
  }

  /** Views of every screen with a filter are counted (FILTERS 7.1); unknown screens aren't. */
  public static boolean countable(View v) {
    return dev.homelabinv.core.filter.Screens.key(v.screen())
        .filter(k -> k.equals(v.screen()))
        .isPresent();
  }

  /**
   * The per-screen count: Items through its search, the other lists through their own query (the
   * same one their screen uses, so a badge matches the list).
   */
  public static int count(AppContext ctx, String screen, dev.homelabinv.core.filter.FilterSpec s) {
    return new dev.homelabinv.core.filter.ListFilterService(ctx.db()).count(screen, s);
  }
}
