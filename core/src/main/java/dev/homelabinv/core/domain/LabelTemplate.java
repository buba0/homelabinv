package dev.homelabinv.core.domain;

import java.math.BigDecimal;
import java.util.UUID;

/** A label template (SPEC 6.4). {@code layoutJson} is the layout document. */
public record LabelTemplate(
    UUID id,
    String name,
    String target,
    String printerFamily,
    String media,
    BigDecimal widthMm,
    BigDecimal heightMm,
    String layoutJson,
    boolean builtin,
    int version) {
  /**
   * LABEL-REASSIGN 3.5: true when the layout prints nothing but the code ({@code asset_tag}) and
   * its QR ({@code qr}), so a sticker printed with it fits any item that takes the code.
   */
  public boolean usesOnlyCode() {
    return usesOnlyCode(layoutJson);
  }

  private static final java.util.regex.Pattern EXPR =
      java.util.regex.Pattern.compile("\\{\\{\\s*([A-Za-z_][A-Za-z0-9_.]*)");

  static boolean usesOnlyCode(String layout) {
    if (layout == null || layout.contains("{%")) {
      return false;
    }
    java.util.regex.Matcher m = EXPR.matcher(layout);
    boolean any = false;
    while (m.find()) {
      String name = m.group(1);
      if (!name.equals("asset_tag") && !name.equals("qr")) {
        return false;
      }
      any = true;
    }
    // a layout with an "if" condition on another field is not code-only either
    return any && !layout.contains("\"if\"");
  }

  public boolean dymo() {
    return "dymo_d1".equals(printerFamily);
  }

  public boolean zebra() {
    return "zebra".equals(printerFamily);
  }
}
