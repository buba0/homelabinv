package dev.homelabinv.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.NullNode;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * FIXES F-17: every shared setting (SPEC 14.6, SPEC-UPDATE 8.1) with its page, label, one line of
 * help, type, default and validation. One table feeds the Settings window's pages, its search, the
 * Reset links, the advanced table and the command palette.
 */
public final class SettingDefs {
  private static final JsonNodeFactory F = JsonNodeFactory.instance;
  private static final ObjectMapper JSON = new ObjectMapper();

  /** The control a setting gets. */
  public enum Type {
    BOOL,
    INT,
    DECIMAL,
    TEXT,
    SECRET,
    CHOICE,
    TIME,
    TIME_RANGE,
    INT_LIST,
    TIMEZONE,
    CURRENCY,
    PRINTER,
    /** A JSON object edited by its own dialog (notification channels, the event matrix). */
    DIALOG
  }

  /** The pages of the Settings window, in order. */
  public static final List<String> PAGES =
      List.of(
          "General",
          "Appearance",
          "Scanning",
          "Labels and printing",
          "Pending labels",
          "Printers",
          "Notifications",
          "Updates",
          "Data and backups",
          "Categories, fields, conditions, link types",
          "Users and roles",
          "Sign-in",
          "Database",
          "This computer");

  /**
   * One setting. {@code min}/{@code max} bound numbers (and text length); {@code choices} are
   * {@code code=Label} pairs for CHOICE.
   */
  public record Def(
      String key,
      String page,
      String label,
      String help,
      Type type,
      JsonNode defaultValue,
      String unit,
      Integer min,
      Integer max,
      List<String> choices,
      String pattern,
      String patternHelp) {

    /** The value as text in its control ("" for null). */
    public String text(JsonNode v) {
      if (v == null || v.isNull() || v.isMissingNode()) {
        return "";
      }
      return switch (type) {
        case INT_LIST -> {
          List<String> out = new ArrayList<>();
          v.forEach(n -> out.add(n.asText()));
          yield String.join(", ", out);
        }
        case DIALOG -> v.toString();
        default -> v.isTextual() ? v.asText() : v.toString();
      };
    }

    /** The choice codes of a CHOICE setting. */
    public List<String> codes() {
      return choices.stream().map(c -> c.substring(0, c.indexOf('='))).toList();
    }

    public String choiceLabel(String code) {
      for (String c : choices) {
        if (c.startsWith(code + "=")) {
          return c.substring(c.indexOf('=') + 1);
        }
      }
      return code;
    }

    /** An error message for this text, or null when it is valid. */
    public String validate(String raw) {
      String s = raw == null ? "" : raw.trim();
      switch (type) {
        case INT -> {
          if (s.isEmpty()) {
            return "Enter a whole number";
          }
          try {
            long n = Long.parseLong(s);
            if (min != null && n < min || max != null && n > max) {
              return "Between " + min + " and " + max + (unit == null ? "" : " " + unit);
            }
          } catch (NumberFormatException e) {
            return "Enter a whole number";
          }
        }
        case DECIMAL -> {
          try {
            BigDecimal d = new BigDecimal(s.replace(',', '.'));
            if (d.signum() < 0) {
              return "Can't be negative";
            }
          } catch (NumberFormatException e) {
            return "Enter a number, e.g. 1.10";
          }
        }
        case TIME -> {
          try {
            LocalTime.parse(s.length() == 4 ? "0" + s : s);
          } catch (DateTimeParseException e) {
            return "Use HH:MM, e.g. 08:00";
          }
        }
        case TIME_RANGE -> {
          String[] p = s.split("-");
          if (p.length != 2 || validTime(p[0]) || validTime(p[1])) {
            return "Use HH:MM-HH:MM, e.g. 03:00-05:00";
          }
        }
        case INT_LIST -> {
          if (!s.isEmpty()) {
            for (String p : s.split("[,; ]+")) {
              try {
                if (Integer.parseInt(p) < 0) {
                  return "Days can't be negative";
                }
              } catch (NumberFormatException e) {
                return "Numbers separated by commas, e.g. 30, 7";
              }
            }
          }
        }
        case TIMEZONE -> {
          try {
            ZoneId.of(s);
          } catch (RuntimeException e) {
            return "Pick a time zone from the list, e.g. Europe/Berlin";
          }
        }
        case CURRENCY -> {
          if (!s.matches("[A-Z]{3}")) {
            return "Three capital letters, e.g. PLN, EUR, USD";
          }
        }
        case CHOICE -> {
          if (!codes().contains(s)) {
            return "Pick one of the choices";
          }
        }
        case TEXT, SECRET -> {
          if (max != null && s.length() > max) {
            return "At most " + max + " characters";
          }
          if (min != null && s.length() < min) {
            return min == 1 ? "Required" : "At least " + min + " characters";
          }
          if (pattern != null && !s.isEmpty() && !Pattern.matches(pattern, s)) {
            return patternHelp;
          }
        }
        default -> {
          // BOOL, PRINTER, DIALOG: the control can't hold a wrong value
        }
      }
      return null;
    }

    private static boolean validTime(String t) {
      try {
        LocalTime.parse(t.trim().length() == 4 ? "0" + t.trim() : t.trim());
        return false;
      } catch (DateTimeParseException e) {
        return true;
      }
    }

    /** The JSON stored for valid text (call {@link #validate} first). */
    public JsonNode json(String raw) {
      String s = raw == null ? "" : raw.trim();
      return switch (type) {
        case BOOL -> F.booleanNode(Boolean.parseBoolean(s));
        case INT -> F.numberNode(Long.parseLong(s));
        case DECIMAL -> F.numberNode(new BigDecimal(s.replace(',', '.')));
        case INT_LIST -> {
          ArrayNode a = F.arrayNode();
          if (!s.isEmpty()) {
            for (String p : s.split("[,; ]+")) {
              a.add(Integer.parseInt(p));
            }
          }
          yield a;
        }
        case TIME -> F.textNode(s.length() == 4 ? "0" + s : s);
        case DIALOG -> {
          try {
            yield s.isEmpty() ? NullNode.getInstance() : JSON.readTree(s);
          } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException(e);
          }
        }
        default -> s.isEmpty() ? NullNode.getInstance() : F.textNode(s);
      };
    }

