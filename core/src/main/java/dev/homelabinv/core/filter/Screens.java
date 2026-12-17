package dev.homelabinv.core.filter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.jdbi.v3.core.Handle;

/**
 * Registry of registries (FILTERS.md 7, 8.2): screen key → its fields and query. Items keeps its
 * own query ({@code SearchService}); every other list is a {@link ListScreen}. Views, preferences,
 * the CLI and the desktop find a screen's fields here.
 */
public final class Screens {
  private Screens() {}

  public static final String ITEMS = "items";

  private static final Map<String, ListScreen> LISTS = build();

  private static Map<String, ListScreen> build() {
    Map<String, ListScreen> m = new LinkedHashMap<>();
    for (ListScreen s :
        List.of(
            LocationFields.SCREEN,
            PendingLabelFields.SCREEN,
            BatchFields.SCREEN,
            ActivityFields.SCREEN,
            AuditFields.SCREEN,
            LoanFields.SCREEN,
            LabelJobFields.SCREEN,
            CategoryFields.SCREEN,
            UserFields.SCREEN)) {
      m.put(s.key(), s);
    }
    return Collections.unmodifiableMap(m);
  }

  /** Every screen key with a filter: items first. */
  public static List<String> keys() {
    List<String> k = new ArrayList<>();
    k.add(ITEMS);
    k.addAll(LISTS.keySet());
    return k;
  }

  /** The list screens other than Items. */
  public static List<ListScreen> lists() {
    return List.copyOf(LISTS.values());
  }

  /** A list screen by key (also accepts the CLI spellings "pending-labels", "pending_labels"). */
  public static Optional<ListScreen> list(String key) {
    if (key == null) {
      return Optional.empty();
    }
    ListScreen s = LISTS.get(key);
    if (s != null) {
      return Optional.of(s);
    }
    String n = norm(key);
    return LISTS.values().stream().filter(x -> norm(x.key()).equals(n)).findFirst();
  }

  /** The canonical key for a typed screen name, or empty if there is no such screen. */
  public static Optional<String> key(String typed) {
    if (typed == null || norm(typed).equals(ITEMS)) {
      return Optional.of(ITEMS);
    }
    return list(typed).map(ListScreen::key);
  }

  private static String norm(String k) {
    return k.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
  }

  /** The fields of {@code screen} (custom fields included for Items). Unknown: refused. */
  public static FieldRegistry registry(Handle h, String screen) {
    if (screen == null || ITEMS.equals(screen)) {
      return ItemFields.registry(h);
    }
    return list(screen)
        .orElseThrow(() -> new FilterException("No list called '" + screen + "'."))
        .registry(h);
  }

  /** The fields without a database (fixed choices only): syntax checks and tests. */
  public static FieldRegistry builtInRegistry(String screen) {
    if (screen == null || ITEMS.equals(screen)) {
      return ItemFields.builtInRegistry();
    }
    return list(screen)
        .orElseThrow(() -> new FilterException("No list called '" + screen + "'."))
        .registry(null);
  }

  /** Default quick chips of a screen (2.4). */
  public static List<String> quickChips(String screen) {
    return list(screen)
        .map(ListScreen::quickChips)
        .orElse(
            List.of(
                "category",
                "status",
                "condition",
                "location",
                "has_label",
                "checked_out",
                "warranty_end"));
  }
}
