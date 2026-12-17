package dev.homelabinv.desktop.frame;

import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.desktop.filter.FilterBar;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * FILTERS.md 7.3: Back / Forward include filter changes on a list, so Back undoes the last filter
 * change. Each committed change of a list's chips (not every keystroke: {@link
 * FilterBar#onBaseChange}) becomes a history step on {@link Navigator}; Back reopens the screen
 * with the filter before (a {@link FilterSpec} argument), or the view it was opened with.
 *
 * <p>Opening a place (go, Back, Forward) also changes the filter, sometimes twice (Clear, then the
 * typed filter's chips): the first change after a place with an argument is shown, and any within
 * {@link #SETTLE_MS} of showing it, are the place opening and don't add steps.
 */
public final class FilterHistory {
  /** Changes this soon after a place was shown belong to opening it. */
  public static final long SETTLE_MS = 1000;

  private final Navigator nav;
  private final LongSupplier clock;
  private final Map<String, FilterSpec> last = new HashMap<>();
  private int settledShow = -1;

  public FilterHistory(Navigator nav) {
    this(nav, System::currentTimeMillis);
  }

  /** Tests: a fake clock (compared with {@link Navigator#shownAt}). */
  FilterHistory(Navigator nav, LongSupplier clock) {
    this.nav = nav;
    this.clock = clock;
  }

  /** Follows {@code bar}, the list of the screen {@code screenId}. */
  public void watch(String screenId, FilterBar bar) {
    bar.onBaseChange(spec -> changed(screenId, spec));
  }

  /** The chips of {@code screenId}'s list are now {@code spec}. EDT. */
  void changed(String screenId, FilterSpec spec) {
    Navigator.Place cur = nav.current();
    // only the screen's own list (not a second list on a tab: its filter would open on the first)
    if (cur == null || !screenId.equals(cur.screen()) || !screenId.equals(spec.screen())) {
      return;
    }
    FilterSpec before = last.put(screenId, spec);
    if (before == null || before.equals(spec)) {
      settledShow = nav.shows();
      return; // the list's first filter (restored at start), or nothing changed
    }
    // the place's argument (a view, a filter, typed text) is applied when it is shown: the first
    // change after that is opening it, unless the argument is the filter the list already had
    // (Back from an item: nothing to apply, so the next change is the user's)
    boolean fresh = nav.shows() != settledShow;
    Object arg = cur.arg();
    boolean opening =
        clock.getAsLong() - nav.shownAt() < SETTLE_MS
            || fresh && arg != null && !arg.equals(before);
    settledShow = nav.shows();
    if (opening) {
      return;
    }
    Navigator.Place was =
        arg instanceof ViewService.View ? cur : new Navigator.Place(screenId, before);
    nav.record(was, new Navigator.Place(screenId, spec));
  }
}
