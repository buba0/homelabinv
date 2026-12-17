package dev.homelabinv.cli;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Runs {@code inv} in-process with captured output (SPEC 16.3 "CLI"). */
record CliRun(int code, String out, String err) {
  static CliRun invIn(Path config, String stdin, String... args) {
    return run(config, stdin, null, args);
  }

  /** As if typed at a terminal: prompts are asked and answered from {@code stdin}. */
  static CliRun invTty(Path config, String stdin, String... args) {
    return run(config, stdin, true, args);
  }

  private static CliRun run(Path config, String stdin, Boolean tty, String... args) {
    picocli.CommandLine cl =
        Inv.commandLine(new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)), tty);
    StringWriter out = new StringWriter();
    StringWriter err = new StringWriter();
    cl.setOut(new PrintWriter(out));
    cl.setErr(new PrintWriter(err));
    List<String> a = new ArrayList<>(List.of("--config", config.toString(), "--no-color"));
    a.addAll(List.of(args));
    return new CliRun(cl.execute(a.toArray(String[]::new)), out.toString(), err.toString());
  }

  static CliRun inv(Path config, String... args) {
    return invIn(config, "", args);
  }

  /** Logs the config in as {@code user} (password "&lt;user&gt;-pw"). */
  static void login(Path config, String user) {
    CliRun r = invIn(config, user + "-pw\n", "login", user, "--password-stdin");
    if (r.code() != 0) {
      throw new IllegalStateException("login failed: " + r.err());
    }
  }
}
