package dev.homelabinv.desktop.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.util.Json;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * {@code ui-state.json} next to the config file (SPEC 12.3): window bounds, split positions, table
 * columns. Best effort: a broken file is ignored.
 */
public final class UiState {
  private static final Logger log = LoggerFactory.getLogger(UiState.class);
  private static Path file = AppConfig.defaultPath().resolveSibling("ui-state.json");
  private static ObjectNode root;

  private UiState() {}

  public static synchronized void useFile(Path p) {
    file = p;
    root = null;
  }

  private static synchronized ObjectNode root() {
    if (root == null) {
      try {
        root =
            Files.exists(file)
                ? (ObjectNode) Json.MAPPER.readTree(file.toFile())
                : Json.MAPPER.createObjectNode();
      } catch (IOException | ClassCastException e) {
        log.warn("ignoring unreadable {}: {}", file, e.getMessage());
        root = Json.MAPPER.createObjectNode();
      }
    }
    return root;
  }

  /** The ui-state.json path; other per-machine files live next to it. */
  public static synchronized Path file() {
    return file;
  }

  public static synchronized String getString(String key, String def) {
    var n = root().get(key);
    return n == null || !n.isTextual() ? def : n.asText();
  }

  public static synchronized void putString(String key, String v) {
    root().put(key, v);
    save();
  }

  public static synchronized int getInt(String key, int def) {
    JsonNode n = root().get(key);
    return n == null || !n.isNumber() ? def : n.asInt();
  }

  public static synchronized void putInt(String key, int v) {
    root().put(key, v);
  }

  public static synchronized boolean getBool(String key, boolean def) {
    JsonNode n = root().get(key);
    return n == null ? def : n.asBoolean(def);
  }

  public static synchronized void putBool(String key, boolean v) {
    root().put(key, v);
  }

  public static synchronized List<String> getList(String key) {
    List<String> out = new ArrayList<>();
    JsonNode n = root().get(key);
    if (n != null && n.isArray()) {
      n.forEach(e -> out.add(e.asText()));
    }
    return out;
  }

  public static synchronized void putList(String key, List<String> values) {
    var arr = root().putArray(key);
    values.forEach(arr::add);
  }

  public static synchronized void save() {
    try {
      Files.createDirectories(file.getParent());
      Json.MAPPER.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), root());
    } catch (IOException e) {
      log.warn("could not save {}: {}", file, e.getMessage());
    }
  }
}
