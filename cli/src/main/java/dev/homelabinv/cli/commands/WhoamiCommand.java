package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.core.domain.AppUser;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.ParentCommand;

/** {@code inv whoami}. */
@Command(name = "whoami", mixinStandardHelpOptions = true, description = "Show the CLI user.")
public final class WhoamiCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public Integer call() {
    try (CliContext ctx = CliContext.open(root)) {
      AppUser u = ctx.user();
      if (root.json()) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("username", u.username());
        m.put("display_name", u.displayName());
        m.put("role", u.role().db());
        m.put("host", ctx.db.host());
        spec.commandLine().getOut().println(DbCommand.json(m));
      } else {
        spec.commandLine()
            .getOut()
            .printf(
                "%s (%s) @ %s%n",
                u.shownName(), dev.homelabinv.core.i18n.Labels.of(u.role()), ctx.db.host());
      }
      return Inv.OK;
    }
  }
}
