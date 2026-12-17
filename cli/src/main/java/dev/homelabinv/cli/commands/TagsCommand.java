package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.repo.TagPoolDao;
import dev.homelabinv.core.service.TagPoolService;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code inv tags generate --count 50 --printer "Zebra 40x25"} (SPEC 6.6). */
@Command(
    name = "tags",
    mixinStandardHelpOptions = true,
    description = "Pre-printed blank tags.",
    subcommands = {TagsCommand.Generate.class, TagsCommand.Ls.class, TagsCommand.VoidTag.class})
public final class TagsCommand implements Runnable {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  /** Reserve and print. */
  @Command(
      name = "generate",
      mixinStandardHelpOptions = true,
      description = "Reserve and print blank tags.")
  public static final class Generate implements Callable<Integer> {
    @ParentCommand TagsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--count", required = true)
    int count;

    @Option(names = "--prefix")
    String prefix;

    @Option(names = "--printer")
    String printer;

    @Option(names = "--template")
    String template;

    @Option(names = "--no-print", description = "Only reserve the numbers.")
    boolean noPrint;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        PrintService ps = new PrintService(ctx.db);
        Printer p = noPrint ? null : ps.printer(printer);
        LabelTemplate t = template == null ? null : ps.template(template);
        TagPoolService.Generated g =
            new TagPoolService(ctx.db).generate(ctx.actor(), count, prefix, p, t);
        PrintWriter out = spec.commandLine().getOut();
        if (parent.root.json()) {
          out.println(
              Out.json(java.util.Map.of("batch", g.batchId().toString(), "tags", g.tags())));
        } else if (!parent.root.quiet()) {
          out.println(
              "Reserved "
                  + g.tags().size()
                  + " tags: "
                  + g.tags().get(0)
                  + " … "
                  + g.tags().get(g.tags().size() - 1));
          if (p != null) {
            PrintCommand.report(parent.root, out, p, g.print(), g.tags().size());
          }
        }
        return Inv.OK;
      }
    }
  }

  /** Batches with claim counts. */
  @Command(name = "ls", mixinStandardHelpOptions = true, description = "List tag batches.")
  public static final class Ls implements Callable<Integer> {
    @ParentCommand TagsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        TagPoolService pool = new TagPoolService(ctx.db);
        List<List<String>> rows = new ArrayList<>();
        for (TagPoolDao.Batch b : pool.batches()) {
          List<TagPoolDao.Entry> e = pool.batch(b.batchId());
          rows.add(
              List.of(
                  e.get(0).assetTag() + " … " + e.get(e.size() - 1).assetTag(),
                  String.valueOf(b.total()),
                  String.valueOf(b.claimed()),
                  String.valueOf(b.voided()),
                  b.printedAt() == null ? "–" : Out.TIME.format(b.printedAt())));
        }
        Out.table(
            spec.commandLine().getOut(),
            List.of("TAGS", "TOTAL", "CLAIMED", "VOIDED", "PRINTED"),
            rows);
        return Inv.OK;
      }
    }
  }

  /** Void a damaged tag. */
  @Command(
      name = "void",
      mixinStandardHelpOptions = true,
      description = "Void an unclaimed pool tag.")
  public static final class VoidTag implements Callable<Integer> {
    @ParentCommand TagsCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(arity = "1..*")
    List<String> tags;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        TagPoolService pool = new TagPoolService(ctx.db);
        for (String t : tags) {
          pool.voidTag(ctx.actor(), t.toUpperCase(java.util.Locale.ROOT));
          if (!parent.root.quiet()) {
            spec.commandLine().getOut().println(t + " voided");
          }
        }
        return Inv.OK;
      }
    }
  }
}
