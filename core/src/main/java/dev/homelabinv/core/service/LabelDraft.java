package dev.homelabinv.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.homelabinv.core.error.ValidationException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * A pending label's draft (PENDING-LABELS.md 2.3, 8.2): details collected before the item exists.
 * Ids, never names; unknown keys are kept as they are; {@code v} is the format version. Immutable:
 * every {@code with…} returns a copy.
 */
public final class LabelDraft {
  /** Largest stored draft (8.2). */
  public static final int MAX_BYTES = 64 * 1024;

  /** Field keys that have a meaning for the app. Everything else is carried along untouched. */
  public static final String CATEGORY = "category_id";

  public static final String TYPE = "type_id";
  public static final String LOCATION = "location_id";
  public static final String RACK_U = "rack_u";
  public static final String RACK_FACE = "rack_face";
  public static final String NAME = "name";
  public static final String MANUFACTURER = "manufacturer";
  public static final String MODEL = "model";
  public static final String SERIAL = "serial";
  public static final String CUSTOM = "custom";
  public static final String NOTE = "note";

  private static final ObjectMapper JSON = new ObjectMapper();
  private final ObjectNode node;

  private LabelDraft(ObjectNode node) {
    this.node = node;
    if (!node.has("v")) {
      node.put("v", 1);
    }
  }

  public static LabelDraft empty() {
    return new LabelDraft(JsonNodeFactory.instance.objectNode());
  }

  /** Parses stored JSON; null or blank gives null (no draft). */
  public static LabelDraft parse(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      JsonNode n = JSON.readTree(json);
      if (!(n instanceof ObjectNode o)) {
        throw new ValidationException("draft_invalid", "draft", "A draft is a JSON object.");
      }
      return new LabelDraft(o);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new ValidationException("draft_invalid", "draft", "The draft isn't valid JSON.");
    }
  }

  /** A draft from plain values (CLI, tests); null values are left out. */
  public static LabelDraft of(Map<String, ?> values) {
    LabelDraft d = empty();
    for (Map.Entry<String, ?> e : values.entrySet()) {
      d = d.with(e.getKey(), e.getValue());
    }
    return d;
  }

  /** A copy with {@code key} set ({@code null} or blank removes it). */
  public LabelDraft with(String key, Object value) {
    ObjectNode c = node.deepCopy();
    if (value == null || (value instanceof String s && s.isBlank())) {
      c.remove(key);
    } else if (value instanceof Map<?, ?> m) {
      c.set(key, JSON.valueToTree(m));
    } else if (value instanceof Number n) {
      c.put(key, n.longValue());
    } else {
      c.put(key, value.toString());
    }
    return new LabelDraft(c);
  }

  /** A copy with every non-empty value of {@code other} laid over this one (Set Draft Fields). */
  public LabelDraft merge(LabelDraft other) {
    if (other == null) {
      return this;
    }
    ObjectNode c = node.deepCopy();
    for (Iterator<Map.Entry<String, JsonNode>> it = other.node.properties().iterator();
        it.hasNext(); ) {
      Map.Entry<String, JsonNode> e = it.next();
      if (!"v".equals(e.getKey()) && !e.getValue().isNull()) {
        c.set(e.getKey(), e.getValue().deepCopy());
      }
    }
    return new LabelDraft(c);
  }

  public String text(String key) {
    JsonNode n = node.get(key);
    return n == null || n.isNull() ? null : n.asText();
  }

  public UUID id(String key) {
    String s = text(key);
    if (s == null) {
      return null;
    }
    try {
      return UUID.fromString(s);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  public Integer integer(String key) {
    JsonNode n = node.get(key);
    return n == null || !n.canConvertToInt() ? null : n.asInt();
  }

  /** Custom field values by key. */
  public Map<String, Object> custom() {
    JsonNode c = node.get(CUSTOM);
    Map<String, Object> out = new LinkedHashMap<>();
    if (c instanceof ObjectNode o) {
      o.properties()
          .forEach(e -> out.put(e.getKey(), JSON.convertValue(e.getValue(), Object.class)));
    }
    return out;
  }

  /** True when nothing but the version is set. */
  public boolean isEmpty() {
    return node.size() <= 1;
  }

  public String json() {
    return node.toString();
  }

  /** The draft as fields for {@code ItemService.create} (name, category, location, …). */
  public Map<String, Object> itemFields() {
    Map<String, Object> f = new LinkedHashMap<>();
    put(f, "name", text(NAME));
    put(f, "category_id", text(CATEGORY));
    put(f, "location_id", text(LOCATION));
    put(f, "rack_u_start", integer(RACK_U));
    put(f, "rack_face", text(RACK_FACE));
    put(f, "manufacturer", text(MANUFACTURER));
    put(f, "model", text(MODEL));
    put(f, "serial_number", text(SERIAL));
    return f;
  }

  private static void put(Map<String, Object> m, String k, Object v) {
    if (v != null) {
      m.put(k, v);
    }
  }

  /** Short summary for the label list: "Network switch · Cisco SG350 · S/N FOC1234". */
  public String summary(String categoryName) {
    StringBuilder b = new StringBuilder();
    append(b, text(NAME));
    append(b, categoryName);
    String mm =
        ((text(MANUFACTURER) == null ? "" : text(MANUFACTURER) + " ")
                + (text(MODEL) == null ? "" : text(MODEL)))
            .trim();
    append(b, mm.isEmpty() ? null : mm);
    append(b, text(SERIAL) == null ? null : "S/N " + text(SERIAL));
    append(b, text(NOTE));
    return b.toString();
  }

  private static void append(StringBuilder b, String s) {
    if (s != null && !s.isBlank()) {
      if (b.length() > 0) {
        b.append(" · ");
      }
      b.append(s);
    }
  }

  /** Refuses drafts over 64 KB (8.2). */
  public void checkSize() {
    if (json().getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
      throw new ValidationException("draft_too_big", "draft", "A draft can be at most 64 KB.");
    }
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof LabelDraft d && d.node.equals(node);
  }

  @Override
  public int hashCode() {
    return node.hashCode();
  }

  @Override
  public String toString() {
    return json();
  }
}
