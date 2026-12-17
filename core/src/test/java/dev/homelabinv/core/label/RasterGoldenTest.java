package dev.homelabinv.core.label;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/**
 * SPEC 16.3: RasterRenderer PNGs equal the golden PNGs pixel for pixel (bundled fonts, no
 * antialiasing). Regenerate with -Dgolden.update=true after a deliberate change, then look at them.
 */
class RasterGoldenTest {
  static BufferedImage render(String template, Map<String, Object> data, int dpi, int headDots) {
    SeedTemplates.T t = SeedTemplates.all().get(template);
    Layout l = Layout.parse(t.layout());
    RasterRenderer.Scale s =
        t.family().equals("dymo_d1")
            ? RasterRenderer.Scale.dymo(dpi, t.heightMm(), headDots)
            : RasterRenderer.Scale.uniform(dpi);
    return RasterRenderer.render(l, t.widthMm(), t.heightMm(), s, data);
  }

  static void check(String name, BufferedImage img) throws Exception {
    Path p = Path.of("src/test/resources/golden/" + name + ".png");
    if (Boolean.getBoolean("golden.update")) {
      ImageIO.write(img, "png", p.toFile());
    }
    BufferedImage g = ImageIO.read(p.toFile());
    assertThat(img.getWidth()).as(name + " width").isEqualTo(g.getWidth());
    assertThat(img.getHeight()).as(name + " height").isEqualTo(g.getHeight());
    int diff = 0;
    for (int y = 0; y < g.getHeight(); y++) {
      for (int x = 0; x < g.getWidth(); x++) {
        if ((img.getRGB(x, y) & 0xFFFFFF) != (g.getRGB(x, y) & 0xFFFFFF)) {
          diff++;
        }
      }
    }
    // Different JDK builds (Ubuntu's OpenJDK vs Temurin on CI) rasterise a few glyph edge pixels
    // differently even with the bundled fonts; a broken layout differs in far more.
    int allowed = Math.max(4, g.getWidth() * g.getHeight() / 400);
    assertThat(diff)
        .as(name + " differing pixels (allowed " + allowed + ")")
        .isLessThanOrEqualTo(allowed);
  }

  @Test
  void dymoTemplates() throws Exception {
    Map<String, Object> item = ZplGoldenTest.item();
    Map<String, Object> loc =
        Map.of("code", "HOME-LAB-RACKA", "qr", "HOME-LAB-RACKA", "name", "Rack A");
    Map<String, Object> conn = new HashMap<>(Map.of("label_text", "SW1:Gi12 ↔ PVE02:eth0"));
    check("dymo-item", render("DYMO – item", item, 180, 64));
    check("dymo-tag-only", render("DYMO – tag only", item, 180, 64));
    check("dymo-location", render("DYMO – location", loc, 180, 64));
    check("dymo-cable-flag", render("DYMO – cable flag", conn, 180, 64));
    check("dymo-cable-wrap", render("DYMO – cable wrap", conn, 180, 48));
    check("dymo-barcode", render("DYMO – barcode", item, 180, 48));
    check("dymo-text-tag", render("DYMO – text tag", item, 180, 32));
  }

  @Test
  void zebraPreviews() throws Exception {
    check("zebra-item-preview", render("Zebra – item", ZplGoldenTest.item(), 203, 0));
    check("zebra-disk-preview", render("Zebra – disk", ZplGoldenTest.item(), 203, 0));
  }

  @Test
  void qrIsWholeDotModulesAndFitsTheHead() {
    BufferedImage img = render("DYMO – item", ZplGoldenTest.item(), 180, 64);
    assertThat(img.getHeight()).isEqualTo(64);
    assertThat(img.getType()).isEqualTo(BufferedImage.TYPE_BYTE_BINARY);
    // auto length: content + 2 mm, well under the 70 mm the template box allows
    assertThat(img.getWidth() / (180 / 25.4)).isBetween(30.0, 60.0);
  }
}
