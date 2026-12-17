package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.core.auth.HashVerifier;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Source;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.Actor;
import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv login}: checks the app username and password, then saves the username and a session
 * token in the config file (SPEC 11.1). For attribution, not security.
 */
@Command(name = "login", mixinStandardHelpOptions = true, description = "Set the CLI user.")
public final class LoginCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(index = "0", arity = "0..1", description = "Username (default: cli.user).")
  String username;

  @Option(names = "--password-stdin", description = "Read the password from standard input.")
  boolean passwordStdin;

  @Override
  public Integer call() throws IOException {
    PrintWriter out = spec.commandLine().getOut();
    PrintWriter err = spec.commandLine().getErr();
    try (CliContext ctx = CliContext.open(root)) {
      String name = username != null ? username : ctx.cfg.get("cli.user").orElse(null);
      Console console = System.console();
      if (name == null && console != null && !passwordStdin) {
        name = console.readLine("Username: ");
      }
      if (name == null || name.isBlank()) {
        throw new ValidationException("username_required", "username", "Give a username.");
      }
      String password = readPassword(console, name);
      if (HashVerifier.exceedsBcryptLimit(password) && !root.quiet()) {
        err.println("note: passwords longer than 72 bytes are cut to 72 by bcrypt");
      }
      AppUser user = ctx.auth.login(name, password, Actor.localHost(), Source.CLI);
      String old = ctx.cfg.get("session.token", null);
      String token = ctx.sessions.create(user, Actor.localHost());
      if (old != null) {
        ctx.sessions.revoke(old);
      }
      Map<String, String> upd = new HashMap<>();
      upd.put("cli.user", user.username());
      upd.put("session.token", token);
      ctx.cfg.save(upd);
      if (root.json()) {
        out.println(
            DbCommand.json(
                Map.of("username", user.username(), "role", user.role().db(), "logged_in", true)));
      } else if (!root.quiet()) {
        out.printf(
            "Logged in as %s (%s).%n",
            user.username(), dev.homelabinv.core.i18n.Labels.of(user.role()));
      }
      return Inv.OK;
    }
  }

  private String readPassword(Console console, String name) throws IOException {
    if (!passwordStdin && console != null) {
      char[] pw = console.readPassword("Password for %s: ", name);
      return pw == null ? "" : new String(pw);
    }
    BufferedReader r =
        new BufferedReader(new InputStreamReader(root.stdin(), StandardCharsets.UTF_8));
    String line = r.readLine();
    return line == null ? "" : line;
  }
}
