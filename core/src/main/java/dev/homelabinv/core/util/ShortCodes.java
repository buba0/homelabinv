package dev.homelabinv.core.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Suggests a location short code from its name (SPEC 4.2): "Rack A" → RACKA, "Bin 4" → BIN04,
 * "Basement" → BSMT.
 */
public final class ShortCodes {
  public static final Pattern VALID = Pattern.compile("^[A-Z0-9]{2,8}$");

  private ShortCodes() {}

  public static boolean valid(String code) {
    return code != null && VALID.matcher(code).matches();
  }

  public static String suggest(String name) {
    String ascii =
        java.text.Normalizer.normalize(name == null ? "" : name, java.text.Normalizer.Form.NFD)
            .replaceAll("\\p{M}", "")
            .replace('ł', 'l')
            .replace('Ł', 'L')
            .toUpperCase(Locale.ROOT);
    List<String> words = new ArrayList<>();
    for (String w : ascii.split("[^A-Z0-9]+")) {
      if (!w.isEmpty()) {
        words.add(w);
      }
    }
    if (words.isEmpty()) {
      return "LOC";
    }
    StringBuilder sb = new StringBuilder();
    if (words.size() == 1) {
      sb.append(part(words.get(0)));
    } else {
      for (String w : words) {
        sb.append(w.length() <= 4 ? pad(w) : part(w));
      }
    }
    String code = sb.length() > 8 ? sb.substring(0, 8) : sb.toString();
    while (code.length() < 2) {
      code += "1";
    }
    return code;
  }

  private static String pad(String w) {
    return w.matches("\\d") ? "0" + w : w;
  }

  /** One word: numbers padded to 2 digits, words of ≤ 4 letters kept, else vowels dropped. */
  private static String part(String w) {
    if (w.matches("\\d+")) {
      return pad(w);
    }
    if (w.length() <= 4) {
      return w;
    }
    String consonants = w.charAt(0) + w.substring(1).replaceAll("[AEIOUY]", "");
    if (consonants.length() > 4) {
      consonants = consonants.substring(0, 3) + consonants.charAt(consonants.length() - 1);
    }
    return consonants;
  }
}
