package dev.homelabinv.core.label;

import com.google.zxing.common.BitMatrix;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Java2D renderer (SPEC 6.4): a 1-bit image at the printer's dpi, antialiasing off, bundled DejaVu
 * fonts. Used for the DYMO, the PDF sheet and every on-screen preview.
 *
 * <p>DYMO: x and lengths along the tape are in mm at the printer's dpi; y and heights are scaled so
 * the template height (the tape width) maps onto the print head ({@code head_dots}), because the
 * head covers less than the tape (SPEC 6.3: 12 mm tape ≈ 64 dots).
 */
public final class RasterRenderer {
  /** Smallest text cap height when shrinking (SPEC 6.4: 1.6 mm). */
  static final double MIN_TEXT_MM = 1.6;

  private RasterRenderer() {}

  /** Render parameters: dots per mm along x and y, the image height (null = template height). */
  public record Scale(double dpmmX, double dpmmY, Integer heightDots) {
    public static Scale uniform(int dpi) {
      return new Scale(dpi / 25.4, dpi / 25.4, null);
    }

    /** DYMO: x at dpi, y squeezed onto the head. */
    public static Scale dymo(int dpi, double tapeMm, int headDots) {
      return new Scale(dpi / 25.4, headDots / tapeMm, headDots);
    }
  }

  /** Renders a template. {@code widthMm} null = continuous tape (length from the layout). */
  public static BufferedImage render(
      Layout layout, Double widthMm, double heightMm, Scale s, Map<String, Object> data) {
    int h = s.heightDots() != null ? s.heightDots() : (int) Math.round(heightMm * s.dpmmY());
    double lengthMm;
    if (widthMm != null) {
      lengthMm = widthMm;
    } else if (layout.lengthMm() != null) {
      lengthMm = layout.lengthMm();
    } else {
      lengthMm = contentEnd(layout.elements(), s, data, 0) + 2.0; // "auto": content + 2 mm
    }
    int w = Math.max(1, (int) Math.round(lengthMm * s.dpmmX()));
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_BINARY);
    Graphics2D g = img.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
    g.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
    g.setRenderingHint(
        RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
    g.setColor(Color.WHITE);
    g.fillRect(0, 0, w, h);
    g.setColor(Color.BLACK);
    draw(g, layout.elements(), s, data, 0);
    g.dispose();
    return img;
  }

  private static void draw(
      Graphics2D g, List<Element> elements, Scale s, Map<String, Object> data, double dx) {
    for (Element e : elements) {
      switch (e) {
        case Element.Qr q -> {
          String payload = Placeholders.render(q.data(), data);
          if (payload.isEmpty()) {
            continue;
          }
          BitMatrix m = Codes.qr(payload, q.ecc());
          int box = (int) Math.floor(Math.min(q.size() * s.dpmmX(), q.size() * s.dpmmY()));
          int md = Codes.moduleDots(m.getWidth(), box);
          int px = x(q.x() + dx, s);
          int py =
              y(q.y(), s) + (int) Math.floor((q.size() * s.dpmmY() - m.getHeight() * md) / 2.0);
          if (s.heightDots() != null) {
            py = Math.max(0, Math.min(py, s.heightDots() - m.getHeight() * md));
          }
          for (int yy = 0; yy < m.getHeight(); yy++) {
            for (int xx = 0; xx < m.getWidth(); xx++) {
              if (m.get(xx, yy)) {
                g.fillRect(px + xx * md, py + yy * md, md, md);
              }
            }
          }
        }
        case Element.Barcode b -> {
          String payload = Placeholders.render(b.data(), data);
          if (payload.isEmpty()) {
            continue;
          }
          int bw = (int) Math.round(b.w() * s.dpmmX());
          int bh = (int) Math.round(b.h() * s.dpmmY());
          int bx = x(b.x() + dx, s);
          int by = y(b.y(), s);
          if (b.symbology().equals("datamatrix")) {
            BitMatrix m = Codes.dataMatrix(payload);
            int md = Codes.moduleDots(Math.max(m.getWidth(), m.getHeight()), Math.min(bw, bh));
            for (int yy = 0; yy < m.getHeight(); yy++) {
              for (int xx = 0; xx < m.getWidth(); xx++) {
                if (m.get(xx, yy)) {
                  g.fillRect(bx + xx * md, by + yy * md, md, md);
                }
              }
            }
          } else {
            BitMatrix m = Codes.code128(payload);
            int md = Math.max(1, bw / m.getWidth());
            int off = (bw - m.getWidth() * md) / 2;
            for (int xx = 0; xx < m.getWidth(); xx++) {
              if (m.get(xx, 0)) {
                g.fillRect(bx + off + xx * md, by, md, bh);
              }
            }
          }
        }
        case Element.Text t -> text(g, t, s, data, dx);
        case Element.Line l -> {
          g.setStroke(new BasicStroke((float) Math.max(1, l.widthMm() * s.dpmmY())));
          g.drawLine(x(l.x1() + dx, s), y(l.y1(), s), x(l.x2() + dx, s), y(l.y2(), s));
        }
        case Element.Rect r -> {
          int rx = x(r.x() + dx, s);
          int ry = y(r.y(), s);
          int rw = (int) Math.round(r.w() * s.dpmmX());
          int rh = (int) Math.round(r.h() * s.dpmmY());
          if (r.fill()) {
            g.fillRect(rx, ry, rw, rh);
          } else {
            int lw = (int) Math.max(1, Math.round(r.widthMm() * s.dpmmY()));
            for (int k = 0; k < lw; k++) {
              g.drawRect(rx + k, ry + k, rw - 1 - 2 * k, rh - 1 - 2 * k);
            }
          }
        }
        case Element.Image im -> {
          Object icon = data.get("_icon");
          if (icon instanceof BufferedImage bi) {
            g.drawImage(
                bi,
                x(im.x() + dx, s),
                y(im.y(), s),
                (int) Math.round(im.w() * s.dpmmX()),
                (int) Math.round(im.h() * s.dpmmY()),
                null);
          }
        }
        case Element.Repeat rep -> {
          for (int i = 0; i < rep.count(); i++) {
            draw(g, rep.elements(), s, data, dx + i * rep.everyMm());
          }
        }
      }
    }
  }

