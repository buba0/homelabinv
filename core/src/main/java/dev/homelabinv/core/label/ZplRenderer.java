package dev.homelabinv.core.label;

import com.google.zxing.common.BitMatrix;
import dev.homelabinv.core.domain.Printer;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Native ZPL II for Zebra templates (SPEC 6.4, reference output in 6.5). Text uses font 0 with
 * {@code ^CI28} (UTF-8) and {@code ^FH} escaping. An {@code image} element falls back to Java2D as
 * {@code ^GFA} hex graphics.
 */
public final class ZplRenderer {
  /** Average advance of font 0 as a share of its width parameter, for shrink-to-fit estimates. */
  static final double FONT0_ADVANCE = 0.55;

  private ZplRenderer() {}

  public static String render(
      Layout layout,
      double widthMm,
      double heightMm,
      int dpi,
      Map<String, Object> printerSettings,
      Map<String, Object> data,
      int copies) {
    double dpmm = dpi / 25.4;
    StringBuilder z = new StringBuilder();
    z.append("^XA\n^CI28\n");
    z.append("^PW").append(dots(widthMm, dpmm)).append('\n');
    z.append("^LL").append(dots(heightMm, dpmm)).append('\n');
    z.append("^LH")
        .append(num(printerSettings, "offset_x", 0))
        .append(',')
        .append(num(printerSettings, "offset_y", 0))
        .append('\n');
    z.append("^MNY\n");
    z.append("^MT")
        .append(
            String.valueOf(printerSettings.getOrDefault("media_type", "D"))
                .toUpperCase(Locale.ROOT))
        .append('\n');
    z.append("^MD").append(num(printerSettings, "darkness", 10)).append('\n');
    z.append("^PR").append(num(printerSettings, "speed", 3)).append('\n');
    elements(z, layout.elements(), dpmm, data, 0, dpi);
    z.append("^PQ").append(Math.max(1, copies)).append('\n');
    z.append("^XZ\n");
    return z.toString();
  }

  /** Convenience for a printer row. */
  public static String render(
      Layout layout,
      double widthMm,
      double heightMm,
      Printer p,
      Map<String, Object> data,
      int copies) {
    return render(
        layout,
        widthMm,
        heightMm,
        p.dpi(),
        p.settings() == null ? Map.of() : p.settings(),
        data,
        copies);
  }

  private static void elements(
      StringBuilder z,
      List<Element> elements,
      double dpmm,
      Map<String, Object> data,
      double dx,
      int dpi) {
    for (Element e : elements) {
      switch (e) {
        case Element.Qr q -> {
          String payload = Placeholders.render(q.data(), data);
          if (payload.isEmpty()) {
            continue;
          }
          BitMatrix m = Codes.qr(payload, q.ecc());
          int mag = Math.min(10, Codes.moduleDots(m.getWidth(), (int) Math.floor(q.size() * dpmm)));
          z.append("^FO").append(dots(q.x() + dx, dpmm)).append(',').append(dots(q.y(), dpmm));
          z.append("^BQN,2,").append(mag);
          z.append(fieldData(ecc(q.ecc()) + "A,", payload)).append("^FS\n");
        }
        case Element.Barcode b -> {
          String payload = Placeholders.render(b.data(), data);
          if (payload.isEmpty()) {
            continue;
          }
          int w = dots(b.w(), dpmm);
          int h = dots(b.h(), dpmm);
          z.append("^FO").append(dots(b.x() + dx, dpmm)).append(',').append(dots(b.y(), dpmm));
          if (b.symbology().equals("datamatrix")) {
            BitMatrix m = Codes.dataMatrix(payload);
            z.append("^BXN,").append(Codes.moduleDots(m.getWidth(), Math.min(w, h))).append(",200");
          } else {
            BitMatrix m = Codes.code128(payload);
            int module = Math.max(1, w / m.getWidth());
            z.append("^BY").append(module).append(",3,").append(h);
            z.append("^BCN,").append(h).append(",N,N,N");
          }
          z.append(fieldData("", payload)).append("^FS\n");
        }
        case Element.Text t -> text(z, t, dpmm, data, dx);
        case Element.Line l -> {
          int x1 = dots(Math.min(l.x1(), l.x2()) + dx, dpmm);
          int y1 = dots(Math.min(l.y1(), l.y2()), dpmm);
          int t = Math.max(1, dots(l.widthMm(), dpmm));
          int w = Math.max(t, dots(Math.abs(l.x2() - l.x1()), dpmm));
          int h = Math.max(t, dots(Math.abs(l.y2() - l.y1()), dpmm));
          z.append("^FO")
              .append(x1)
              .append(',')
              .append(y1)
              .append("^GB")
              .append(w)
              .append(',')
              .append(h)
              .append(',')
              .append(t)
              .append("^FS\n");
        }
        case Element.Rect r -> {
          int w = dots(r.w(), dpmm);
          int h = dots(r.h(), dpmm);
          int t = r.fill() ? Math.min(w, h) : Math.max(1, dots(r.widthMm(), dpmm));
          z.append("^FO")
              .append(dots(r.x() + dx, dpmm))
              .append(',')
              .append(dots(r.y(), dpmm))
              .append("^GB")
              .append(w)
              .append(',')
              .append(h)
              .append(',')
              .append(t)
              .append("^FS\n");
        }
        case Element.Image im -> {
          Layout one =
              new Layout(im.w(), 0, List.of(new Element.Image(0, 0, im.w(), im.h(), im.source())));
          BufferedImage img =
              RasterRenderer.render(one, im.w(), im.h(), RasterRenderer.Scale.uniform(dpi), data);
          z.append("^FO")
              .append(dots(im.x() + dx, dpmm))
              .append(',')
              .append(dots(im.y(), dpmm))
              .append(gfa(img))
              .append("^FS\n");
        }
        case Element.Repeat rep -> {
          for (int i = 0; i < rep.count(); i++) {
            elements(z, rep.elements(), dpmm, data, dx + i * rep.everyMm(), dpi);
          }
        }
      }
    }
  }

