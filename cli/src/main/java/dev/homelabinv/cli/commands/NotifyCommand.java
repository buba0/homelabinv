package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.notify.Alerts;
import dev.homelabinv.core.notify.Channels;
import dev.homelabinv.core.notify.NotificationService;
import dev.homelabinv.core.service.Permissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv notify ls} · {@code inv notify test --channel ntfy} · {@code inv notify run} (SPEC
 * 13.1).
 */
@Command(
    name = "notify",
    mixinStandardHelpOptions = true,
    description = "Notifications.",
    subcommands = {NotifyCommand.Ls.class, NotifyCommand.Test.class, NotifyCommand.Run.class})
public final class NotifyCommand implements Runnable {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  /** Recent notifications. */
  @Command(name = "ls", mixinStandardHelpOptions = true, description = "Recent notifications.")
  public static final class Ls implements Callable<Integer> {
    @ParentCommand NotifyCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--limit", defaultValue = "30")
    int limit;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<List<String>> rows = new ArrayList<>();
        for (var n : new NotificationService(ctx.db).recent(ctx.actor(), limit)) {
          rows.add(
              List.of(
                  Out.TIME.format(n.createdAt()),
                  n.kind(),
                  n.title(),
                  String.join(",", n.sentChannels())));
        }
        Out.table(spec.commandLine().getOut(), List.of("WHEN", "KIND", "TITLE", "SENT"), rows);
        return Inv.OK;
      }
    }
  }

  /** Send a test message through one channel. */
  @Command(name = "test", mixinStandardHelpOptions = true, description = "Send a test message.")
  public static final class Test implements Callable<Integer> {
    @ParentCommand NotifyCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--channel", required = true, description = "ntfy, email or discord")
    String channel;

    @Override
    public Integer call() throws Exception {
      try (CliContext ctx = CliContext.open(parent.root)) {
        Permissions.require(ctx.actor(), Action.MANAGE_NOTIFICATIONS);
        var cfg =
            ctx.db
                .jdbi()
                .withHandle(h -> Channels.config(h, channel))
                .orElseThrow(
                    () ->
                        new ValidationException(
                            "channel_off",
                            "channel",
                            channel + " is not set up or switched off (notify." + channel + ")."));
        Channels.send(
            channel,
            cfg,
            new Channels.Message(
                "test", "HomelabInv test", "Test message from " + ctx.actor().username()));
        spec.commandLine().getOut().println("Sent via " + channel);
        return Inv.OK;
      }
    }
  }

  /** Run the checks and send now (normally the agent's scheduler does this every 5 min). */
  @Command(
      name = "run",
      mixinStandardHelpOptions = true,
      description = "Run the alert checks and send now.")
  public static final class Run implements Callable<Integer> {
    @ParentCommand NotifyCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        Permissions.require(ctx.actor(), Action.MANAGE_NOTIFICATIONS);
        Alerts a = new Alerts(ctx.db);
        int created = a.runChecks();
        int sent = a.sendPending();
        spec.commandLine()
            .getOut()
            .println(created + " new notification(s), " + sent + " message(s) sent");
        return Inv.OK;
      }
    }
  }
}
