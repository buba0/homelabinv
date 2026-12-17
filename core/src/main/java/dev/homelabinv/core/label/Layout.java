package dev.homelabinv.core.label;

import com.fasterxml.jackson.databind.JsonNode;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.util.Json;
import java.util.ArrayList;
import java.util.List;

/** A parsed template layout (SPEC 6.4). {@code lengthMm} null = "auto". */
public record Layout(Double lengthMm, double paddingMm, List<Element> elements) {
  public static Layout parse(String json) {
    try {
      JsonNode root = Json.MAPPER.readTree(json);
      JsonNode len = root.get("length_mm");
      Double length = len == null || len.isTextual() ? null : len.asDouble();
      return new Layout(
          length, root.path("padding_mm").asDouble(1.0), elements(root.path("elements")));
    } catch (com.fasterxml.jackson.core.JsonProcessingException | RuntimeException e) {
      throw new ValidationException(
          "layout_invalid", "layout", "Template layout is not valid: " + e.getMessage());
    }
  }

  static List<Element> elements(JsonNode arr) {
    List<Element> out = new ArrayList<>();
    for (JsonNode e : arr) {
      String type = e.path("type").asText();
      out.add(
          switch (type) {
            case "qr" ->
                new Element.Qr(
                    d(e, "x"),
                    d(e, "y"),
                    d(e, "size"),
                    e.path("data").asText("{{ qr }}"),
                    e.path("ecc").asText("M"));
            case "barcode" ->
                new Element.Barcode(
                    d(e, "x"),
                    d(e, "y"),
                    d(e, "w"),
                    d(e, "h"),
                    e.path("data").asText(),
                    e.path("symbology").asText("code128"));
            case "text" ->
                new Element.Text(
                    d(e, "x"),
                    d(e, "y"),
                    d(e, "w"),
                    d(e, "h"),
                    e.path("value").asText(""),
                    e.path("font").asText("sans"),
                    e.path("size_mm").asDouble(3.0),
                    e.path("align").asText("left"),
                    e.path("max_lines").asInt(1),
                    e.path("fit").asText("shrink"),
                    e.path("invert").asBoolean(false),
                    e.hasNonNull("if") ? e.get("if").asText() : null);
            case "line" ->
                new Element.Line(
                    d(e, "x1"),
                    d(e, "y1"),
                    d(e, "x2"),
                    d(e, "y2"),
                    e.path("width_mm").asDouble(0.3));
            case "rect" ->
                new Element.Rect(
                    d(e, "x"),
                    d(e, "y"),
                    d(e, "w"),
                    d(e, "h"),
                    e.path("width_mm").asDouble(0.3),
                    e.path("fill").asBoolean(false));
            case "image" ->
                new Element.Image(
                    d(e, "x"),
                    d(e, "y"),
                    d(e, "w"),
                    d(e, "h"),
                    e.path("source").asText("category_icon"));
            case "repeat" ->
                new Element.Repeat(
                    elements(e.path("elements")),
                    e.path("every_mm").asDouble(),
                    e.path("count").asInt(1));
            default -> throw new IllegalArgumentException("unknown element type '" + type + "'");
          });
    }
    return out;
  }

  private static double d(JsonNode e, String k) {
    if (!e.has(k)) {
      throw new IllegalArgumentException(e.path("type").asText() + " needs '" + k + "'");
    }
    return e.get(k).asDouble();
  }
}
