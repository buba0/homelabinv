package dev.homelabinv.core.util;

import java.util.ArrayList;
import java.util.List;

/**
 * A small RFC 4180 CSV reader/writer; the delimiter (comma or semicolon) is detected (SPEC 13.5).
 */
public final class Csv {
  private Csv() {}

  /** Picks ';' when the header has more semicolons than commas outside quotes. */
  public static char detect(String text) {
    String first = text.lines().findFirst().orElse("");
    int commas = 0;
    int semis = 0;
    int tabs = 0;
    boolean q = false;
    for (char c : first.toCharArray()) {
      if (c == '"') {
        q = !q;
      } else if (!q && c == ',') {
        commas++;
      } else if (!q && c == ';') {
        semis++;
      } else if (!q && c == '\t') {
        tabs++; // SPEC-MENUS 6.2: rows pasted from a spreadsheet
      }
    }
    if (tabs > commas && tabs > semis) {
      return '\t';
    }
    return semis > commas ? ';' : ',';
  }

  /** Parses all rows (quoted fields may contain the delimiter, quotes and newlines). */
  public static List<List<String>> parse(String text, char delim) {
    String s = text.startsWith("﻿") ? text.substring(1) : text;
    List<List<String>> rows = new ArrayList<>();
    List<String> row = new ArrayList<>();
    StringBuilder f = new StringBuilder();
    boolean q = false;
    boolean any = false;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (q) {
        if (c == '"') {
          if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
            f.append('"');
            i++;
          } else {
            q = false;
          }
        } else {
          f.append(c);
        }
      } else if (c == '"') {
        q = true;
        any = true;
      } else if (c == delim) {
        row.add(unguard(f.toString()));
        f.setLength(0);
        any = true;
      } else if (c == '\n' || c == '\r') {
        if (c == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') {
          i++;
        }
        if (any || f.length() > 0 || !row.isEmpty()) {
          row.add(unguard(f.toString()));
          rows.add(row);
        }
        row = new ArrayList<>();
        f.setLength(0);
        any = false;
      } else {
        f.append(c);
        any = true;
      }
    }
    if (any || f.length() > 0 || !row.isEmpty()) {
      row.add(unguard(f.toString()));
      rows.add(row);
    }
    return rows;
  }

  /**
   * A cell a spreadsheet would run as a formula: starts with {@code = + - @}, tab or CR and isn't a
   * plain number such as {@code -12.5} (RELEASE-PREP 5.4 "CSV export", OWASP CSV injection).
   */
  static boolean formulaLike(String v) {
    return !v.isEmpty()
        && "=+-@\t\r".indexOf(v.charAt(0)) >= 0
        && !v.matches("[-+]?[0-9]+(?:[.,][0-9]+)*");
  }

  /** Undoes the {@code '} that {@link #field} puts in front of a formula-like cell. */
  static String unguard(String v) {
    return v.length() > 1 && v.charAt(0) == '\'' && formulaLike(v.substring(1))
        ? v.substring(1)
        : v;
  }

  public static String field(String v) {
    if (v == null) {
      return "";
    }
    if (formulaLike(v)) {
      v = "'" + v;
    }
    if (v.contains(",")
        || v.contains(";")
        || v.contains("\"")
        || v.contains("\n")
        || v.contains("\r")
        || v.startsWith(" ")
        || v.endsWith(" ")) {
      return "\"" + v.replace("\"", "\"\"") + "\"";
    }
    return v;
  }

  public static String line(List<String> fields) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < fields.size(); i++) {
      if (i > 0) {
        sb.append(',');
      }
      sb.append(field(fields.get(i)));
    }
    return sb.append("\r\n").toString();
  }
}
