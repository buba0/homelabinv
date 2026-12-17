package dev.homelabinv.core.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.domain.Condition;
import dev.homelabinv.core.domain.Status;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** FIXES F-16: every code users see has a readable name. */
class LabelsTest {
  @Test
  void everyEnumValueHasAnEntry() {
    List<String> missing = new ArrayList<>();
    Labels.ENUMS.forEach(
        (kind, type) -> {
          for (Enum<?> e : type.getEnumConstants()) {
            String code = e.name().toLowerCase(Locale.ROOT);
            if (!Labels.has(kind, code)) {
              missing.add(kind + "." + code);
            }
            assertThat(Labels.of(e)).doesNotContain("_");
          }
        });
    assertThat(missing).isEmpty();
  }

  @Test
  void namesAndParsing() {
    assertThat(Labels.of(Status.IN_STOCK)).isEqualTo("In stock");
    assertThat(Labels.of(Status.DEPLOYED)).isEqualTo("In use");
    assertThat(Labels.of("history_action", "status_change")).isEqualTo("Status changed");
    assertThat(Labels.of("whatever", "power_on_hours")).isEqualTo("Power on hours");
    assertThat(Status.parse("in stock")).isEqualTo(Status.IN_STOCK);
    assertThat(Status.parse("In use")).isEqualTo(Status.DEPLOYED);
    assertThat(Status.parse("in_stock")).isEqualTo(Status.IN_STOCK);
    assertThat(Condition.parse("Like new")).isEqualTo(Condition.LIKE_NEW);
  }
}
