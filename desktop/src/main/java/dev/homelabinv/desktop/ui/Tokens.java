package dev.homelabinv.desktop.ui;

import java.awt.Color;
import javax.swing.UIManager;

/**
 * Named colours (FIXES F-18a), each with a light and a dark value. Code uses these, never raw
 * colours.
 */
public enum Tokens {
  ACCENT(0x2563eb, 0x4a88c7),
  ACCENT_TINT(0xeff6ff, 0x1e2a3a),
  SUCCESS(0x16a34a, 0x4ade80),
  WARNING(0xb45309, 0xfbbf24),
  WARNING_TINT(0xfffbeb, 0x3a2f12),
  DANGER(0xb91c1c, 0xfc9a9a),
  DANGER_TINT(0xfef2f2, 0x3a1717),
  INFO_TINT(0xeff6ff, 0x1c2a3c),
  SUCCESS_TINT(0xf0fdf4, 0x16301f),
  MUTED_TEXT(0x5f6672, 0xadb4bf),
  TEXT(0x111827, 0xe6e6e6),
  SURFACE(0xffffff, 0x2b2b2b),
  SURFACE_ALT(0xf8fafc, 0x313335),
  BORDER(0xe5e7eb, 0x45484a),
  HOVER(0xf1f5f9, 0x3a3d40);

  private final Color light;
  private final Color dark;

  Tokens(int light, int dark) {
    this.light = new Color(light);
    this.dark = new Color(dark);
  }

  public Color light() {
    return light;
  }

  public Color darkColor() {
    return dark;
  }

  public Color color() {
    return dark() ? dark : light;
  }

  /** True when the Nimbus Dark theme is active. */
  public static boolean dark() {
    Color bg = UIManager.getColor("nimbusLightBackground");
    return bg != null && (bg.getRed() + bg.getGreen() + bg.getBlue()) / 3 < 110;
  }
}
