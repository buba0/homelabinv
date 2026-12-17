package dev.homelabinv.core.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** RELEASE-PREP 5.4/5.5 "CSV export": cells a spreadsheet would run come out as text. */
class CsvInjectionTest {
  @Test
  void formulaCellsGetAnApostrophe() {
    assertThat(Csv.field("=HYPERLINK(\"http://evil.example/\",\"click\")"))
        .isEqualTo("\"'=HYPERLINK(\"\"http://evil.example/\"\",\"\"click\"\")\"");
    assertThat(Csv.field("=1+1")).isEqualTo("'=1+1");
    assertThat(Csv.field("+cmd|' /C calc'!A0")).isEqualTo("'+cmd|' /C calc'!A0");
    assertThat(Csv.field("-2+3")).isEqualTo("'-2+3");
    assertThat(Csv.field("@SUM(A1:A2)")).isEqualTo("'@SUM(A1:A2)");
    assertThat(Csv.field("\t=1")).isEqualTo("'\t=1");
    assertThat(Csv.field("\r=1")).isEqualTo("\"'\r=1\"");
  }

  @Test
  void numbersAndOrdinaryTextStayAsTheyAre() {
    assertThat(Csv.field("-12.5")).isEqualTo("-12.5");
    assertThat(Csv.field("+3")).isEqualTo("+3");
    assertThat(Csv.field("1,5")).isEqualTo("\"1,5\"");
    assertThat(Csv.field("INV-000123")).isEqualTo("INV-000123");
    assertThat(Csv.field("a=b")).isEqualTo("a=b");
    assertThat(Csv.field("")).isEmpty();
  }

  @Test
  void importReadsBackWhatExportWrote() {
    List<String> row = List.of("=HYPERLINK(\"x\")", "-5", "@home", "plain", "'quoted");
    String line = Csv.line(row);
    assertThat(Csv.parse(line, Csv.detect(line))).containsExactly(row);
  }
}
