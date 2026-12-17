package dev.homelabinv.cli;

import dev.homelabinv.cli.commands.AddCommand;
import dev.homelabinv.cli.commands.CompletionCommand;
import dev.homelabinv.cli.commands.DbCommand;
import dev.homelabinv.cli.commands.EditCommand;
import dev.homelabinv.cli.commands.IntoCommand;
import dev.homelabinv.cli.commands.LendCommand;
import dev.homelabinv.cli.commands.LocCommand;
import dev.homelabinv.cli.commands.LoginCommand;
import dev.homelabinv.cli.commands.LogoutCommand;
import dev.homelabinv.cli.commands.LsCommand;
import dev.homelabinv.cli.commands.MvCommand;
import dev.homelabinv.cli.commands.ReturnCommand;
import dev.homelabinv.cli.commands.ShowCommand;
import dev.homelabinv.cli.commands.StatusCommand;
import dev.homelabinv.cli.commands.TagCommand;
import dev.homelabinv.cli.commands.UsersCommand;
import dev.homelabinv.cli.commands.WhoamiCommand;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.error.AuthException;
import dev.homelabinv.core.error.ConfigException;
import dev.homelabinv.core.error.ConflictException;
import dev.homelabinv.core.error.DatabaseUnavailableException;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.SchemaMismatchException;
import dev.homelabinv.core.error.StaleDataException;
import dev.homelabinv.core.error.ValidationException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Arrays;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/** {@code inv}: the HomelabInv command-line tool (SPEC 11). */
@Command(
    name = "inv",
    mixinStandardHelpOptions = true,
    versionProvider = Inv.Version.class,
    description = "HomelabInv command-line tool.",
    subcommands = {
      dev.homelabinv.cli.commands.SetupCommand.class,
      LoginCommand.class,
      LogoutCommand.class,
      WhoamiCommand.class,
      DbCommand.class,
      UsersCommand.class,
      LsCommand.class,
      dev.homelabinv.cli.commands.FilterCommand.class,
      dev.homelabinv.cli.commands.ViewsCommand.class,
      ShowCommand.class,
      AddCommand.class,
      EditCommand.class,
      MvCommand.class,
      IntoCommand.class,
      TagCommand.class,
      StatusCommand.class,
      LendCommand.class,
      ReturnCommand.class,
      LocCommand.class,
      dev.homelabinv.cli.commands.PrintCommand.class,
      dev.homelabinv.cli.commands.TagsCommand.class,
      dev.homelabinv.cli.commands.LabelsCommand.class,
      dev.homelabinv.cli.commands.AgentCommand.class,
      dev.homelabinv.cli.commands.ScanCommand.class,
      dev.homelabinv.cli.commands.AuditCommand.class,
      dev.homelabinv.cli.commands.StockCommand.class,
      dev.homelabinv.cli.commands.MaintCommand.class,
      dev.homelabinv.cli.commands.NotifyCommand.class,
      dev.homelabinv.cli.commands.NoteCommand.class,
      dev.homelabinv.cli.commands.AttachCommand.class,
      dev.homelabinv.cli.commands.ReportCommand.class,
      dev.homelabinv.cli.commands.ImportCommand.class,
      dev.homelabinv.cli.commands.ExportCommand.class,
      dev.homelabinv.cli.commands.DiskCommand.class,
      dev.homelabinv.cli.commands.WebhooksCommand.class,
      dev.homelabinv.cli.commands.BackupCommand.class,
      dev.homelabinv.cli.commands.UpdateCommand.class,
      dev.homelabinv.cli.commands.ReleaseCommand.class,
      dev.homelabinv.cli.commands.LinkCommand.Link.class,
      dev.homelabinv.cli.commands.LinkCommand.Unlink.class,
      dev.homelabinv.cli.commands.LinkCommand.Links.class,
      dev.homelabinv.cli.commands.IconCommand.class,
      dev.homelabinv.cli.commands.CatCommand.class,
      CompletionCommand.class,
      CommandLine.HelpCommand.class
    })
public final class Inv implements Runnable {
  /** Exit codes (SPEC 11.1). */
  public static final int OK = 0;

  public static final int UNEXPECTED = 1;
  public static final int VALIDATION = 2;
  public static final int NOT_FOUND = 3;
  public static final int DB_UNREACHABLE = 4;
  public static final int CONFLICT = 5;
  public static final int PRINTER = 6;

  /** {@code inv update check}: a newer version is available (SPEC-UPDATE 5.2). */
  public static final int UPDATE_AVAILABLE = 8;

  /** {@code inv tag}: a warning needs {@code --accept-warnings} (LABEL-REASSIGN.md 8). */
  public static final int NEEDS_ACCEPT = 9;

  @Option(names = "--config", description = "Config file (default: per-OS location).")
  Path configFile;

  @Option(names = "--json", description = "Machine-readable JSON output.")
  boolean json;

  @Option(names = "--quiet", description = "Print only errors and requested data.")
  boolean quiet;

  @Option(names = "--no-color", description = "No ANSI colours.")
  boolean noColor;

  @Option(names = "-v", description = "Debug logging.")
  boolean verbose;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  private InputStream stdin = System.in;
  private Boolean terminal;

