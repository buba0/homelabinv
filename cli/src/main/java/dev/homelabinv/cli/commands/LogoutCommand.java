package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.ParentCommand;

/** {@code inv logout}: deletes the session and forgets the token. */
@Command(name = "logout", mixinStandardHelpOptions = true, description = "Forget the CLI login.")
public final class LogoutCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public Integer call() {
    try (CliContext ctx = CliContext.open(root)) {
      ctx.sessions.revoke(ctx.cfg.get("session.token", null));
      Map<String, String> upd = new HashMap<>();
      upd.put("session.token", null);
      ctx.cfg.save(upd);
    }
    if (!root.quiet() && !root.json()) {
      spec.commandLine().getOut().println("Logged out.");
    }
    return Inv.OK;
  }
}
