package dev.homelabinv.desktop.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.filter.FieldRegistry;
import dev.homelabinv.core.filter.FilterSpec;
import dev.homelabinv.core.filter.ListFilterService;
import dev.homelabinv.core.filter.ListScreen;
import dev.homelabinv.core.filter.Screens;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.HTable;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.swing.table.TableColumnModel;

/**
 * The filter bar of a list other than Items (FILTERS.md 7.1), with what Items does around it: the
 * views (5), the last filter, sort and columns per user (7.3), the count line. The screen keeps its
 * own rows and table; it reloads when the filter changes ({@code reload}) and asks {@link #keys}
 * which rows match, in the filter's sort order. All methods on the EDT.
 */
public final class ListFilter implements FilterHost {
  private static final ObjectMapper JSON = new ObjectMapper();

  private final AppContext ctx;
  private final ListScreen list;
  private final FieldRegistry registry;
  private final FilterBar bar;
  private final Runnable reload;
  private HTable table;
  private String sort;
  private ViewService.View openView;
  private boolean restored;
  private String lastSaved;
  private int count;

  /**
   * @param screen the screen key (a {@link ListScreen})
   * @param example the example filter shown in the empty field
   * @param reload reloads the screen's rows (the filter changed)
   */
  public ListFilter(AppContext ctx, String screen, String example, Runnable reload) {
    this.ctx = ctx;
    this.list =
        Screens.list(screen)
            .orElseThrow(() -> new IllegalArgumentException("No list screen " + screen));
    this.registry = list.registry(null);
    this.reload = reload;
    this.bar = new FilterBar(ctx, this, list.noun(), spec -> reload.run());
    bar.setExample(example);
    bar.loadQuick();
  }

  public FilterBar bar() {
    return bar;
  }

  /** The table whose shown columns a view keeps (5.2); optional. */
  public void table(HTable t) {
    this.table = t;
  }

  // ------------------------------------------------------------------ opening

  /**
   * Handles a screen's {@code open(arg)}: null (keep the filter; the first time restore the last
   * one, 7.3), a {@link ViewService.View}, a {@link FilterSpec} or filter text. Returns false for
   * other arguments (the screen handles those itself).
   */
  public boolean open(Object arg) {
    if (arg == null) {
      if (!restored) {
        restored = true;
        restoreLast();
      } else {
        reload.run();
      }
      return true;
    }
    if (arg instanceof ViewService.View v) {
      restored = true;
      openView(v);
      return true;
    }
    if (arg instanceof FilterSpec s) {
      restored = true;
      leaveView();
      bar.setSpec(s);
      return true;
    }
    if (arg instanceof String s) {
      restored = true;
      leaveView();
      bar.clearAll();
      if (!s.isBlank()) {
        bar.typeAndCommit(s);
      }
      return true;
    }
    return false;
  }

  /** Replaces the chips with {@code spec}, leaving any open view (Show Batch, Tagged at, …). */
  public void show(FilterSpec spec) {
    restored = true;
    leaveView();
    bar.setSpec(spec);
  }

  private void leaveView() {
    openView = null;
    bar.setOpenSpec(null);
  }

  // ------------------------------------------------------------------ querying

  /** The matching row keys in sort order. Call off the EDT with values read on the EDT. */
  public static List<Object> keys(
      AppContext ctx, String screen, FilterSpec spec, String sort, int limit) {
    return new ListFilterService(ctx.db()).keys(screen, spec, sort, limit);
  }

  private final java.util.concurrent.atomic.AtomicReference<dev.homelabinv.core.db.QueryCancel>
      running = new java.util.concurrent.atomic.AtomicReference<>();

  /**
   * {@link #keys} for this list that first cancels its previous query if still running (FILTERS
   * 8.6: a newer filter cancels the running statement). Call off the EDT.
   */
  public List<Object> latestKeys(FilterSpec spec, String sort, int limit) {
    dev.homelabinv.core.db.QueryCancel q = new dev.homelabinv.core.db.QueryCancel();
    dev.homelabinv.core.db.QueryCancel old = running.getAndSet(q);
    if (old != null) {
      old.cancel();
    }
    try {
      return q.run(() -> keys(ctx, list.key(), spec, sort, limit));
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    } finally {
      running.compareAndSet(q, null);
    }
  }

  /** Called by the screen after a load: the count line, "● Modified", the remembered state. */
  public void loaded(int shown, int all) {
    count = shown;
    bar.showCount(shown, all, sortText());
    bar.refreshModified();
    saveLast();
  }

  /** The load failed: no count; errors other than a typing problem are shown. */
  public void failed(Throwable e) {
    if (dev.homelabinv.core.db.QueryCancel.isCancel(e)) {
      return; // replaced by a newer load
    }
    bar.showCount(0, -1, null);
    if (!(e instanceof dev.homelabinv.core.filter.FilterException)) {
      ErrorDialog.show(bar, e);
    }
  }

  String sortText() {
    String s = sort();
    boolean desc = s.startsWith("-");
    String k = desc ? s.substring(1) : s;
    return registry.byKey(k).map(f -> f.label() + (desc ? " ↓" : " ↑")).orElse("");
  }

  // ------------------------------------------------------------------ last state (7.3)

