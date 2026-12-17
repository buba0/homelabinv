package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.notify.WebhookService;
import dev.homelabinv.core.notify.WebhookService.Webhook;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv webhooks ls|add|rm} (SPEC 13.2). */
@Command(
    name = "webhooks",
    mixinStandardHelpOptions = true,
    description = "Outgoing webhooks (admin).",
    subcommands = {WebhooksCommand.Ls.class, WebhooksCommand.Add.class, WebhooksCommand.Rm.class})
public final class WebhooksCommand {
  @ParentCommand Inv root;

  @Command(name = "ls", description = "List webhooks.")
  static final class Ls implements Callable<Integer> {
    @ParentCommand WebhooksCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        List<Webhook> hooks = new WebhookService(ctx.db).list();
        var out = spec.commandLine().getOut();
        if (parent.root.json()) {
          out.println(
              Out.json(
                  hooks.stream()
                      .map(
                          w ->
                              java.util.Map.of(
                                  "id", w.id().toString(),
                                  "url", w.url(),
                                  "events", w.events(),
                                  "active", w.active(),
                                  "last_status", Out.nz(w.lastStatus())))
                      .toList()));
        } else {
          List<List<String>> rows = new ArrayList<>();
          for (Webhook w : hooks) {
            rows.add(
                List.of(
                    w.id().toString(),
                    w.url(),
                    w.events().isEmpty() ? "all" : String.join(",", w.events()),
                    w.active() ? "yes" : "no",
                    Out.nz(w.lastStatus())));
          }
          Out.table(out, List.of("Id", "URL", "Events", "Active", "Last status"), rows);
        }
        return Inv.OK;
      }
    }
  }

  @Command(name = "add", description = "Add a webhook.")
  static final class Add implements Callable<Integer> {
    @ParentCommand WebhooksCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String url;

    @Option(names = "--secret", required = true, description = "HMAC secret (8+ characters)")
    String secret;

    @Option(
        names = "--event",
        description = "Only these events (repeat). Default: all. " + "Events: item.created, …")
    List<String> events = new ArrayList<>();

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        Webhook w = new WebhookService(ctx.db).save(ctx.actor(), null, url, secret, events, true);
        spec.commandLine().getOut().println(w.id());
        return Inv.OK;
      }
    }
  }

  @Command(name = "rm", description = "Delete a webhook.")
  static final class Rm implements Callable<Integer> {
    @ParentCommand WebhooksCommand parent;

    @Parameters(index = "0", description = "Id (from ls)")
    String id;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        new WebhookService(ctx.db).delete(ctx.actor(), java.util.UUID.fromString(id));
        return Inv.OK;
      }
    }
  }
}