  private static void text(
      StringBuilder z, Element.Text t, double dpmm, Map<String, Object> data, double dx) {
    if (t.ifField() != null && Placeholders.value(t.ifField(), data).isEmpty()) {
      return;
    }
    String value = Placeholders.render(t.value(), data).replaceAll("\\s+", " ").trim();
    if (value.isEmpty()) {
      return;
    }
    boolean bold = t.font().endsWith("bold");
    int boxW = dots(t.w(), dpmm);
    int hd = dots(t.sizeMm(), dpmm);
    int minHd = Math.min(hd, dots(RasterRenderer.MIN_TEXT_MM, dpmm));
    boolean single = t.maxLines() <= 1;
    boolean plain = single && t.fit().equals("shrink") && "left".equals(t.align());
    if (!single && t.fit().equals("shrink")) {
      // several lines: the longest word must fit one line and the whole text the block
      String longest = "";
      for (String w : value.split(" ")) {
        longest = w.length() > longest.length() ? w : longest;
      }
      while (hd > minHd
          && (estimate(longest, width(hd, bold)) > boxW
              || estimate(value, width(hd, bold)) > (double) boxW * t.maxLines())) {
        hd--;
      }
    }
    if (single && t.fit().equals("shrink")) {
      while (hd > minHd && estimate(value, width(hd, bold)) > boxW) {
        hd--;
      }
      if (estimate(value, width(hd, bold)) > boxW) {
        while (value.length() > 1 && estimate(value + "…", width(hd, bold)) > boxW) {
          value = value.substring(0, value.length() - 1);
        }
        value = value.stripTrailing() + "…";
      }
    }
    int wd = width(hd, bold);
    if (t.invert()) {
      z.append("^FO")
          .append(dots(t.x() + dx, dpmm))
          .append(',')
          .append(dots(t.y(), dpmm))
          .append("^GB")
          .append(boxW)
          .append(',')
          .append(dots(t.h(), dpmm))
          .append(',')
          .append(dots(t.h(), dpmm))
          .append("^FS\n");
    }
    z.append("^FO").append(dots(t.x() + dx, dpmm)).append(',').append(dots(t.y(), dpmm));
    z.append("^A0N,").append(hd).append(',').append(wd);
    if (!plain) {
      int lines = Math.max(1, t.maxLines());
      z.append("^FB")
          .append(boxW)
          .append(',')
          .append(lines)
          .append(',')
          .append(lines > 1 ? 2 : 0)
          .append(',')
          .append(align(t.align()));
    }
    if (t.invert()) {
      z.append("^FR");
    }
    z.append("^FH^FD").append(escape(value)).append("^FS\n");
  }

  /** Font 0 width parameter: 0.9 of the height, one dot narrower for bold. */
  static int width(int hd, boolean bold) {
    return (int) Math.round(hd * 0.9) - (bold ? 1 : 0);
  }

  static double estimate(String s, int wd) {
    return s.codePointCount(0, s.length()) * FONT0_ADVANCE * wd;
  }

  private static String align(String a) {
    return switch (a == null ? "left" : a) {
      case "center" -> "C";
      case "right" -> "R";
      default -> "L";
    };
  }

  private static String ecc(String e) {
    return e == null ? "M" : e.toUpperCase(Locale.ROOT).substring(0, 1);
  }

  /**
   * {@code ^FD} for barcode and QR data: plain when the data holds none of {@code _ ^ ~} (so the
   * usual output stays as it is), otherwise {@code ^FH^FD} with {@link #escape}, so user text can
   * never end the field or start a printer command such as {@code ^XA} or {@code ~JR} (RELEASE-PREP
   * 5.4 "ZPL").
   */
  static String fieldData(String prefix, String payload) {
    if (payload.indexOf('_') < 0 && payload.indexOf('^') < 0 && payload.indexOf('~') < 0) {
      return "^FD" + prefix + payload;
    }
    return "^FH^FD" + prefix + escape(payload);
  }

  /** {@code ^FH} escaping (SPEC 6.4): _ → _5F first, then ^ → _5E and ~ → _7E. */
  public static String escape(String s) {
    return s.replace("_", "_5F").replace("^", "_5E").replace("~", "_7E");
  }

  static int dots(double mm, double dpmm) {
    return (int) Math.round(mm * dpmm);
  }

  private static Object num(Map<String, Object> m, String k, int def) {
    Object v = m.get(k);
    return v instanceof Number n ? n.intValue() : def;
  }

  /** {@code ^GFA} hex graphic of a 1-bit image (1 = black dot). */
  static String gfa(BufferedImage img) {
    int bytesPerRow = (img.getWidth() + 7) / 8;
    StringBuilder hex = new StringBuilder();
    for (int y = 0; y < img.getHeight(); y++) {
      for (int bx = 0; bx < bytesPerRow; bx++) {
        int b = 0;
        for (int bit = 0; bit < 8; bit++) {
          int x = bx * 8 + bit;
          if (x < img.getWidth() && (img.getRGB(x, y) & 0xFFFFFF) == 0) {
            b |= 0x80 >> bit;
          }
        }
        hex.append(String.format("%02X", b));
      }
    }
    int total = bytesPerRow * img.getHeight();
    return "^GFA," + total + "," + total + "," + bytesPerRow + "," + hex;
  }
}
