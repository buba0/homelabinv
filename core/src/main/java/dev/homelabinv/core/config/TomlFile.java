package dev.homelabinv.core.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.toml.TomlMapper;
import dev.homelabinv.core.error.ConfigException;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * {@code config.toml} as a flat map of dotted keys: {@code [db] host = "x"} is {@code db.host}.
 * Parsed with jackson-dataformat-toml; written by hand so the file keeps one {@code [table]} per
 * first key segment, in a fixed order (comments in a hand-edited file are not kept on save).
 */
final class TomlFile {
  private static final TomlMapper TOML = new TomlMapper();
  private static final Pattern BARE_KEY = Pattern.compile("[A-Za-z0-9_-]+");
  private static final Pattern BARE_VALUE = Pattern.compile("true|false|0|-?[1-9][0-9]{0,17}");
  private static final List<String> ORDER =
      List.of("db", "auth", "ui", "update", "labels", "secrets", "session", "agent", "cli");

  private TomlFile() {}

  static Map<String, String> read(Path path) {
    try (Reader r = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
      Map<String, String> out = new LinkedHashMap<>();
      flatten("", TOML.readTree(r), out);
      return out;
    } catch (IOException e) {
      throw new ConfigException("Cannot read config file " + path + ": " + e.getMessage());
    }
  }

  static Map<String, String> parse(String text) {
    try {
      Map<String, String> out = new LinkedHashMap<>();
      flatten("", TOML.readTree(text), out);
      return out;
    } catch (IOException e) {
      throw new ConfigException("Bad TOML: " + e.getMessage());
    }
  }

  private static void flatten(String prefix, JsonNode n, Map<String, String> out) {
    if (n == null || n.isNull()) {
      return;
    }
    if (n.isObject()) {
      for (var e : n.properties()) {
        flatten(prefix.isEmpty() ? e.getKey() : prefix + "." + e.getKey(), e.getValue(), out);
      }
    } else if (n.isArray()) {
      List<String> parts = new ArrayList<>();
      n.forEach(x -> parts.add(x.asText()));
      out.put(prefix, String.join(",", parts));
    } else {
      out.put(prefix, n.asText());
    }
  }

  /** TOML text for the flat map: top-level keys first, then one table per first segment. */
  static String write(Map<String, String> values, String header) {
    Map<String, Map<String, String>> tables = new TreeMap<>(TomlFile::compareTables);
    Map<String, String> top = new TreeMap<>();
    values.forEach(
        (k, v) -> {
          if (v == null) {
            return;
          }
          int dot = k.indexOf('.');
          if (dot < 0) {
            top.put(k, v);
          } else {
            tables
                .computeIfAbsent(k.substring(0, dot), x -> new TreeMap<>())
                .put(k.substring(dot + 1), v);
          }
        });
    StringBuilder sb = new StringBuilder();
    for (String line : header.split("\n")) {
      sb.append("# ").append(line).append('\n');
    }
    top.forEach((k, v) -> sb.append(key(k)).append(" = ").append(value(v)).append('\n'));
    tables.forEach(
        (t, kv) -> {
          sb.append('\n').append('[').append(key(t)).append("]\n");
          kv.forEach((k, v) -> sb.append(key(k)).append(" = ").append(value(v)).append('\n'));
        });
    return sb.toString();
  }

  private static int compareTables(String a, String b) {
    int ia = ORDER.indexOf(a);
    int ib = ORDER.indexOf(b);
    ia = ia < 0 ? ORDER.size() : ia;
    ib = ib < 0 ? ORDER.size() : ib;
    return ia != ib ? Integer.compare(ia, ib) : a.compareTo(b);
  }

  private static String key(String k) {
    return BARE_KEY.matcher(k).matches() ? k : quote(k);
  }

  private static String value(String v) {
    return BARE_VALUE.matcher(v).matches() ? v : quote(v);
  }

  static String quote(String s) {
    StringBuilder sb = new StringBuilder("\"");
    for (char c : s.toCharArray()) {
      switch (c) {
        case '"' -> sb.append("\\\"");
        case '\\' -> sb.append("\\\\");
        case '\n' -> sb.append("\\n");
        case '\r' -> sb.append("\\r");
        case '\t' -> sb.append("\\t");
        default -> {
          if (c < 0x20 || c == 0x7f) {
            sb.append(String.format("\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
        }
      }
    }
    return sb.append('"').toString();
  }
}