  public InputStream stdin() {
    return stdin;
  }

  /**
   * True when someone sits at a terminal (prompts, the DYMO cut-and-Enter loop). Tests set it; by
   * default it is "the JVM has a console".
   */
  public boolean terminal() {
    return terminal != null ? terminal : System.console() != null;
  }

  /** {@code --config}, or the per-OS config.toml. */
  public Path configPath() {
    return configFile != null ? configFile : AppConfig.defaultPath();
  }

  public AppConfig config() {
    AppConfig cfg = AppConfig.load(configPath());
    // FIXES B-01: printers whose agent is this machine print here
    dev.homelabinv.core.print.PrintService.localAgentName(cfg.get("agent.name", null));
    // RELEASE-PREP 4.2: this computer's update.repo / update.public_key / update.enabled
    dev.homelabinv.core.update.UpdateSource.configure(cfg);
    return cfg;
  }

  public boolean json() {
    return json;
  }

  public boolean quiet() {
    return quiet;
  }

  public CommandLine.Help.Ansi ansi() {
    return noColor || System.getenv("NO_COLOR") != null
        ? CommandLine.Help.Ansi.OFF
        : CommandLine.Help.Ansi.AUTO;
  }

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  public static CommandLine commandLine() {
    return commandLine(System.in);
  }

  /** For tests: a command line whose {@code --password-stdin} reads {@code in}. */
  public static CommandLine commandLine(InputStream in) {
    return commandLine(in, null);
  }

  /** For tests: as {@link #commandLine(InputStream)}, as if at a terminal or not. */
  public static CommandLine commandLine(InputStream in, Boolean terminal) {
    Inv inv = new Inv();
    inv.stdin = in;
    inv.terminal = terminal;
    CommandLine cl = new CommandLine(inv);
    cl.setExecutionExceptionHandler(Inv::handle);
    return cl;
  }

  /**
   * {@code inv labels} (PENDING-LABELS 9.1): 0 done, 1 error, 2 usage, 3 wrong state, 4 conflict.
   */
  public static final int LABEL_STATE = 3;

  public static final int LABEL_CONFLICT = 4;

  static boolean inLabels(CommandLine.ParseResult parsed) {
    for (CommandLine.ParseResult p = parsed; p != null; p = p.subcommand()) {
      if ("labels".equals(p.commandSpec().name())) {
        return true;
      }
    }
    return false;
  }

  static int labelsCode(Exception e) {
    return switch (e) {
      case ValidationException v
          when java.util.Set.of("label_state", "label_not_printed", "item_used", "asset_tag_voided")
              .contains(v.code()) ->
          LABEL_STATE;
      case ValidationException v -> VALIDATION;
      case ConflictException c -> LABEL_CONFLICT;
      case StaleDataException s -> LABEL_CONFLICT;
      case DatabaseUnavailableException d -> UNEXPECTED;
      case SchemaMismatchException s -> UNEXPECTED;
      case ConfigException c -> VALIDATION;
      default -> UNEXPECTED;
    };
  }

  static int handle(Exception e, CommandLine cl, CommandLine.ParseResult parsed) {
    PrintWriter err = cl.getErr();
    if (inLabels(parsed)) {
      int lc = labelsCode(e);
      err.println(cl.getColorScheme().errorText("error: " + e.getMessage()));
      if (lc == UNEXPECTED && !(e instanceof dev.homelabinv.core.error.HomelabInvException)) {
        e.printStackTrace(err);
      }
      return lc;
    }
    int code =
        switch (e) {
          case DatabaseUnavailableException d -> DB_UNREACHABLE;
          case SchemaMismatchException s -> DB_UNREACHABLE;
          case ConfigException c -> VALIDATION;
          case ValidationException v when "accept_warnings".equals(v.code()) -> NEEDS_ACCEPT;
          case ValidationException v -> VALIDATION;
          case AuthException a -> VALIDATION;
          case PermissionDeniedException p -> VALIDATION;
          case NotFoundException n -> NOT_FOUND;
          case StaleDataException s -> CONFLICT;
          case ConflictException c -> CONFLICT;
          case dev.homelabinv.core.error.PrinterException p -> PRINTER;
          case dev.homelabinv.core.search.QueryParseException q -> VALIDATION;
          default -> UNEXPECTED;
        };
    err.println(cl.getColorScheme().errorText("error: " + e.getMessage()));
    if (code == UNEXPECTED || Arrays.asList(parsed.originalArgs()).contains("-v")) {
      e.printStackTrace(err);
    }
    return code;
  }

  public static void main(String[] args) {
    if (Arrays.asList(args).contains("-v")) {
      System.setProperty("hlinv.log.level", "DEBUG");
    }
    System.exit(commandLine().execute(args));
  }

  /**
   * {@code inv --version} prints exactly the version (SPEC-UPDATE 5.3 step 3: the smoke test
   * compares it).
   */
  static final class Version implements CommandLine.IVersionProvider {
    @Override
    public String[] getVersion() {
      return new String[] {dev.homelabinv.core.update.AppVersion.current().version()};
    }
  }
}
