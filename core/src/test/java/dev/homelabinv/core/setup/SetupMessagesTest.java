package dev.homelabinv.core.setup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/** RELEASE-PREP 4.2: a key missing from either language file fails the build. */
class SetupMessagesTest {
  static Properties load(String name) throws Exception {
    Properties p = new Properties();
    try (InputStream in =
        SetupMessagesTest.class.getResourceAsStream("/dev/homelabinv/core/setup/" + name)) {
      assertThat(in).as(name).isNotNull();
      p.load(in);
    }
    return p;
  }

  @Test
  void bothLanguagesHaveTheSameKeys() throws Exception {
    Properties en = load("messages.properties");
    Properties pl = load("messages_pl.properties");
    assertThat(pl.stringPropertyNames()).isEqualTo(en.stringPropertyNames());
    for (String k : en.stringPropertyNames()) {
      assertThat(en.getProperty(k)).as(k).isNotBlank();
      assertThat(pl.getProperty(k)).as(k).isNotBlank();
      // placeholders match, so a translation can't drop a value
      assertThat(placeholders(pl.getProperty(k))).as(k).isEqualTo(placeholders(en.getProperty(k)));
    }
  }

  @Test
  void languagesResolve() {
    assertThat(SetupMessages.forLanguage("pl").get("wizard.next")).isEqualTo("Dalej");
    assertThat(SetupMessages.forLanguage("en").get("wizard.next")).isEqualTo("Next");
    assertThat(SetupMessages.forLanguage("en").get("labels.intro", "INV"))
        .isEqualTo("New items get codes made of a prefix and a number, like INV-000001.");
    assertThat(SetupMessages.forLanguage("en").get("no.such.key")).isEqualTo("no.such.key");
  }

  static java.util.Set<String> placeholders(String s) {
    java.util.Set<String> out = new java.util.TreeSet<>();
    var m = java.util.regex.Pattern.compile("\\{\\d}").matcher(s);
    while (m.find()) {
      out.add(m.group());
    }
    return out;
  }
}
