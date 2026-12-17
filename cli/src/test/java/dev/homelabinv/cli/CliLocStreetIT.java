package dev.homelabinv.cli;

import static dev.homelabinv.cli.CliRun.inv;
import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.core.testing.TestDb;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** inv loc add/ls with streets and addresses (V13, DECISIONS.md). */
class CliLocStreetIT {
  @TempDir static Path dir;
  static TestDb t;
  static Path ed;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("clilocstreet");
    ed = t.configFile(dir, "editor");
    CliRun.login(ed, "editor");
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  @Test
  void streetAddressBuildings() {
    CliRun st = inv(ed, "loc", "add", "--name", "Elm", "--short", "ELM", "--type", "street");
    assertThat(st.code()).isZero();
    CliRun addr =
        inv(
            ed,
            "--json",
            "loc",
            "add",
            "--parent",
            "ELM",
            "--name",
            "Elm 10A",
            "--short",
            "10A",
            "--type",
            "address",
            "--address",
            "Elm 10A, Warszawa");
    assertThat(addr.code()).isZero();
    assertThat(addr.out())
        .contains("\"code\":\"ELM-10A\"")
        .contains("\"type\":\"site\"")
        .contains("Elm 10A, Warszawa");
    assertThat(
            inv(
                    ed,
                    "loc",
                    "add",
                    "--parent",
                    "ELM-10A",
                    "--name",
                    "Dom",
                    "--short",
                    "DOM",
                    "--type",
                    "building")
                .code())
        .isZero();
    assertThat(
            inv(
                    ed,
                    "loc",
                    "add",
                    "--parent",
                    "ELM-10A",
                    "--name",
                    "Garaż",
                    "--short",
                    "GAR",
                    "--type",
                    "building")
                .code())
        .isZero();
    // a building straight under the street is refused with exit code 2
    CliRun bad =
        inv(
            ed,
            "loc",
            "add",
            "--parent",
            "ELM",
            "--name",
            "Shed",
            "--short",
            "SHED",
            "--type",
            "building");
    assertThat(bad.code()).isEqualTo(2);
    assertThat(bad.err()).contains("street");

    CliRun tree = inv(ed, "loc", "ls", "--tree");
    assertThat(tree.code()).isZero();
    assertThat(tree.out())
        .contains("Elm  ELM (street)")
        .contains("  Elm 10A  ELM-10A (site)")
        .contains("    Dom  ELM-10A-DOM (building)")
        .contains("    Garaż  ELM-10A-GAR (building)");
    assertThat(inv(ed, "loc", "ls").out()).contains("Street").contains("Site / address");
    assertThat(inv(ed, "--json", "loc", "ls").out()).contains("\"type\":\"street\"");
  }
}