  static int x(double mm, Scale s) {
    return (int) Math.round(mm * s.dpmmX());
  }

  static int y(double mm, Scale s) {
    return (int) Math.round(mm * s.dpmmY());
  }

  /** Lines of text with the font that fits the box (fit rules from SPEC 6.4). */
  record Fitted(Font font, List<String> lines, int lineHeight) {}

  static Fitted fit(Element.Text t, String value, Scale s, FontMetricsSource fm) {
    double cap = t.sizeMm() * s.dpmmY();
    double minCap = Math.min(cap, MIN_TEXT_MM * s.dpmmY());
    int boxW = (int) Math.round(t.w() * s.dpmmX());
    int boxH = (int) Math.round(t.h() * s.dpmmY());
    int maxLines = Math.max(1, t.maxLines());
    while (true) {
      Font f = Fonts.forCapHeight(t.font(), cap);
      FontMetrics m = fm.metrics(f);
      List<String> lines =
          t.fit().equals("clip") && maxLines == 1 ? List.of(value) : wrap(value, m, boxW, maxLines);
      boolean fits =
          lines.size() <= maxLines
              && lines.stream().allMatch(l -> m.stringWidth(l) <= boxW)
              && (lines.size() == 1 || lines.size() * m.getHeight() <= boxH + m.getDescent());
      boolean joined = String.join(" ", lines).equals(value.replaceAll("\\s+", " ").trim());
      if ((fits && joined) || !t.fit().equals("shrink") || cap <= minCap) {
        List<String> out = new ArrayList<>(lines.subList(0, Math.min(lines.size(), maxLines)));
        if (!t.fit().equals("clip")) {
          // ellipsis on the last line when the text didn't fit
          boolean cut = !joined || out.size() < lines.size();
          int last = out.size() - 1;
          if (cut || m.stringWidth(out.get(last)) > boxW) {
            out.set(last, ellipsize(out.get(last), m, boxW));
          }
        }
        return new Fitted(f, out, m.getHeight());
      }
      cap = Math.max(minCap, cap - 0.5);
    }
  }

  /** Measures fonts; the default draws into a 1x1 image. */
  interface FontMetricsSource {
    FontMetrics metrics(Font f);
  }

  private static final BufferedImage SCRATCH =
      new BufferedImage(1, 1, BufferedImage.TYPE_BYTE_BINARY);

