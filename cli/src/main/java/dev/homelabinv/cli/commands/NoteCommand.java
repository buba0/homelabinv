package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Note;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.NoteService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv note HL-123 --kind issue "Fan 3 noisy above 40% PWM"}; no text opens $EDITOR (SPEC
 * 11.2).
 */
@Command(
    name = "note",
    mixinStandardHelpOptions = true,
    description = "Add a note to an item (Markdown).")
public final class NoteCommand implements Callable<Integer> {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Parameters(index = "0")
  String item;

  @Parameters(
      index = "1",
      arity = "0..1",
      description = "The note. Without it $EDITOR opens; '-' reads stdin.")
  String text;

  @Option(names = "--kind", defaultValue = "note", description = "note, issue, fix, config")
  String kind;

  @Option(names = "--pin")
  boolean pin;

  @Option(names = "--list", description = "List the item's notes instead.")
  boolean list;

  @Override
  public Integer call() throws Exception {
    try (CliContext ctx = CliContext.open(root)) {
      Item i = new ItemService(ctx.db).resolve(item);
      NoteService ns = new NoteService(ctx.db);
      if (list) {
        for (Note n : ns.forItem(i.id())) {
          spec.commandLine()
              .getOut()
              .println(
                  "["
                      + n.kind()
                      + "]"
                      + (n.pinned() ? " (pinned)" : "")
                      + " "
                      + (n.author() == null ? "" : n.author()));
          spec.commandLine().getOut().println(n.body().strip().indent(2));
        }
        return Inv.OK;
      }
      String body = text;
      if ("-".equals(body)) {
        body = new String(root.stdin().readAllBytes(), StandardCharsets.UTF_8);
      } else if (body == null) {
        body = editor();
      }
      if (body == null || body.isBlank()) {
        throw new ValidationException("body_required", "body", "Empty note: nothing saved.");
      }
      ns.add(ctx.actor(), i.id(), null, kind, body.strip(), pin);
      if (!root.quiet()) {
        spec.commandLine().getOut().println("Note added to " + i.assetTag());
      }
      return Inv.OK;
    }
  }

  static String editor() throws Exception {
    String ed = System.getenv("VISUAL") != null ? System.getenv("VISUAL") : System.getenv("EDITOR");
    if (ed == null || ed.isBlank()) {
      ed =
          System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win")
              ? "notepad"
              : "vi";
    }
    Path f = Files.createTempFile("inv-note-", ".md");
    try {
      List<String> cmd = new java.util.ArrayList<>(List.of(ed.split("\\s+")));
      cmd.add(f.toString());
      Process p = new ProcessBuilder(cmd).inheritIO().start();
      if (p.waitFor() != 0) {
        return null;
      }
      return Files.readString(f);
    } finally {
      Files.deleteIfExists(f);
    }
  }
}