    /** True when this text means something other than the default. */
    public boolean changedFromDefault(String raw) {
      if (validate(raw) != null) {
        return true;
      }
      return !same(json(raw), defaultValue);
    }

    /** JSON equality where 1.10 = 1.1 and an int equals the same long. */
    public static boolean same(JsonNode a, JsonNode b) {
      boolean an = a == null || a.isNull() || a.isMissingNode();
      boolean bn = b == null || b.isNull() || b.isMissingNode();
      if (an || bn) {
        return an == bn;
      }
      if (a.isNumber() && b.isNumber()) {
        return a.decimalValue().compareTo(b.decimalValue()) == 0;
      }
      if (a.isArray() && b.isArray()) {
        if (a.size() != b.size()) {
          return false;
        }
        for (int i = 0; i < a.size(); i++) {
          if (!same(a.get(i), b.get(i))) {
            return false;
          }
        }
        return true;
      }
      return a.equals(b);
    }

    /** Words the Settings search matches: label, help, key and page. */
    public boolean matches(String q) {
      String n = q.toLowerCase(Locale.ROOT).trim();
      return n.isEmpty()
          || (label + " " + help + " " + key + " " + page).toLowerCase(Locale.ROOT).contains(n);
    }
  }

  private static final List<Def> ALL = new ArrayList<>();

  private static Def add(
      String key, String page, String label, String help, Type type, JsonNode def) {
    Def d = new Def(key, page, label, help, type, def, null, null, null, List.of(), null, null);
    ALL.add(d);
    return d;
  }

  private static void num(
      String key, String page, String label, String help, int def, String unit, int min, int max) {
    ALL.add(
        new Def(
            key,
            page,
            label,
            help,
            Type.INT,
            F.numberNode(def),
            unit,
            min,
            max,
            List.of(),
            null,
            null));
  }

  private static void choice(
      String key, String page, String label, String help, String def, String... choices) {
    ALL.add(
        new Def(
            key,
            page,
            label,
            help,
            Type.CHOICE,
            F.textNode(def),
            null,
            null,
            null,
            List.of(choices),
            null,
            null));
  }

  private static void text(
      String key,
      String page,
      String label,
      String help,
      Type type,
      String def,
      Integer min,
      Integer max,
      String pattern,
      String patternHelp) {
    ALL.add(
        new Def(
            key,
            page,
            label,
            help,
            type,
            def == null ? NullNode.getInstance() : F.textNode(def),
            null,
            min,
            max,
            List.of(),
            pattern,
            patternHelp));
  }

  static {
    String g = "General";
    add(
        "currency",
        g,
        "Currency",
        "Used for prices that don't name their own currency",
        Type.CURRENCY,
        F.textNode(LocalDefaults.currency()));
    add(
        "display_timezone",
        g,
        "Display time zone",
        "Times are shown in this zone; they are stored in UTC",
        Type.TIMEZONE,
        F.textNode(LocalDefaults.zoneId()));
    text(
        "tag.prefix",
        g,
        "Asset tag prefix",
        "Letters in front of every new asset tag, unless the category has its own",
        Type.TEXT,
        dev.homelabinv.core.setup.SetupService.DEFAULT_PREFIX,
        1,
        6,
        "[A-Z]{1,6}",
        "1 to 6 capital letters, e.g. INV");
    num("tag.digits", g, "Asset tag digits", "Digits after the prefix", 6, "digits", 3, 10);
    num(
        "loans.default_days",
        g,
        "Default loan length",
        "Due date suggested when lending an item",
        14,
        "days",
        1,
        365);
    add(
        "warranty.alert_days",
        g,
        "Warranty reminders",
        "Days before a warranty ends when a reminder is sent, e.g. 30, 7",
        Type.INT_LIST,
        F.arrayNode().add(30).add(7));
    add(
        "power.price_kwh",
        g,
        "Electricity price",
        "Price per kWh for the power report, in the default currency",
        Type.DECIMAL,
        F.numberNode(new BigDecimal("1.1")));
    num(
        "attachments.max_mb",
        g,
        "Largest attachment",
        "Files bigger than this are refused",
        50,
        "MB",
        1,
        1024);

    String sc = "Scanning";
    num(
        "scan.burst_ms",
        sc,
        "Burst speed",
        "Keys arriving faster than this count as a scanner, not typing",
        35,
        "ms",
        5,
        200);
    num(
        "scan.min_length",
        sc,
        "Minimum length",
        "Shorter bursts are treated as typing",
        6,
        "characters",
        2,
        64);
    add("scan.sounds", sc, "Scan sounds", "Beep on each scan", Type.BOOL, F.booleanNode(true));

    String lp = "Labels and printing";
    add(
        "labels.default_printer",
        lp,
        "Default printer",
        "Used when nobody picked a printer yet",
        Type.PRINTER,
        NullNode.getInstance());
    add(
        "labels.auto_print",
        lp,
        "Print when an item is created",
        "Sends the item's label to the default printer after saving a new item",
        Type.BOOL,
        F.booleanNode(false));

    // PENDING-LABELS.md 9.2: Settings → Labels → Pending labels
    String pl = "Pending labels";
    add(
        "labels.blank_printer",
        pl,
        "Printer for blank labels",
        "Where Print New Labels prints unless you pick another: a printer, the PDF sheet, or none"
            + " (labels printed elsewhere)",
        Type.DIALOG,
        NullNode.getInstance());
    num(
        "labels.batch_size",
        pl,
        "Default batch size",
        "How many labels Print New Labels suggests",
        50,
        "labels",
        1,
        500);
    num(
        "labels.stale_days",
        pl,
        "Old after",
        "A label waiting longer than this turns the dashboard card amber and is in the weekly reminder",
        30,
        "days",
        1,
        365);
    num(
        "labels.low_count",
        pl,
        "Running low below",
        "Blank labels without a draft before the \"print more\" reminder; 0 turns it off",
        10,
        "labels",
        0,
        1000);
    add(
        "labels.blank_templates",
        pl,
        "Template per printer",
        "The blank-label template each printer starts with in Print New Labels",
        Type.DIALOG,
        NullNode.getInstance());

    String n = "Notifications";
    add(
        "digest.enabled",
        n,
        "Daily digest",
        "One message a day with what needs attention",
        Type.BOOL,
        F.booleanNode(true));
    add(
        "digest.time",
        n,
        "Digest time",
        "Local time the digest is sent",
        Type.TIME,
        F.textNode("08:00"));
    add(
        "notify.ntfy",
        n,
        "ntfy channel",
        "Server, topic and token for push notifications",
        Type.DIALOG,
        NullNode.getInstance());
    add(
        "notify.email",
        n,
        "Email channel",
        "SMTP server, sender and recipients",
        Type.DIALOG,
        NullNode.getInstance());
    add(
        "notify.discord",
        n,
        "Discord channel",
        "Webhook address for a Discord channel",
        Type.DIALOG,
        NullNode.getInstance());
    add(
        "notify.matrix",
        n,
        "Events and channels",
        "Which events go to which channel",
        Type.DIALOG,
        NullNode.getInstance());

    String u = "Updates";
    add(
        "update.enabled",
        u,
        "Check for updates",
        "Master switch for every update check",
        Type.BOOL,
        F.booleanNode(true));
    choice(
        "update.channel",
        u,
        "Channel",
        "Beta gets pre-releases too",
        "stable",
        "stable=Stable",
        "beta=Beta");
    num("update.check_hours", u, "Check every", "Hours between update checks", 6, "hours", 1, 168);
    add(
        "update.desktop_auto_download",
        u,
        "Download automatically",
        "Desktop apps download a found update in the background",
        Type.BOOL,
        F.booleanNode(true));
    choice(
        "update.agent_mode",
        u,
        "Print agents",
        "What agents do when an update is out",
        "auto",
        "off=Don't update",
        "notify=Tell an admin",
        "auto=Update in the window below");
    add(
        "update.agent_window",
        u,
        "Agent update window",
        "Local time span when agents may update unattended",
        Type.TIME_RANGE,
        F.textNode("03:00-05:00"));
    num(
        "update.agent_delay_hours",
        u,
        "Wait before agents update",
        "A release must be at least this old",
        24,
        "hours",
        0,
        720);
    text(
        "update.repo",
        u,
        "Repository",
        "GitHub owner/repo the releases come from (config.toml's update.repo wins on a computer)",
        Type.TEXT,
        dev.homelabinv.core.update.Upstream.REPO,
        3,
        100,
        "[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+",
        "Use owner/repo, e.g. your-name/homelabinv");
    text(
        "update.github_token",
        u,
        "GitHub token",
        "Only for a private repository: a fine-grained token with read access to releases",
        Type.SECRET,
        null,
        null,
        200,
        null,
        null);
    text(
        "update.proxy",
        u,
        "HTTPS proxy",
        "Leave empty to connect directly, e.g. http://proxy.example.lan:3128",
        Type.TEXT,
        null,
        null,
        200,
        "https?://\\S+",
        "Start with http:// or https://");
    choice(
        "update.migrate_by",
        u,
        "Database upgrades run by",
        "Who applies new database versions",
        "agent",
        "agent=A print agent",
        "admin=An admin, by hand");
    text(
        "update.migrate_agent",
        u,
        "Upgrading agent",
        "Name of the agent that upgrades the database",
        Type.TEXT,
        null,
        null,
        80,
        null,
        null);

    String d = "Data and backups";
    num(
        "trash.retention_days",
        d,
        "Trash retention",
        "How long deleted items stay recoverable",
        30,
        "days",
        1,
        3650);
    num(
        "jobs.retention_days",
        d,
        "Print job retention",
        "How long finished print jobs stay in the queue",
        30,
        "days",
        1,
        3650);
    text(
        "update.backup_dir",
        d,
        "Backup folder",
        "Where backups before a database upgrade go (default: the agent's backups folder)",
        Type.TEXT,
        null,
        null,
        300,
        null,
        null);

    String s = "Sign-in";
    // Where logins live (auth.mode, the table and its columns) is per install, in config.toml
    // (RELEASE-PREP 4.2): Settings → This computer → Run setup again. The old auth.schema,
    // auth.table and auth.col.* rows stay in the table for older programs but aren't read.
    add(
        "auth.auto_create",
        s,
        "Create users on first login",
        "With an external users table: anyone in it can sign in and gets the default role",
        Type.BOOL,
        F.booleanNode(true));
    choice(
        "auth.default_role",
        s,
        "Default role",
        "Role of users created on first login",
        "viewer",
        "viewer=Viewer",
        "editor=Editor",
        "admin=Admin");
  }

  /** Keys the app writes itself; they have no field. */
  public static final List<String> APP_WRITTEN =
      List.of("update.cache", "schema.min_client_schema", "webhook_cursor");

  private SettingDefs() {}

  public static List<Def> all() {
    return List.copyOf(ALL);
  }

  public static List<Def> page(String page) {
    return ALL.stream().filter(d -> d.page().equals(page)).toList();
  }

  public static Optional<Def> of(String key) {
    return ALL.stream().filter(d -> d.key().equals(key)).findFirst();
  }

  /** Settings matching a search, in page order. */
  public static List<Def> search(String q) {
    List<Def> out = new ArrayList<>();
    for (String p : PAGES) {
      page(p).stream().filter(d -> d.matches(q)).forEach(out::add);
    }
    return out;
  }
}
