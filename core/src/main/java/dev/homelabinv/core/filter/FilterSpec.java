package dev.homelabinv.core.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.homelabinv.core.filter.FilterNode.Cond;
import dev.homelabinv.core.filter.FilterNode.Group;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The one stored filter format (FILTERS.md 8.1): {@code {"v":1,"screen":"items","root":{…}}}.
 * Fields by stable key, references by id, choices by stable key.
 */
public record FilterSpec(int v, String screen, Group root) {
  public static final int VERSION = 1;
  private static final ObjectMapper JSON = new ObjectMapper();

  public FilterSpec {
    root = root == null ? Group.and(List.of()) : root;
  }

  public static FilterSpec empty(String screen) {
    return new FilterSpec(VERSION, screen, Group.and(List.of()));
  }

  public static FilterSpec of(String screen, FilterNode... nodes) {
    return new FilterSpec(VERSION, screen, Group.and(List.of(nodes)));
  }

  public boolean isEmpty() {
    return root.items().isEmpty();
  }

  /** A copy with {@code node} ANDed at the top level (adding a chip, 4.3). */
  public FilterSpec and(FilterNode node) {
    List<FilterNode> items = new ArrayList<>(root.items());
    if (root.op() == FilterNode.Op.AND && !root.not()) {
      items.add(node);
      return new FilterSpec(v, screen, root.with(items));
    }
    return new FilterSpec(v, screen, Group.and(List.of(root, node)));
  }

  public String json() {
    ObjectNode o = JSON.createObjectNode();
    o.put("v", v);
    o.put("screen", screen);
    o.set("root", node(root));
    return o.toString();
  }

  public static FilterSpec parse(String json) {
    try {
      JsonNode o = JSON.readTree(json);
      int v = o.path("v").asInt(VERSION);
      if (v > VERSION) {
        throw new FilterException("This filter was saved by a newer version of HomelabInv.");
      }
      FilterNode r = node(o.path("root"));
      Group g = r instanceof Group gr ? gr : Group.and(List.of(r));
      return new FilterSpec(VERSION, o.path("screen").asText("items"), g);
    } catch (JsonProcessingException e) {
      throw new FilterException("Not a filter: " + e.getOriginalMessage());
    }
  }

  private static JsonNode node(FilterNode n) {
    ObjectNode o = JSON.createObjectNode();
    switch (n) {
      case Group g -> {
        o.put("op", g.op().key());
        ArrayNode a = o.putArray("items");
        g.items().forEach(i -> a.add(node(i)));
      }
      case Cond c -> {
        o.put("field", c.field());
        o.put("cmp", c.cmp().key());
        if (c.value() != null) {
          o.set("value", JSON.valueToTree(c.value()));
        }
        if (!c.opts().isEmpty()) {
          o.set("opts", JSON.valueToTree(c.opts()));
        }
      }
    }
    if (n.not()) {
      o.put("not", true);
    }
    return o;
  }

  private static FilterNode node(JsonNode o) {
    boolean not = o.path("not").asBoolean(false);
    if (o.has("op") || o.has("items")) {
      List<FilterNode> items = new ArrayList<>();
      o.path("items").forEach(i -> items.add(node(i)));
      return new Group(FilterNode.Op.of(o.path("op").asText("and")), items, not);
    }
    if (!o.has("field")) {
      return Group.and(List.of());
    }
    Object value = o.has("value") ? JSON.convertValue(o.get("value"), Object.class) : null;
    Map<String, Object> opts = new LinkedHashMap<>();
    if (o.has("opts")) {
      o.get("opts")
          .properties()
          .forEach(e -> opts.put(e.getKey(), JSON.convertValue(e.getValue(), Object.class)));
    }
    return new Cond(o.get("field").asText(), Cmp.of(o.path("cmp").asText("is")), value, opts, not);
  }

  @Override
  public String toString() {
    return json();
  }
}