  static FontMetrics defaultMetrics(Font f) {
    Graphics2D g = SCRATCH.createGraphics();
    g.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
    g.setRenderingHint(
        RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
    FontMetrics m = g.getFontMetrics(f);
    g.dispose();
    return m;
  }

  private static void text(
      Graphics2D g, Element.Text t, Scale s, Map<String, Object> data, double dx) {
    if (t.ifField() != null && Placeholders.value(t.ifField(), data).isEmpty()) {
      return;
    }
    String value = Placeholders.render(t.value(), data).replaceAll("\\s+", " ").trim();
    if (value.isEmpty()) {
      return;
    }
    Fitted ft = fit(t, value, s, RasterRenderer::defaultMetrics);
    int bx = x(t.x() + dx, s);
    int by = y(t.y(), s);
    int bw = (int) Math.round(t.w() * s.dpmmX());
    int bh = (int) Math.round(t.h() * s.dpmmY());
    java.awt.Shape oldClip = g.getClip();
    // clip sideways to the box; let descenders and a second line use the space below it
    g.clipRect(
        bx,
        ft.lines().size() > 1 ? 0 : by,
        bw,
        ft.lines().size() > 1 ? Integer.MAX_VALUE / 2 : bh + (int) Math.ceil(bh * 0.25));
    if (t.invert()) {
      g.fillRect(bx, by, bw, bh);
      g.setColor(Color.WHITE);
    }
    g.setFont(ft.font());
    FontMetrics m = g.getFontMetrics();
    int cap = (int) Math.round(Fonts.capRatio(t.font()) * ft.font().getSize2D());
    int step = cap + Math.max(2, (int) Math.round(cap * 0.45)); // like ZPL: line = cap + spacing
    int total = cap + (ft.lines().size() - 1) * step;
    int top = by + Math.max(0, (bh - total) / 2);
    for (int i = 0; i < ft.lines().size(); i++) {
      String line = ft.lines().get(i);
      int lw = m.stringWidth(line);
      int lx =
          switch (t.align()) {
            case "center" -> bx + (bw - lw) / 2;
            case "right" -> bx + bw - lw;
            default -> bx;
          };
      g.drawString(line, lx, top + cap + i * step);
    }
    g.setColor(Color.BLACK);
    g.setClip(oldClip);
  }

  static List<String> wrap(String value, FontMetrics m, int width, int maxLines) {
    List<String> lines = new ArrayList<>();
    StringBuilder cur = new StringBuilder();
    for (String word : value.split(" ")) {
      String next = cur.isEmpty() ? word : cur + " " + word;
      if (m.stringWidth(next) <= width || cur.isEmpty()) {
        cur.setLength(0);
        cur.append(next);
      } else {
        lines.add(cur.toString());
        cur.setLength(0);
        cur.append(word);
      }
    }
    if (!cur.isEmpty()) {
      lines.add(cur.toString());
    }
    return lines;
  }

  static String ellipsize(String s, FontMetrics m, int width) {
    if (m.stringWidth(s) <= width) {
      return s;
    }
    String e = "…";
    int n = s.length();
    while (n > 0 && m.stringWidth(s.substring(0, n) + e) > width) {
      n--;
    }
    return s.substring(0, n).stripTrailing() + e;
  }

  /** Right edge of the drawn content in mm (DYMO "auto" length). */
  static double contentEnd(List<Element> elements, Scale s, Map<String, Object> data, double dx) {
    double end = 0;
    for (Element e : elements) {
      double r =
          switch (e) {
            case Element.Qr q -> {
              String p = Placeholders.render(q.data(), data);
              if (p.isEmpty()) {
                yield 0;
              }
              BitMatrix m = Codes.qr(p, q.ecc());
              int box = (int) Math.floor(Math.min(q.size() * s.dpmmX(), q.size() * s.dpmmY()));
              yield q.x() + dx + m.getWidth() * Codes.moduleDots(m.getWidth(), box) / s.dpmmX();
            }
            case Element.Barcode b -> b.x() + dx + b.w();
            case Element.Text t -> {
              if (t.ifField() != null && Placeholders.value(t.ifField(), data).isEmpty()) {
                yield 0;
              }
              String v = Placeholders.render(t.value(), data).replaceAll("\\s+", " ").trim();
              if (v.isEmpty()) {
                yield 0;
              }
              Fitted ft = fit(t, v, s, RasterRenderer::defaultMetrics);
              FontMetrics m = defaultMetrics(ft.font());
              int widest = ft.lines().stream().mapToInt(m::stringWidth).max().orElse(0);
              yield t.x() + dx + Math.min(t.w(), widest / s.dpmmX());
            }
            case Element.Line l -> Math.max(l.x1(), l.x2()) + dx;
            case Element.Rect r2 -> r2.x() + dx + r2.w();
            case Element.Image im -> im.x() + dx + im.w();
            case Element.Repeat rep -> {
              double m = 0;
              for (int i = 0; i < rep.count(); i++) {
                m = Math.max(m, contentEnd(rep.elements(), s, data, dx + i * rep.everyMm()));
              }
              yield m;
            }
          };
      end = Math.max(end, r);
    }
    return end;
  }
}
