package dev.homelabinv.core.label;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * SPEC 16.3 "Label golden tests": ZplRenderer output for the built-in Zebra templates equals the
 * files in src/test/resources/golden/*.zpl. zebra-item.zpl is the reference ZPL copied from SPEC
 * 6.5; the others were reviewed once and pin the output against regressions.
 */
class ZplGoldenTest {
  static final Map<String, Object> ZEBRA =
      Map.of("darkness", 10, "speed", 3, "media_type", "D", "offset_x", 0, "offset_y", 0);

  static Map<String, Object> item() {
    Map<String, Object> d = new HashMap<>();
    d.put("asset_tag", "HL-000123");
    d.put("qr", "HL-000123");
    d.put("name", "Dell R730 #2");
    d.put("serial_number", "CN0X1234");
    d.put("hostname", "pve02");
    d.put("primary_ip", "192.168.1.12");
    d.put("model", "PowerEdge R730");
    d.put("manufacturer", Map.of("name", "Dell"));
    d.put("location", Map.of("code", "HOME-LAB-RACKA", "name", "Rack A"));
    d.put("purchase", Map.of("order_date", LocalDate.of(2025, 3, 14), "vendor", "Shop"));
    d.put("custom", Map.of("capacity_bytes", 8_001_563_222_016L, "zfs_pool", "tank"));
    return d;
  }

  static String zpl(String template, Map<String, Object> data) {
    SeedTemplates.T t = SeedTemplates.all().get(template);
    return ZplRenderer.render(
        Layout.parse(t.layout()), t.widthMm(), t.heightMm(), 203, ZEBRA, data, 1);
  }

  /** Golden file content; with -Dgolden.update=true the actual output is written instead. */
  static String golden(String name, String actual) throws Exception {
    Path p = Path.of("src/test/resources/golden/" + name);
    if (Boolean.getBoolean("golden.update") && !name.equals("zebra-item.zpl")) {
      Files.writeString(p, actual);
    }
    return Files.readString(p);
  }

  static void check(String golden, String actual) throws Exception {
    assertThat(actual).isEqualTo(golden(golden, actual));
  }

  @Test
  void zebraItemMatchesTheSpecReference() throws Exception {
    check("zebra-item.zpl", zpl("Zebra – item", item()));
  }

  @Test
  void otherZebraTemplates() throws Exception {
    Map<String, Object> loc =
        Map.of("code", "HOME-LAB-RACKA", "qr", "HOME-LAB-RACKA", "name", "Rack A", "type", "rack");
    Map<String, Object> blank = Map.of("asset_tag", "HL-000500", "qr", "HL-000500");
    check("zebra-disk.zpl", zpl("Zebra – disk", item()));
    check("zebra-server.zpl", zpl("Zebra – server", item()));
    check("zebra-location.zpl", zpl("Zebra – location", loc));
    check("zebra-blank-tag.zpl", zpl("Zebra – blank tag", blank));
    check("zebra-barcode.zpl", zpl("Zebra – barcode", item()));
  }

  @Test
  void escapingAndPolishLetters() {
    assertThat(ZplRenderer.escape("a_b^c~d")).isEqualTo("a_5Fb_5Ec_7Ed");
    Map<String, Object> d = item();
    d.put("name", "Dysk łączący_^~");
    assertThat(zpl("Zebra – item", d)).contains("^FDDysk łączący_5F_5E_7E^FS").contains("^CI28");
  }

  @Test
  void ifSkipsEmptyFieldsAndShrinkCuts() {
    Map<String, Object> d = item();
    d.remove("serial_number");
    assertThat(zpl("Zebra – item", d)).doesNotContain("S/N");
    d.put("asset_tag", "HL-000123-VERY-LONG-TAG-THAT-CANNOT-FIT");
    String z = zpl("Zebra – item", d);
    assertThat(z).contains("…^FS");
  }
}
