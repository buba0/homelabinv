package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.testing.TestDb;
import dev.homelabinv.core.util.AssetTags;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** FIXES 4.7: {@code linked:TAG} search equals {@code inv links TAG}; refusals on the CLI. */
class CliLinksIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;
  static final ObjectMapper JSON = new ObjectMapper();

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("clilinks");
    ed = t.configFile(dir, "editor");
    CliRun.login(ed, "editor");
    inv(ed, "loc", "add", "--name", "Home", "--short", "HOME", "--type", "site");
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static String add(String name, String category, String... extra) {
    List<String> a =
        new ArrayList<>(List.of("add", "--cat", category, "--name", name, "--loc", "HOME"));
    a.addAll(List.of(extra));
    CliRun r = inv(ed, a.toArray(String[]::new));
    assertThat(r.code()).as(r.err()).isZero();
    return r.out().trim().split("\\s+")[0];
  }

  static List<String> tags(CliRun r, String key) throws Exception {
    assertThat(r.code()).as(r.err()).isZero();
    List<String> out = new ArrayList<>();
    for (JsonNode n : JSON.readTree(r.out())) {
      out.add(n.get(key).asText());
    }
    return out;
  }

  /** "HL-000230" → "HL-230", the short form people type. */
  static String shortTag(String tag) {
    return tag.substring(0, tag.indexOf('-') + 1) + AssetTags.number(tag);
  }

  @Test
  void linkedSearchMatchesInvLinks() throws Exception {
    String hub = add("CLI hub", "Tool");
    String mouse = add("CLI mouse", "Tool");
    String charger = add("CLI charger", "Tool");
    String other = add("CLI unrelated", "Tool");
    assertThat(inv(ed, "link", hub, mouse).code()).isZero();
    CliRun r = inv(ed, "link", charger, hub, "--type", "accessory_of");
    assertThat(r.code()).as(r.err()).isZero();
    assertThat(inv(ed, "link", mouse, other).code()).isZero(); // not linked to the hub

    List<String> fromLinks = tags(inv(ed, "--json", "links", shortTag(hub)), "other");
    assertThat(fromLinks).containsExactlyInAnyOrder(mouse, charger);
    for (String q : List.of(hub, shortTag(hub), hub.toLowerCase(java.util.Locale.ROOT))) {
      assertThat(tags(inv(ed, "--json", "ls", "linked:" + q), "asset_tag"))
          .as("linked:%s", q)
          .containsExactlyInAnyOrderElementsOf(fromLinks);
    }
    // and from the other side
    assertThat(tags(inv(ed, "--json", "ls", "linked:" + shortTag(mouse)), "asset_tag"))
        .containsExactlyInAnyOrderElementsOf(
            tags(inv(ed, "--json", "links", shortTag(mouse)), "other"));
  }

  @Test
  void selfAndConsumableLinksAreRefusedWithClearMessages() {
    String drill = add("CLI drill", "Tool");
    String nuts = add("CLI cage nuts", "Consumable", "--qty", "50");
    CliRun r = inv(ed, "link", drill, drill);
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("An item can't be linked to itself.");
    r = inv(ed, "link", drill, nuts);
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err())
        .contains(nuts + " is a consumable (tracked by quantity) and can't be linked.");
    assertThat(inv(ed, "links", drill).out()).contains(drill + " has no links.");
  }
}
