package dev.homelabinv.core.label;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads the built-in template layouts straight from V2__seed.sql, so tests use the real seed. */
final class SeedTemplates {
  record T(
      String name, String family, String media, Double widthMm, double heightMm, String layout) {}

  private static final Pattern ROW =
      Pattern.compile(
          "INSERT INTO label_templates .*? VALUES \\(UNHEX\\('[0-9a-f]+'\\), '([^']+)', '([^']+)', '([^']+)', '([^']+)', (NULL|[0-9.]+), ([0-9.]+), '(.*)', TRUE\\);");

  private SeedTemplates() {}

  static Map<String, T> all() {
    try {
      Map<String, T> out = new LinkedHashMap<>();
      for (String line :
          Files.readAllLines(Path.of("src/main/resources/db/migration/V2__seed.sql"))) {
        Matcher m = ROW.matcher(line);
        if (m.matches()) {
          String json = m.group(7).replace("''", "'").replace("\\\\", "\\");
          out.put(
              m.group(1),
              new T(
                  m.group(1),
                  m.group(3),
                  m.group(4),
                  m.group(5).equals("NULL") ? null : Double.valueOf(m.group(5)),
                  Double.parseDouble(m.group(6)),
                  json));
        }
      }
      return out;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
