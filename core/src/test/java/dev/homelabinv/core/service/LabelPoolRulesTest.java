package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.LabelPoolService.State;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** PENDING-LABELS 10.2 unit tests: typed codes (5.1), the state machine (2.2), drafts (8.2). */
class LabelPoolRulesTest {
  @ParameterizedTest
  @CsvSource({
    "HL-000612, HL-000612",
    "hl-000612, HL-000612",
    "HL-612, HL-000612",
    "hl612, HL-000612",
    "' HL-612 ', HL-000612",
    "CBL-7, CBL-000007"
  })
  void codeForms(String typed, String code) {
    assertThat(LabelPoolService.normaliseTyped(typed, 6)).isEqualTo(code);
  }

  @ParameterizedTest
  @ValueSource(strings = {"HL-", "-612", "HL-0000612", "HL 612", "", "H1-612", "TOOLONGPREFIX-1"})
  void junkIsNotACode(String typed) {
    assertThat(LabelPoolService.normaliseTyped(typed, 6)).isNull();
  }

  /** The 2.2 table, written out once more: every listed move is allowed, every other is refused. */
  @Test
  void stateMachineMatchesTheTable() {
    Map<State, Set<State>> table =
        Map.of(
            State.RESERVED, EnumSet.of(State.PENDING, State.VOIDED, State.FILLED),
            State.PENDING, EnumSet.of(State.FILLED, State.VOIDED, State.RESERVED),
            State.VOIDED, EnumSet.of(State.PENDING, State.RESERVED),
            State.FILLED, EnumSet.of(State.PENDING, State.RETIRED),
            State.RETIRED, EnumSet.of(State.PENDING));
    for (State from : State.values()) {
      for (State to : State.values()) {
        assertThat(LabelPoolService.allowed(from, to))
            .as("%s → %s", from, to)
            .isEqualTo(table.get(from).contains(to));
      }
    }
  }

  @Test
  void draftKeepsUnknownKeysAndRoundTrips() {
    LabelDraft d =
        LabelDraft.parse("{\"v\":1,\"name\":\"Switch\",\"rack_u\":12,\"x_future\":{\"a\":1}}");
    assertThat(d.text(LabelDraft.NAME)).isEqualTo("Switch");
    assertThat(d.integer(LabelDraft.RACK_U)).isEqualTo(12);
    LabelDraft again = LabelDraft.parse(d.with(LabelDraft.SERIAL, "FOC1").json());
    assertThat(again.json()).contains("x_future");
    assertThat(again.text(LabelDraft.SERIAL)).isEqualTo("FOC1");
    assertThat(again.with(LabelDraft.SERIAL, " ").text(LabelDraft.SERIAL)).isNull();
    assertThat(LabelDraft.empty().isEmpty()).isTrue();
    UUID loc = UUID.randomUUID();
    assertThat(LabelDraft.empty().with(LabelDraft.LOCATION, loc).itemFields())
        .containsEntry("location_id", loc.toString());
  }

  @Test
  void draftLimitsAndMerge() {
    assertThatThrownBy(() -> LabelDraft.parse("[1]")).isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> LabelDraft.parse("{oops")).isInstanceOf(ValidationException.class);
    LabelDraft a = LabelDraft.empty().with(LabelDraft.NAME, "a").with(LabelDraft.NOTE, "n");
    LabelDraft b = LabelDraft.empty().with(LabelDraft.NAME, "b");
    assertThat(a.merge(b).text(LabelDraft.NAME)).isEqualTo("b");
    assertThat(a.merge(b).text(LabelDraft.NOTE)).isEqualTo("n");
    assertThat(a.summary("Network switch")).isEqualTo("a · Network switch · n");
  }
}
