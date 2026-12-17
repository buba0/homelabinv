package dev.homelabinv.core.update;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.db.SchemaState.Kind;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** SPEC-UPDATE 6.1 (every row) and 5.4 (rules 1–5) without a database. */
class UpdateRulesTest {
  static final ZoneId WAW = ZoneId.of("Europe/Warsaw");

  @Test
  void schemaGateTable() {
    // db = own
    assertThat(new SchemaState(7, 7, 6, 6).kind()).isEqualTo(Kind.CURRENT);
    // db > own, own >= min_client (expand-only): normal + update hint
    SchemaState expand = new SchemaState(8, 7, 6, 6);
    assertThat(expand.kind()).isEqualTo(Kind.CURRENT);
    assertThat(expand.updateHint()).isTrue();
    // db > own, own < min_client (contract): read-only, update required
    assertThat(new SchemaState(8, 7, 6, 8).kind()).isEqualTo(Kind.NEWER);
    assertThat(new SchemaState(8, 7, 6, 8).writable()).isFalse();
    // db < own min_schema: wait for the migration
    assertThat(new SchemaState(5, 7, 6, 5).kind()).isEqualTo(Kind.OLDER);
    // own min_schema <= db < own schema: tolerated
    assertThat(new SchemaState(6, 7, 6, 5).kind()).isEqualTo(Kind.CURRENT);
    assertThat(new SchemaState(6, 7, 6, 5).updateHint()).isFalse();
    // empty
    assertThat(new SchemaState(0, 7, 6, 5).kind()).isEqualTo(Kind.EMPTY);
    // unknown min_client keeps the old strict rule
    assertThat(new SchemaState(8, 7).kind()).isEqualTo(Kind.NEWER);
  }

  static ReleaseManifest m(String version, boolean auto, int schema, Instant released) {
    return new ReleaseManifest(
        1,
        version,
        "stable",
        released,
        schema,
        schema,
        "1.0.0",
        false,
        auto,
        "",
        List.of(
            new ReleaseManifest.Asset(
                "homelabinv-cli-" + version + ".jar",
                "cli_jar",
                "any",
                "any",
                10,
                "a".repeat(64))));
  }

  static UpdateChecker.Offer offer(ReleaseManifest m) {
    return new UpdateChecker.Offer(true, m, m.cliJar().orElseThrow(), null, false, null);
  }

  static final AppVersion RUNNING = new AppVersion("1.4.1", "c", "t", 7, 7);
  static final AgentUpdater.Rules RULES =
      new AgentUpdater.Rules(
          "auto", LocalTime.of(3, 0), LocalTime.of(5, 0), 24, WAW, "agent", null);

  static ZonedDateTime at(String isoLocal) {
    return ZonedDateTime.of(java.time.LocalDateTime.parse(isoLocal), WAW);
  }

  /** A time inside this agent's slot of the window. */
  static ZonedDateTime inSlot(String agent, String day) {
    int off = AgentUpdater.minuteOffset(agent, RULES);
    return at(day + "T03:00").plusMinutes(off);
  }