  private String stateJson() {
    var o = JSON.createObjectNode();
    o.put("spec", bar.base().json());
    o.put("text", bar.textField().getText());
    o.put("sort", sort());
    List<String> cols = columns();
    if (cols != null) {
      var a = o.putArray("columns");
      cols.forEach(a::add);
    }
    if (openView != null) {
      o.put("view", openView.id().toString());
    }
    return o.toString();
  }

  private void saveLast() {
    if (!restored) {
      return;
    }
    String json = stateJson();
    if (json.equals(lastSaved)) {
      return;
    }
    lastSaved = json;
    Background.run(
        () -> {
          new ViewService(ctx.db()).saveLastState(ctx.actor(), list.key(), json);
          return null;
        },
        x -> {},
        e -> {});
  }

  /** The last state, or the default view when there is none (5.2), or the empty filter. */
  private void restoreLast() {
    Background.run(
        () -> {
          ViewService vs = new ViewService(ctx.db());
          var st = vs.lastState(ctx.actor(), list.key());
          if (st.isPresent() && !st.get().isBlank() && !st.get().equals("{}")) {
            return (Object)
                new java.util.AbstractMap.SimpleImmutableEntry<>(
                    st.get(), LastView.find(vs, ctx.actor(), st.get()));
          }
          return vs.defaultView(ctx.actor(), list.key()).orElse(null);
        },
        r -> {
          if (r instanceof ViewService.View v) {
            openView(v);
            return;
          }
          LastView lv = null;
          if (r instanceof java.util.Map.Entry<?, ?> e) {
            r = e.getKey();
            lv = (LastView) e.getValue();
          }
          FilterSpec spec = FilterSpec.empty(list.key());
          String text = "";
          if (r instanceof String json) {
            try {
              var o = JSON.readTree(json);
              if (o.hasNonNull("spec")) {
                spec = FilterSpec.parse(o.get("spec").asText());
              }
              text = o.path("text").asText("");
              if (o.hasNonNull("sort") && sortable(o.get("sort").asText())) {
                sort = o.get("sort").asText();
              }
              if (o.path("columns").isArray()) {
                List<String> cols = new ArrayList<>();
                o.get("columns").forEach(c -> cols.add(c.asText()));
                showColumns(cols);
              }
              lastSaved = json;
            } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
              spec = FilterSpec.empty(list.key());
            }
          }
          leaveView();
          bar.setSpec(spec);
          if (lv != null) { // the view that was open, perhaps changed since (7.3)
            openView = lv.view();
            bar.setOpenSpec(lv.spec());
          }
          if (!text.isBlank()) {
            bar.textField().setText(text);
            bar.recompute();
          }
        },
        e -> bar.setSpec(FilterSpec.empty(list.key())));
  }

  private boolean sortable(String s) {
    return dev.homelabinv.core.filter.ListQuery.sortable(registry, s);
  }

  // ------------------------------------------------------------------ FilterHost

  @Override
  public String screen() {
    return list.key();
  }

  @Override
  public FieldRegistry registry() {
    return registry;
  }

  @Override
  public FilterSpec spec() {
    return bar.spec();
  }

  @Override
  public void setSpec(FilterSpec spec) {
    bar.setSpec(spec);
  }

  @Override
  public String sort() {
    return sort == null ? list.defaultSort() : sort;
  }

  @Override
  public void setSort(String s) {
    String next = s == null || s.isBlank() || !sortable(s) ? null : s;
    if (!Objects.equals(next, sort)) {
      sort = next;
      reload.run();
    }
  }

  /** Shown column titles in view order, or null without a table. */
  @Override
  public List<String> columns() {
    if (table == null) {
      return null;
    }
    List<String> out = new ArrayList<>();
    TableColumnModel cm = table.getColumnModel();
    for (int v = 0; v < cm.getColumnCount(); v++) {
      out.add(table.getModel().getColumnName(cm.getColumn(v).getModelIndex()));
    }
    return out;
  }

  @Override
  public void setColumns(List<String> columns) {
    showColumns(columns);
  }

  /** Shows exactly the named columns (unknown names are ignored; never none). */
  private void showColumns(List<String> names) {
    if (table == null || names == null || names.isEmpty()) {
      return;
    }
    table.resetColumns();
    var m = table.getModel();
    boolean any = false;
    for (int i = 0; i < m.getColumnCount(); i++) {
      any |= names.contains(m.getColumnName(i));
    }
    if (!any) {
      return;
    }
    for (int i = 0; i < m.getColumnCount(); i++) {
      if (!names.contains(m.getColumnName(i))) {
        table.setColumnShown(i, false);
      }
    }
  }

  @Override
  public ViewService.View openView() {
    return openView;
  }

  @Override
  public void openView(ViewService.View v) {
    openView = v;
    if (v == null) {
      bar.setOpenSpec(null);
      bar.clearAll();
      return;
    }
    if (v.columns() != null && !v.columns().isEmpty()) {
      showColumns(v.columns());
    }
    if (v.sort() != null && !v.sort().isBlank() && sortable(v.sort())) {
      sort = v.sort();
    }
    ViewService vs = new ViewService(ctx.db());
    LastView.used(ctx, v);
    Background.run(
        () -> vs.spec(v),
        spec -> {
          bar.setSpec(spec);
          bar.setOpenSpec(spec);
        },
        e -> ErrorDialog.show(bar, e));
  }

  @Override
  public int count() {
    return count;
  }

  /** For screens that show a view's name: the open view's, or null. */
  public String viewName() {
    return openView == null ? null : openView.name();
  }
}
