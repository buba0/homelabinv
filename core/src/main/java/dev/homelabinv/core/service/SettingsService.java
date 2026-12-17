package dev.homelabinv.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.repo.SettingsDao;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.jdbi.v3.core.Handle;

/** Reads the settings table (SPEC 14.6). Values are JSON. */
public final class SettingsService {
  private static final ObjectMapper JSON = new ObjectMapper();

  private SettingsService() {}

  public static Optional<JsonNode> get(Handle h, String key) {
    return h.attach(SettingsDao.class).getJson(key).map(SettingsService::parse);
  }

  public static boolean getBool(Handle h, String key, boolean def) {
    return get(h, key).filter(n -> !n.isNull()).map(JsonNode::asBoolean).orElse(def);
  }

  public static String getString(Handle h, String key, String def) {
    return get(h, key).filter(n -> !n.isNull()).map(JsonNode::asText).orElse(def);
  }

  /** All keys with a prefix, JSON scalars turned into plain strings (null for JSON null). */
  public static Map<String, String> strings(Handle h, String prefix) {
    Map<String, String> out = new LinkedHashMap<>();
    h.attach(SettingsDao.class)
        .byPrefix(prefix)
        .forEach(
            (k, v) -> {
              JsonNode n = parse(v);
              out.put(k, n.isNull() ? null : n.isValueNode() ? n.asText() : n.toString());
            });
    return out;
  }

  /** Writes a setting (admin, MANAGE_SETTINGS) with a history event; secrets are not logged. */
  public static void put(Handle h, Actor actor, String key, JsonNode value) {
    Permissions.require(actor, dev.homelabinv.core.domain.Action.MANAGE_SETTINGS);
    h.createUpdate(
            "INSERT INTO settings (setting_key, value) VALUES (:k, CAST(:v AS JSON))"
                + " ON DUPLICATE KEY UPDATE value = CAST(:v AS JSON)")
        .bind("k", key)
        .bind("v", value.toString())
        .execute();
    java.util.Map<String, Object> ch = new java.util.LinkedHashMap<>();
    ch.put("key", key);
    if (!key.startsWith("notify.") && !key.equals("update.github_token")) {
      ch.put("value", value.toString());
    }
    HistoryRecorder.record(
        h,
        actor,
        "setting",
        java.util.UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
        "update",
        ch);
  }

  private static JsonNode parse(String json) {
    try {
      return JSON.readTree(json);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException("settings value is not JSON: " + json, e);
    }
  }
}