  @Test
  void agentRules() {
    Instant old = Instant.parse("2026-12-01T10:00:00Z");
    ZonedDateTime ok = inSlot("pi-dymo", "2026-12-06");
    var d =
        AgentUpdater.decide(
            RULES,
            offer(m("1.4.2", true, 7, old)),
            RUNNING,
            7,
            true,
            false,
            null,
            "pi-dymo",
            ok,
            false);
    assertThat(d.install()).isTrue();
    assertThat(d.state()).isEqualTo("restarting");
    // rule 1: not for agents / new MAJOR
    assertThat(
            AgentUpdater.decide(
                    RULES,
                    offer(m("1.4.2", false, 7, old)),
                    RUNNING,
                    7,
                    true,
                    false,
                    null,
                    "pi-dymo",
                    ok,
                    false)
                .install())
        .isFalse();
    assertThat(
            AgentUpdater.decide(
                    RULES,
                    offer(m("2.0.0", true, 7, old)),
                    RUNNING,
                    7,
                    true,
                    false,
                    null,
                    "pi-dymo",
                    ok,
                    false)
                .install())
        .isFalse();
    assertThat(
            AgentUpdater.decide(
                    RULES,
                    offer(m("2.0.0", true, 7, old)),
                    RUNNING,
                    7,
                    true,
                    true,
                    null,
                    "pi-dymo",
                    ok,
                    false)
                .install())
        .isTrue();
    // rule 2: migration pending, except for the migrate agent
    var pending =
        AgentUpdater.decide(
            RULES,
            offer(m("1.5.0", true, 8, old)),
            RUNNING,
            7,
            true,
            false,
            null,
            "pi-dymo",
            ok,
            false);
    assertThat(pending.install()).isFalse();
    assertThat(pending.reason()).contains("migration");
    assertThat(
            AgentUpdater.decide(
                    RULES,
                    offer(m("1.5.0", true, 8, old)),
                    RUNNING,
                    7,
                    true,
                    false,
                    null,
                    "pi-dymo",
                    ok,
                    true)
                .install())
        .isTrue();
    // rule 3: too young (Update now skips it)
    Instant young = ok.toInstant().minusSeconds(3600);
    assertThat(
            AgentUpdater.decide(
                    RULES,
                    offer(m("1.4.2", true, 7, young)),
                    RUNNING,
                    7,
                    true,
                    false,
                    null,
                    "pi-dymo",
                    ok,
                    false)
                .state())
        .isEqualTo("waiting for window");
    assertThat(
            AgentUpdater.decide(
                    RULES,
                    offer(m("1.4.2", true, 7, young)),
                    RUNNING,
                    7,
                    true,
                    true,
                    null,
                    "pi-dymo",
                    ok,
                    false)
                .install())
        .isTrue();
    // rule 4: outside the window
    assertThat(
            AgentUpdater.decide(
                    RULES,
                    offer(m("1.4.2", true, 7, old)),
                    RUNNING,
                    7,
                    true,
                    false,
                    null,
                    "pi-dymo",
                    at("2026-12-06T12:00"),
                    false)
                .state())
        .isEqualTo("waiting for window");
    assertThat(
            AgentUpdater.decide(
                    RULES,
                    offer(m("1.4.2", true, 7, old)),
                    RUNNING,
                    7,
                    true,
                    false,
                    null,
                    "pi-dymo",
                    at("2026-12-06T05:00"),
                    false)
                .install())
        .isFalse();
    // rule 5: busy, even when urgent
    assertThat(
            AgentUpdater.decide(
                    RULES,
                    offer(m("1.4.2", true, 7, old)),
                    RUNNING,
                    7,
                    false,
                    true,
                    null,
                    "pi-dymo",
                    ok,
                    false)
                .install())
        .isFalse();
    // failed before: not again unattended
    assertThat(
            AgentUpdater.decide(
                    RULES,
                    offer(m("1.4.2", true, 7, old)),
                    RUNNING,
                    7,
                    true,
                    false,
                    "1.4.2",
                    "pi-dymo",
                    ok,
                    false)
                .state())
        .isEqualTo("failed:1.4.2");
    // modes
    var notify =
        new AgentUpdater.Rules(
            "notify", LocalTime.of(3, 0), LocalTime.of(5, 0), 24, WAW, "agent", null);
    assertThat(
            AgentUpdater.decide(
                    notify,
                    offer(m("1.4.2", true, 7, old)),
                    RUNNING,
                    7,
                    true,
                    false,
                    null,
                    "pi-dymo",
                    ok,
                    false)
                .state())
        .isEqualTo("update available");
    var off =
        new AgentUpdater.Rules(
            "off", LocalTime.of(3, 0), LocalTime.of(5, 0), 24, WAW, "agent", null);
    assertThat(
            AgentUpdater.decide(
                    off,
                    offer(m("1.4.2", true, 7, old)),
                    RUNNING,
                    7,
                    true,
                    false,
                    null,
                    "pi-dymo",
                    ok,
                    false)
                .install())
        .isFalse();
    // agents spread over the window, a window over midnight works
    assertThat(AgentUpdater.minuteOffset("pi-dymo", RULES)).isBetween(0, 119);
    var night =
        new AgentUpdater.Rules(
            "auto", LocalTime.of(23, 0), LocalTime.of(1, 0), 24, WAW, "agent", null);
    int offN = AgentUpdater.minuteOffset("a", night);
    assertThat(AgentUpdater.inWindow(at("2026-12-06T23:00").plusMinutes(offN), "a", night))
        .isTrue();
    assertThat(AgentUpdater.inWindow(at("2026-12-07T01:30"), "a", night)).isFalse();
  }
}
