package dev.homelabinv.core.label;

import dev.homelabinv.core.util.Bytes;
import io.pebbletemplates.pebble.PebbleEngine;
import io.pebbletemplates.pebble.extension.AbstractExtension;
import io.pebbletemplates.pebble.extension.Filter;
import io.pebbletemplates.pebble.loader.StringLoader;
import io.pebbletemplates.pebble.template.EvaluationContext;
import io.pebbletemplates.pebble.template.PebbleTemplate;
import java.io.IOException;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pebble placeholders for label text (SPEC 6.4): autoescape off, missing values render empty; extra
 * filters {@code bytes} and {@code last(n)}.
 */
public final class Placeholders {
  private static final PebbleEngine ENGINE =
      new PebbleEngine.Builder()
          .loader(new StringLoader())
          .autoEscaping(false)
          .strictVariables(false)
          .newLineTrimming(false)
          .extension(new Ext())
          .build();
  private static final Map<String, PebbleTemplate> CACHE = new ConcurrentHashMap<>();

  private Placeholders() {}

  public static String render(String template, Map<String, Object> context) {
    if (template == null || template.isEmpty()) {
      return "";
    }
    if (!template.contains("{{") && !template.contains("{%")) {
      return template;
    }
    PebbleTemplate t = CACHE.computeIfAbsent(template, ENGINE::getTemplate);
    StringWriter w = new StringWriter();
    try {
      t.evaluate(w, context);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return w.toString().strip();
  }

  /** Value of a dotted name such as {@code custom.zfs_pool} for the {@code if} key. */
  public static String value(String dotted, Map<String, Object> context) {
    return render("{{ " + dotted + " }}", context);
  }

  /** The custom filters. */
  static final class Ext extends AbstractExtension {
    @Override
    public Map<String, Filter> getFilters() {
      return Map.of("bytes", new BytesFilter(), "last", new LastFilter());
    }
  }

  /** 8001563222016 → "8 TB". */
  static final class BytesFilter implements Filter {
    @Override
    public List<String> getArgumentNames() {
      return List.of();
    }

    @Override
    public Object apply(
        Object input,
        Map<String, Object> args,
        PebbleTemplate self,
        EvaluationContext ctx,
        int line) {
      if (input == null || input.toString().isBlank()) {
        return "";
      }
      try {
        long b =
            input instanceof Number n ? n.longValue() : Long.parseLong(input.toString().trim());
        return Bytes.format(b);
      } catch (NumberFormatException e) {
        return input.toString();
      }
    }
  }

  /** Last n characters, e.g. for long serials. */
  static final class LastFilter implements Filter {
    @Override
    public List<String> getArgumentNames() {
      return List.of("n");
    }

    @Override
    public Object apply(
        Object input,
        Map<String, Object> args,
        PebbleTemplate self,
        EvaluationContext ctx,
        int line) {
      if (input == null) {
        return "";
      }
      String s = input.toString();
      int n = args.get("n") instanceof Number num ? num.intValue() : 8;
      return s.length() <= n ? s : s.substring(s.length() - n);
    }
  }
}
