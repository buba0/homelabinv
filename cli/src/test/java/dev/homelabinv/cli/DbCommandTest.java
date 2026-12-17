package dev.homelabinv.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class DbCommandTest {
  @TempDir Path dir;

  record Run(int code, String out, String err) {}

  Run run(String... args) {
    CommandLine cl = Inv.commandLine();
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out));
    cl.setErr(new PrintWriter(err));
    int code = cl.execute(args);
    return new Run(code, out.toString(), err.toString());
  }

  @Test
  void unreachableDatabaseExits4() throws Exception {
    Path cfg = dir.resolve("config.properties");
    // port 1 on localhost: connection refused immediately
    Files.writeString(cfg, "db.host=127.0.0.1\ndb.port=1\ndb.user=x\ndb.password=y\n");
    Run r = run("--config", cfg.toString(), "--no-color", "db", "status");
    assertThat(r.code()).isEqualTo(Inv.DB_UNREACHABLE);
    assertThat(r.err()).contains("Cannot connect to MySQL at 127.0.0.1:1/homelabinv");
    assertThat(r.err()).doesNotContain("password=y");
  }

  @Test
  void missingUserIsValidationError() {
    Run r = run("--config", dir.resolve("none.properties").toString(), "db", "status");
    assertThat(r.code()).isEqualTo(Inv.VALIDATION);
    assertThat(r.err()).contains("db.host").contains("inv setup");
  }

  @Test
  void helpListsDbCommands() {
    Run r = run("db", "--help");
    assertThat(r.code()).isZero();
    assertThat(r.out()).contains("status").contains("migrate");
  }
}
