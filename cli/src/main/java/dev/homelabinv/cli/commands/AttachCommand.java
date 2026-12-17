package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.service.AttachmentService;
import dev.homelabinv.core.service.ItemService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv attach HL-123 invoice.pdf --kind invoice}; {@code --list}, {@code --get NAME --out F}.
 */
@Command(
    name = "attach",
    mixinStandardHelpOptions = true,
    description = "Upload a file to an item.")
public final class AttachCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(index = "0")
  String item;

  @Parameters(index = "1..*", arity = "0..*", description = "Files to upload.")
  List<Path> files = new ArrayList<>();

  @Option(names = "--kind", description = "photo, invoice, manual, datasheet, config_backup, other")
  String kind;

  @Option(names = "--caption")
  String caption;

  @Option(names = "--list", description = "List the item's files.")
  boolean list;

  @Option(names = "--get", description = "Download the file with this name (with --out).")
  String get;

  @Option(names = "--out")
  Path out;

  @Override
  public Integer call() throws Exception {
    try (CliContext ctx = CliContext.open(root)) {
      Item i = new ItemService(ctx.db).resolve(item);
      AttachmentService as = new AttachmentService(ctx.db);
      if (list || (files.isEmpty() && get == null)) {
        List<List<String>> rows = new ArrayList<>();
        for (AttachmentService.Attachment a : as.list("item", i.id())) {
          rows.add(
              List.of(
                  a.filename(),
                  a.kind(),
                  human(a.size()),
                  Out.TIME.format(a.createdAt()),
                  a.id().equals(i.photoId()) ? "main photo" : ""));
        }
        Out.table(spec.commandLine().getOut(), List.of("FILE", "KIND", "SIZE", "ADDED", ""), rows);
        return Inv.OK;
      }
      if (get != null) {
        AttachmentService.Attachment a =
            as.list("item", i.id()).stream()
                .filter(x -> x.filename().equals(get))
                .findFirst()
                .orElseThrow(() -> new NotFoundException("No file " + get + " on " + i.assetTag()));
        Path to = out != null ? out : Path.of(a.filename());
        Files.write(to, as.data(a.id()));
        spec.commandLine().getOut().println("Saved " + to);
        return Inv.OK;
      }
      for (Path f : files) {
        AttachmentService.Attachment a =
            as.add(
                ctx.actor(),
                "item",
                i.id(),
                f.getFileName().toString(),
                Files.readAllBytes(f),
                kind,
                caption);
        if (!root.quiet()) {
          spec.commandLine()
              .getOut()
              .println(
                  "Attached "
                      + a.filename()
                      + " ("
                      + human(a.size())
                      + ", "
                      + a.kind()
                      + ") to "
                      + i.assetTag());
        }
      }
      return Inv.OK;
    }
  }

  static String human(long b) {
    if (b < 1024) {
      return b + " B";
    }
    if (b < 1024 * 1024) {
      return (b / 1024) + " KB";
    }
    return String.format(java.util.Locale.ROOT, "%.1f MB", b / 1048576.0);
  }
}
