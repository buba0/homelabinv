package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.service.SettingDefs.Def;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** FIXES F-17 checks: every setting has a field; none needs JSON; search finds both retentions. */
class SettingDefsTest {

  /** Keys named in the first column of a spec's settings table. */
  static List<String> keys(Path spec, String heading) throws Exception {
    List<String> lines = Files.readAllLines(spec);
    List<String> out = new ArrayList<>();
    boolean in = false;
    Pattern code = Pattern.compile("`([a-z_][a-z0-9_.*]*)`");
    for (String l : lines) {
      if (l.startsWith("### ")) {
        in = l.startsWith(heading);
        continue;
      }
      if (in && l.startsWith("| `")) {
        String first = l.split("\\|")[1];
        Matcher m = code.matcher(first);
        while (m.find()) {
          out.add(m.group(1));
        }
      }
    }
    return out;
  }

  @Test
  void everySpecSettingHasAField() throws Exception {
    List<String> want = new ArrayList<>();
    want.addAll(keys(Path.of("../docs/design/SPEC.md"), "### 14.6"));
    want.addAll(keys(Path.of("../docs/design/SPEC-UPDATE.md"), "### 8.1"));
    assertThat(want).contains("currency", "trash.retention_days", "update.agent_window");
    List<String> have = SettingDefs.all().stream().map(Def::key).toList();
    for (String k : want) {
      if (SettingDefs.APP_WRITTEN.contains(k)) {
        continue;
      }
      if (k.endsWith(".*")) {
        String prefix = k.substring(0, k.length() - 1);
        assertThat(have).as(k).anyMatch(h -> h.startsWith(prefix));
        continue;
      }
      assertThat(have).as("a field for " + k).contains(k);
    }
    // the login source moved to config.toml (RELEASE-PREP 4.2); these two stay shared
    assertThat(have).contains("auth.auto_create", "auth.default_role");
    assertThat(have).doesNotContain("auth.schema", "auth.table", "auth.col.username");
  }

  @Test
  void fieldsAreOnKnownPagesWithHelp() {
    for (Def d : SettingDefs.all()) {
      assertThat(SettingDefs.PAGES).as(d.key()).contains(d.page());
      assertThat(d.label()).as(d.key()).isNotBlank();
      assertThat(d.help()).as(d.key()).isNotBlank();
      assertThat(d.help()).as(d.key()).doesNotContainIgnoringCase("json");
    }
  }

  @Test
  void searchingRetentionFindsBoth() {
    assertThat(SettingDefs.search("retention"))
        .extracting(Def::key)
        .contains("trash.retention_days", "jobs.retention_days");
  }

  @Test
  void validationAndDefaults() {
    Def days = SettingDefs.of("trash.retention_days").orElseThrow();
    assertThat(days.validate("abc")).isEqualTo("Enter a whole number");
    assertThat(days.validate("0")).contains("Between 1 and 3650");
    assertThat(days.validate("45")).isNull();
    assertThat(days.changedFromDefault("30")).isFalse();
    assertThat(days.changedFromDefault("45")).isTrue();
    Def price = SettingDefs.of("power.price_kwh").orElseThrow();
    assertThat(price.changedFromDefault("1.10")).isFalse();
    Def alerts = SettingDefs.of("warranty.alert_days").orElseThrow();
    assertThat(alerts.text(alerts.defaultValue())).isEqualTo("30, 7");
    assertThat(alerts.changedFromDefault("30,7")).isFalse();
    assertThat(alerts.validate("30, x")).contains("commas");
    Def window = SettingDefs.of("update.agent_window").orElseThrow();
    assertThat(window.validate("03:00-05:00")).isNull();
    assertThat(window.validate("3-5")).isNotNull();
    Def prefix = SettingDefs.of("tag.prefix").orElseThrow();
    assertThat(prefix.validate("hl")).isEqualTo("1 to 6 capital letters, e.g. INV");
    assertThat(SettingDefs.of("currency").orElseThrow().validate("EURO")).isNotNull();
  }
}
