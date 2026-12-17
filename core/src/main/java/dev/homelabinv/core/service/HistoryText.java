package dev.homelabinv.core.service;

import dev.homelabinv.core.domain.HistoryEvent;
import dev.homelabinv.core.util.Json;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * History events as plain sentences (SPEC 9.3): "marek moved it from HOME-LAB-SH2 to HOME-LAB-RACKA
 * · 2 h ago · desktop on ws-01".
 */
public final class HistoryText {
  private HistoryText() {}

  public static String sentence(HistoryEvent e) {
    String who = e.actorName() == null ? "system" : e.actorName();
    Map<String, Object> ch = Json.readMap(e.changesJson());
    if ("system".equals(e.entityType()) && "update".equals(e.action())) {
      // SPEC-UPDATE 7.5: {"from", "to", "program", "result"}
      Object from = ch.get("from");
      Object to = ch.get("to");
      return show(ch.get("program"))
          + (e.host() == null ? "" : " on " + e.host())
          + " update "
          + (from == null ? "" : show(from) + " → ")
          + (to == null ? "" : show(to))
          + ": "
          + show(ch.get("result"));
    }
    if ("label".equals(e.entityType())) {
      return labelSentence(who, e.action(), ch);
    }
    return switch (e.action()) {
      case "create" -> who + " created it";
      case "delete" -> who + " deleted it";
      case "restore" -> who + " restored it";
      case "move" -> who + " moved it " + moveText(ch);
      case "status_change" -> {
        Object st = ch.get("status");
        String s = who + " changed status";
        if (st instanceof List<?> l && l.size() == 2) {
          s = who + " changed status " + show(l.get(0)) + " → " + show(l.get(1));
        }
        Object ov = ch.get("override");
        if (Boolean.TRUE.equals(ov)) {
          s += " (admin override: " + ch.get("reason") + ")";
        }
        yield s;
      }
      case "print" -> who + " printed a label";
      case "scan" -> who + " scanned it";
      case "checkout" -> who + " lent it out";
      case "checkin" -> who + " got it back";
      default -> who + " changed " + fields(ch);
    };
  }

  /** PENDING-LABELS 4.3: a label transition in Activity, e.g. "alice filled HL-000612". */
  static String labelSentence(String who, String action, Map<String, Object> ch) {
    String code = show(ch.get("asset_tag"));
    return switch (action == null ? "" : action) {
      case "fill_undone" -> "Fill of " + code + " undone by " + who;
      case "fill" -> who + " filled " + code;
      case "claimed" -> who + " filled " + code + " (typed code)";
      case "import" -> who + " filled " + code + " by import";
      case "batch" -> who + " reserved " + code + " in a batch";
      case "printed" -> code + " was printed";
      case "marked_printed" -> who + " marked " + code + " as printed";
      case "marked_not_printed" -> who + " marked " + code + " as not printed";
      case "tagged" -> who + " tagged " + code + " at a place";
      case "draft" -> who + " saved the draft of " + code;
      case "draft_cleared" -> who + " cleared the draft of " + code;
      case "void" -> who + " threw " + code + " away";
      case "bring_back" -> who + " brought " + code + " back";
      default -> who + " · " + code + " " + show(ch.get("from")) + " → " + show(ch.get("to"));
    };
  }

  /** "· 2 h ago · desktop on ws-01". */
  public static String suffix(HistoryEvent e, Instant now) {
    return " · "
        + ago(e.occurredAt(), now)
        + " · "
        + e.source()
        + (e.host() == null ? "" : " on " + e.host());
  }

  public static String ago(Instant t, Instant now) {
    Duration d = Duration.between(t, now);
    long s = Math.max(0, d.getSeconds());
    if (s < 60) {
      return "just now";
    }
    if (s < 3600) {
      return (s / 60) + " min ago";
    }
    if (s < 86400) {
      return (s / 3600) + " h ago";
    }
    if (s < 86400 * 60) {
      return (s / 86400) + " d ago";
    }
    return (s / (86400 * 30)) + " months ago";
  }

  private static String moveText(Map<String, Object> ch) {
    List<String> parts = new ArrayList<>();
    if (ch.get("location_id") instanceof List<?> l && l.size() == 2) {
      parts.add("from " + show(l.get(0)) + " to " + show(l.get(1)));
    }
    if (ch.get("parent_id") instanceof List<?> l && l.size() == 2) {
      if (l.get(1) == null) {
        parts.add("out of " + show(l.get(0)));
      } else {
        parts.add("into " + show(l.get(1)));
      }
    }
    if (ch.get("rack_u_start") instanceof List<?> l && l.size() == 2) {
      parts.add(l.get(1) == null ? "out of its rack slot" : "to U" + l.get(1));
    }
    if (ch.get("code") instanceof List<?> l && l.size() == 2) {
      parts.add("from " + show(l.get(0)) + " to " + show(l.get(1)));
    }
    return parts.isEmpty() ? "" : String.join(", ", parts);
  }

  private static String fields(Map<String, Object> ch) {
    List<String> parts = new ArrayList<>();
    for (Map.Entry<String, Object> e : ch.entrySet()) {
      if (e.getValue() instanceof List<?> l && l.size() == 2) {
        parts.add(e.getKey() + " " + show(l.get(0)) + " → " + show(l.get(1)));
      } else {
        parts.add(e.getKey());
      }
      if (parts.size() == 4 && ch.size() > 4) {
        parts.add("+" + (ch.size() - 4) + " more");
        break;
      }
    }
    return parts.isEmpty() ? "something" : String.join(", ", parts);
  }

  /** A history value for people: refs show their display value. */
  public static String show(Object v) {
    if (v == null) {
      return "∅";
    }
    if (v instanceof Map<?, ?> m) {
      for (String k : List.of("code", "asset_tag", "name")) {
        if (m.get(k) != null) {
          return String.valueOf(m.get(k));
        }
      }
      return String.valueOf(m.get("id"));
    }
    String s = String.valueOf(v);
    return s.length() > 60 ? s.substring(0, 57) + "…" : s;
  }
}
