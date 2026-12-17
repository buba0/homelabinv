package dev.homelabinv.desktop.labels;

import com.fasterxml.jackson.databind.JsonNode;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.desktop.AppContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Settings → Pending labels (PENDING-LABELS.md 9.2): the blank-label printer, the default batch
 * size and the default blank template per printer. Read off the EDT.
 */
public final class PendingSettings {
  public static final String BLANK_PRINTER = "labels.blank_printer";
  public static final String STALE_DAYS = "labels.stale_days";
  public static final String LOW_COUNT = "labels.low_count";
  public static final String BATCH_SIZE = "labels.batch_size";
  public static final String BLANK_TEMPLATES = "labels.blank_templates";

  /** The printer choice "None (mark as printed)" stored in {@link #BLANK_PRINTER}. */
  public static final String NONE = "none";

  /** The choice "PDF sheet". */
  public static final String PDF = "pdf";

  private PendingSettings() {}

  /** What the settings say, for the Print New Labels dialog. */
  public record Values(String blankPrinter, int batchSize, int staleDays, JsonNode templates) {
    /** The default template id for a printer (by id; "pdf" for the PDF sheet), or null. */
    public UUID templateFor(String printerKey) {
      if (templates == null || !templates.isObject() || printerKey == null) {
        return null;
      }
      JsonNode n = templates.get(printerKey);
      if (n == null) {
        n = templates.get(printerKey.replace("-", ""));
      }
      try {
        return n == null || n.isNull() ? null : UUID.fromString(dashed(n.asText()));
      } catch (IllegalArgumentException e) {
        return null;
      }
    }
  }

  public static Values load(AppContext ctx) {
    return ctx.db()
        .jdbi()
        .withHandle(
            h ->
                new Values(
                    SettingsService.getString(h, BLANK_PRINTER, ""),
                    integer(h, BATCH_SIZE, 50),
                    integer(h, STALE_DAYS, 30),
                    SettingsService.get(h, BLANK_TEMPLATES).orElse(null)));
  }

  private static int integer(org.jdbi.v3.core.Handle h, String key, int def) {
    Optional<JsonNode> v = SettingsService.get(h, key);
    return v.isPresent() && v.get().canConvertToInt() ? v.get().asInt() : def;
  }

  /** The key a printer has in the template map: its id, or "pdf" for the PDF sheet. */
  public static String key(Printer p) {
    return p == null ? NONE : p.id() == null ? PDF : p.id().toString();
  }

  /** Templates for blank labels on {@code p}: target blank_tag, or a layout of only code and QR. */
  public static List<LabelTemplate> blankTemplates(List<LabelTemplate> all, Printer p) {
    if (p == null) {
      return List.of();
    }
    String fam = p.family().equals("sheet") ? "zebra" : p.family();
    return all.stream()
        .filter(t -> t.printerFamily().equals(fam) || t.printerFamily().equals(p.family()))
        .filter(
            t -> "blank_tag".equals(t.target()) || ("item".equals(t.target()) && t.usesOnlyCode()))
        .toList();
  }

  /** Matches a stored printer id with or without dashes. */
  static boolean samePrinter(String stored, Printer p) {
    if (stored == null || stored.isBlank() || p == null || p.id() == null) {
      return false;
    }
    return p.id().toString().replace("-", "").equalsIgnoreCase(stored.replace("-", ""));
  }

  static String dashed(String hex) {
    String s = hex.trim();
    if (s.length() == 32 && !s.contains("-")) {
      return s.substring(0, 8)
          + "-"
          + s.substring(8, 12)
          + "-"
          + s.substring(12, 16)
          + "-"
          + s.substring(16, 20)
          + "-"
          + s.substring(20);
    }
    return s;
  }
}
