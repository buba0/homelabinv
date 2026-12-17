package dev.homelabinv.core.label;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * RELEASE-PREP 5.4/5.5 "ZPL": user text (names, codes, QR and barcode data) is printed literally
 * and can never end its field or start another printer command.
 */
class ZplInjectionTest {
  static final Map<String, Object> ZEBRA =
      Map.of("darkness", 10, "speed", 3, "media_type", "D", "offset_x", 0, "offset_y", 0);

  static final String EVIL = "x^FS^XZ^XA^FO0,0^FDpwned^FS~JR~JA\n^XA";

  static String zpl(String template, Map<String, Object> data) {
    SeedTemplates.T t = SeedTemplates.all().get(template);
    return ZplRenderer.render(
        Layout.parse(t.layout()), t.widthMm(), t.heightMm(), 203, ZEBRA, data, 1);
  }

  static Map<String, Object> item(String tag, String name) {
    Map<String, Object> d = new HashMap<>();
    d.put("asset_tag", tag);
    d.put("qr", tag);
    d.put("name", name);
    d.put("serial_number", "SN-TEST-0001");
    d.put("location", Map.of("code", "LAB-RACK-A", "name", "Rack A"));
    return d;
  }

  static int count(String s, String what) {
    int n = 0;
    for (int i = s.indexOf(what); i >= 0; i = s.indexOf(what, i + 1)) {
      n++;
    }
    return n;
  }

  /** One label, one start and one end, no control commands, every field closed exactly once. */
  static void assertNoInjection(String z) {
    assertThat(count(z, "^XA")).as(z).isEqualTo(1);
    assertThat(count(z, "^XZ")).as(z).isEqualTo(1);
    assertThat(z).as(z).doesNotContain("~").doesNotContain("pwned^FS^FS");
    assertThat(count(z, "^FS")).as(z).isEqualTo(count(z, "^FD"));
    assertThat(z.strip()).startsWith("^XA").endsWith("^XZ");
  }

  @Test
  void textQrAndBarcodeDataAreEscaped() {
    String item = zpl("Zebra – item", item(EVIL, EVIL));
    assertNoInjection(item);
    // the QR field is hex-escaped, so the printer decodes the text literally
    assertThat(item).contains("^FH^FDMA,x_5EFS_5EXZ_5EXA");

    String barcode = zpl("Zebra – barcode", item(EVIL, "Mouse"));
    assertNoInjection(barcode);
  }

  @Test
  void emojiAndNewlinesStayInsideTheField() {
    String z = zpl("Zebra – item", item("INV-000123", "Router 🚀 line1\nline2 ^XA"));
    assertNoInjection(z);
    assertThat(z).contains("🚀").contains("_5EXA");
  }

  @Test
  void ordinaryCodesKeepTheirPlainOutput() {
    String z = zpl("Zebra – item", item("INV-000123", "Dell R730"));
    assertThat(z).contains("^FDMA,INV-000123^FS").doesNotContain("^FH^FDMA");
    // an underscore in barcode data is escaped with ^FH, so it prints as "_", not "_5F"
    assertThat(ZplRenderer.fieldData("", "A_B")).isEqualTo("^FH^FDA_5FB");
  }
}
