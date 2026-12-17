package dev.homelabinv.core.label;

import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.font.FontRenderContext;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The bundled DejaVu fonts (SPEC 6.4): sans, sans-bold, mono, mono-bold. */
public final class Fonts {
  private static final Map<String, Font> BASE = new ConcurrentHashMap<>();
  private static final Map<String, Double> CAP = new ConcurrentHashMap<>();
  static final FontRenderContext FRC = new FontRenderContext(null, false, false);

  private Fonts() {}

  public static Font base(String name) {
    return BASE.computeIfAbsent(
        name == null ? "sans" : name,
        n -> {
          String file =
              switch (n) {
                case "sans-bold" -> "DejaVuSans-Bold.ttf";
                case "mono" -> "DejaVuSansMono.ttf";
                case "mono-bold" -> "DejaVuSansMono-Bold.ttf";
                default -> "DejaVuSans.ttf";
              };
          try (InputStream in = Fonts.class.getResourceAsStream("/fonts/" + file)) {
            if (in == null) {
              throw new IllegalStateException("missing font " + file);
            }
            return Font.createFont(Font.TRUETYPE_FONT, in);
          } catch (IOException | FontFormatException e) {
            throw new IllegalStateException("can't load font " + file, e);
          }
        });
  }

  /** Cap height as a fraction of the font size ("H" visual height). */
  public static double capRatio(String name) {
    return CAP.computeIfAbsent(
        name == null ? "sans" : name,
        n ->
            base(n).deriveFont(100f).createGlyphVector(FRC, "H").getVisualBounds().getHeight()
                / 100.0);
  }

  /** A font whose cap height is {@code capPx} pixels. */
  public static Font forCapHeight(String name, double capPx) {
    return base(name).deriveFont((float) (capPx / capRatio(name)));
  }
}
