package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.domain.Role;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.service.UserService;
import java.io.PrintWriter;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code inv users ls|add|passwd|grant|disable|enable} (admin only, SPEC 11.2, 14.3; add and passwd
 * with built-in logins, RELEASE-PREP 4.2).
 */
@Command(
    name = "users",
    mixinStandardHelpOptions = true,
    description = "Users and roles (admin only).",
    subcommands = {
      UsersCommand.Ls.class,
      UsersCommand.Add.class,
      UsersCommand.Passwd.class,
      UsersCommand.Grant.class,
      UsersCommand.Disable.class,
      UsersCommand.Enable.class
    })
public final class UsersCommand implements Runnable {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

  static Map<String, Object> row(AppUser u) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("username", u.username());
    m.put("display_name", u.displayName());
    m.put("role", u.role().db());
    m.put("active", u.active());
    m.put("last_login_at", u.lastLoginAt() == null ? null : u.lastLoginAt().toString());
    return m;
  }

  static void printOne(Inv root, PrintWriter out, String verb, AppUser u) {
    if (root.json()) {
      out.println(DbCommand.json(row(u)));
    } else if (!root.quiet()) {
      out.printf(
          "%s: %s is %s%s.%n",
          verb,
          u.username(),
          dev.homelabinv.core.i18n.Labels.of(u.role()).toLowerCase(java.util.Locale.ROOT),
          u.active() ? "" : " (disabled)");
    }
  }

  /** {@code inv users ls}. */
  @Command(name = "ls", mixinStandardHelpOptions = true, description = "List users and roles.")
  static final class Ls implements Callable<Integer> {
    @ParentCommand UsersCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
      Inv root = parent.root;
      try (CliContext ctx = CliContext.open(root)) {
        List<AppUser> list = new UserService(ctx.db, ctx.auth).list(ctx.actor());
        PrintWriter out = spec.commandLine().getOut();
        if (root.json()) {
          out.println(DbCommand.json(list.stream().map(UsersCommand::row).toList()));
          return Inv.OK;
        }
        out.printf("%-20s %-7s %-8s %s%n", "USERNAME", "ROLE", "ACTIVE", "LAST LOGIN");
        for (AppUser u : list) {
          out.printf(
              "%-20s %-7s %-8s %s%n",
              u.username(),
              dev.homelabinv.core.i18n.Labels.of(u.role()),
              u.active() ? "yes" : "no",
              u.lastLoginAt() == null ? "never" : TIME.format(u.lastLoginAt()));
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv users grant <name> <role>}. */
  @Command(
      name = "grant",
      mixinStandardHelpOptions = true,
      description = "Give an existing login a role (admin, editor, viewer). Re-enables them.")
  static final class Grant implements Callable<Integer> {
    @ParentCommand UsersCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Username of an existing login.")
    String username;

    @Parameters(index = "1", description = "admin, editor or viewer.")
    String role;

    @Override
    public Integer call() {
      Role r;
      try {
        r = Role.parse(role);
      } catch (IllegalArgumentException e) {
        throw new ValidationException("role_invalid", "role", e.getMessage());
      }
      try (CliContext ctx = CliContext.open(parent.root)) {
        AppUser u = new UserService(ctx.db, ctx.auth).grant(ctx.actor(), username, r);
        printOne(parent.root, spec.commandLine().getOut(), "Granted", u);
        return Inv.OK;
      }
    }
  }

  /**
   * A new password: prompted twice at a terminal, else one line of stdin ({@code
   * --password-stdin}), else env {@code HOMELABINV_NEW_PASSWORD} (scripts).
   */
  static String newPassword(Inv root, boolean stdin, String name) {
    java.io.Console console = System.console();
    if (!stdin && console != null && root.terminal()) {
      char[] a = console.readPassword("New password for %s: ", name);
      char[] b = console.readPassword("Again: ");
      if (a == null || b == null || !java.util.Arrays.equals(a, b)) {
        throw new ValidationException("password_mismatch", "password", "The passwords differ.");
      }
      return new String(a);
    }
    if (!stdin && System.getenv("HOMELABINV_NEW_PASSWORD") != null) {
      return System.getenv("HOMELABINV_NEW_PASSWORD");
    }
    try {
      String line =
          new java.io.BufferedReader(
                  new java.io.InputStreamReader(
                      root.stdin(), java.nio.charset.StandardCharsets.UTF_8))
              .readLine();
      return line == null ? "" : line;
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** {@code inv users add <name> [role] --password-stdin} (built-in logins). */
  @Command(
      name = "add",
      mixinStandardHelpOptions = true,
      description = "Add a built-in login with a role (default viewer).")
  static final class Add implements Callable<Integer> {
    @ParentCommand UsersCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String username;

    @Parameters(index = "1", defaultValue = "viewer", description = "admin, editor or viewer.")
    String role;

    @CommandLine.Option(names = "--password-stdin", description = "Read the password from stdin.")
    boolean passwordStdin;

    @Override
    public Integer call() {
      Role r;
      try {
        r = Role.parse(role);
      } catch (IllegalArgumentException e) {
        throw new ValidationException("role_invalid", "role", e.getMessage());
      }
      try (CliContext ctx = CliContext.open(parent.root)) {
        var actor = ctx.actor();
        String pw = newPassword(parent.root, passwordStdin, username);
        AppUser u = new UserService(ctx.db, ctx.auth).addLocal(actor, username, pw, r);
        printOne(parent.root, spec.commandLine().getOut(), "Added", u);
        return Inv.OK;
      }
    }
  }

  /** {@code inv users passwd [name] --password-stdin} (built-in logins). */
  @Command(
      name = "passwd",
      mixinStandardHelpOptions = true,
      description = "Set a built-in login's password (your own without a name).")
  static final class Passwd implements Callable<Integer> {
    @ParentCommand UsersCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", arity = "0..1")
    String username;

    @CommandLine.Option(names = "--password-stdin", description = "Read the password from stdin.")
    boolean passwordStdin;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        var actor = ctx.actor();
        String name = username != null ? username : actor.username();
        String pw = newPassword(parent.root, passwordStdin, name);
        new UserService(ctx.db, ctx.auth).setPassword(actor, name, pw);
        if (!parent.root.quiet()) {
          spec.commandLine().getOut().printf("Password changed for %s.%n", name);
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv users disable <name>}. */
  @Command(name = "disable", mixinStandardHelpOptions = true, description = "Block a user.")
  static final class Disable implements Callable<Integer> {
    @ParentCommand UsersCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String username;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        AppUser u = new UserService(ctx.db, ctx.auth).setActive(ctx.actor(), username, false);
        printOne(parent.root, spec.commandLine().getOut(), "Disabled", u);
        return Inv.OK;
      }
    }
  }

  /** {@code inv users enable <name>}. */
  @Command(name = "enable", mixinStandardHelpOptions = true, description = "Unblock a user.")
  static final class Enable implements Callable<Integer> {
    @ParentCommand UsersCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0")
    String username;

    @Override
    public Integer call() {
      try (CliContext ctx = CliContext.open(parent.root)) {
        AppUser u = new UserService(ctx.db, ctx.auth).setActive(ctx.actor(), username, true);
        printOne(parent.root, spec.commandLine().getOut(), "Enabled", u);
        return Inv.OK;
      }
    }
  }
}
