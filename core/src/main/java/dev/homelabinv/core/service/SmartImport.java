package dev.homelabinv.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.error.ValidationException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SMART import (SPEC 13.3): {@code smartctl -a --json} output matched to items by serial; updates
 * power_on_hours, smart_status and (NVMe) wear_percent; a failed disk gets an issue note and
 * condition faulty.
 */
public final class SmartImport {
  /** One file's result. {@code item} null = unknown serial. */
  public record Result(
      String file,
      String serial,
      String model,
      Item item,
      String status,
      Long powerOnHours,
      Integer wearPercent,
      String message) {}

  static final ObjectMapper JSON = new ObjectMapper();

  private final Database db;

  public SmartImport(Database db) {
    this.db = db;
  }

  /** Parsed facts from one smartctl JSON document. */
  public record Facts(
      String serial, String model, String status, Long powerOnHours, Integer wearPercent) {}

  public static Facts parse(String json) {
    JsonNode n;
    try {
      n = JSON.readTree(json);
    } catch (IOException e) {
      throw new ValidationException("smart_json", "file", "Not smartctl JSON: " + e.getMessage());
    }
    String serial = n.path("serial_number").asText(null);
    if (serial == null || serial.isBlank()) {
      throw new ValidationException(
          "smart_no_serial", "file", "No serial_number in the file (use smartctl -a --json).");
    }
    String model = n.path("model_name").asText(n.path("model_family").asText(null));
    Long hours =
        n.path("power_on_time").has("hours")
            ? n.path("power_on_time").path("hours").asLong()
            : null;
    JsonNode nvme = n.path("nvme_smart_health_information_log");
    if (hours == null && nvme.has("power_on_hours")) {
      hours = nvme.path("power_on_hours").asLong();
    }
    Integer wear = nvme.has("percentage_used") ? nvme.path("percentage_used").asInt() : null;
    boolean passed = n.path("smart_status").path("passed").asBoolean(true);
    long bad = 0;
    for (JsonNode a : n.path("ata_smart_attributes").path("table")) {
      int id = a.path("id").asInt();
      if (id == 5 || id == 197 || id == 198) {
        bad += a.path("raw").path("value").asLong(0);
      }
    }
    if (nvme.has("media_errors")) {
      bad += nvme.path("media_errors").asLong(0);
    }
    String status = !passed ? "Failed" : bad > 0 ? "Warning" : "OK";
    return new Facts(serial.trim(), model, status, hours, wear);
  }

  public List<Result> importFiles(Actor actor, Map<String, String> files) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    List<Result> out = new ArrayList<>();
    ItemService items = new ItemService(db);
    for (var e : files.entrySet()) {
      Facts f;
      try {
        f = parse(e.getValue());
      } catch (ValidationException ex) {
        out.add(new Result(e.getKey(), null, null, null, null, null, null, ex.getMessage()));
        continue;
      }
      List<Item> found = items.duplicateSerials(f.serial(), null);
      if (found.isEmpty()) {
        out.add(
            new Result(
                e.getKey(),
                f.serial(),
                f.model(),
                null,
                f.status(),
                f.powerOnHours(),
                f.wearPercent(),
                "Unknown serial. Add it: inv add --cat \"Hard drive (HDD)\" --serial "
                    + f.serial()
                    + (f.model() == null ? "" : " --model \"" + f.model() + "\"")));
        continue;
      }
      Item it = found.get(0);
      Map<String, Object> custom = new LinkedHashMap<>();
      List<CustomFieldDef> defs = new CategoryService(db).fields(it.categoryId());
      java.util.Set<String> keys = new java.util.HashSet<>();
      defs.forEach(d -> keys.add(d.key()));
      if (keys.contains("power_on_hours") && f.powerOnHours() != null) {
        custom.put("power_on_hours", f.powerOnHours());
      }
      if (keys.contains("smart_status")) {
        custom.put("smart_status", f.status());
      }
      if (keys.contains("wear_percent") && f.wearPercent() != null) {
        custom.put("wear_percent", f.wearPercent());
      }
      Map<String, Object> fields = new LinkedHashMap<>();
      if ("Failed".equals(f.status())) {
        fields.put("item_condition", "faulty");
      }
      Item after = it;
      String msg = "updated";
      try {
        if (!custom.isEmpty() || !fields.isEmpty()) {
          after = items.update(actor, it.id(), it.version(), fields, custom);
        }
        if ("Failed".equals(f.status())) {
          new NoteService(db)
              .add(
                  actor,
                  it.id(),
                  null,
                  "issue",
                  "SMART check **failed** (imported from "
                      + e.getKey()
                      + ")."
                      + (f.powerOnHours() == null
                          ? ""
                          : " Power-on hours: " + f.powerOnHours() + "."),
                  false);
          msg = "FAILED: issue note added, condition faulty";
        }
        db.useTransaction(
            h ->
                HistoryRecorder.record(
                    h,
                    actor,
                    "item",
                    it.id(),
                    "update",
                    Map.of("smart_import", f.status(), "file", e.getKey())));
      } catch (RuntimeException ex) {
        msg = ex.getMessage();
      }
      out.add(
          new Result(
              e.getKey(),
              f.serial(),
              f.model(),
              after,
              f.status(),
              f.powerOnHours(),
              f.wearPercent(),
              msg));
    }
    return out;
  }
}
