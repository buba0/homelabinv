package dev.homelabinv.cli.commands;

import dev.homelabinv.cli.CliContext;
import dev.homelabinv.cli.Inv;
import dev.homelabinv.cli.Out;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.domain.CustomFieldDef;
import dev.homelabinv.core.domain.FieldType;
import dev.homelabinv.core.domain.LabelTemplate;
import dev.homelabinv.core.repo.LabelTemplateDao;
import dev.homelabinv.core.service.CategoryService;
import dev.homelabinv.core.service.Permissions;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** SPEC-MENUS 9.4: {@code inv cat ls|add|field add|edit|hide|unhide|merge|rm}. */
@Command(
    name = "cat",
    mixinStandardHelpOptions = true,
    description = "Categories and their fields.",
    subcommands = {
      CatCommand.Ls.class,
      CatCommand.Add.class,
      CatCommand.Field.class,
      CatCommand.Edit.class,
      CatCommand.Hide.class,
      CatCommand.Unhide.class,
      CatCommand.Merge.class,
      CatCommand.Rm.class
    })
public final class CatCommand implements Runnable {
  @ParentCommand Inv root;

  @CommandLine.Spec CommandLine.Model.CommandSpec spec;

  @Override
  public void run() {
    spec.commandLine().usage(spec.commandLine().getOut());
  }

  static Map<String, Object> json(Category c, Set<UUID> hidden, Map<UUID, Category> byId) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", c.id().toString());
    m.put("name", c.name());
    m.put("parent", c.parentId() == null ? null : byId.get(c.parentId()).name());
    m.put("icon", c.icon());
    m.put("color", c.color());
    m.put("tag_prefix", c.tagPrefix());
    m.put("consumable", c.consumable());
    m.put("requires_serial", c.requiresSerial());
    m.put("hidden", hidden.contains(c.id()));
    return m;
  }

  static UUID template(CliContext ctx, String name) {
    if (name == null) {
      return null;
    }
    for (LabelTemplate t :
        ctx.db.jdbi().withExtension(LabelTemplateDao.class, LabelTemplateDao::list)) {
      if (t.name().equalsIgnoreCase(name.trim())) {
        return t.id();
      }
    }
    throw new dev.homelabinv.core.error.ValidationException(
        "template_unknown", "template", "No label template '" + name + "'.");
  }

  /** {@code inv cat ls [--tree] [--hidden]}. */
  @Command(name = "ls", mixinStandardHelpOptions = true, description = "List categories.")
  static final class Ls implements Callable<Integer> {
    @ParentCommand CatCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Option(names = "--tree", description = "Indented tree.")
    boolean tree;

    @Option(names = "--hidden", description = "Include hidden categories.")
    boolean hidden;

    @Override
    public Integer call() {
      Inv root = parent.root;
      try (CliContext ctx = CliContext.open(root)) {
        Permissions.require(ctx.actor(), Action.VIEW);
        CategoryService cs = new CategoryService(ctx.db);
        List<Category> all = cs.list();
        Set<UUID> hid = cs.hidden();
        Map<UUID, Category> byId = new LinkedHashMap<>();
        all.forEach(c -> byId.put(c.id(), c));
        List<Category> shown = all.stream().filter(c -> hidden || !hid.contains(c.id())).toList();
        PrintWriter out = spec.commandLine().getOut();
        if (root.json()) {
          out.println(Out.json(shown.stream().map(c -> json(c, hid, byId)).toList()));
          return Inv.OK;
        }
        if (!tree) {
          for (Category c : shown) {
            out.println(
                c.name()
                    + (c.tagPrefix() == null ? "" : "  [" + c.tagPrefix() + "]")
                    + (hid.contains(c.id()) ? "  (hidden)" : ""));
          }
          return Inv.OK;
        }
        print(out, shown, null, 0, hid);
        return Inv.OK;
      }
    }

    static void print(PrintWriter out, List<Category> all, UUID parent, int depth, Set<UUID> hid) {
      for (Category c : all) {
        if (java.util.Objects.equals(c.parentId(), parent)) {
          out.println("  ".repeat(depth) + c.name() + (hid.contains(c.id()) ? "  (hidden)" : ""));
          print(out, all, c.id(), depth + 1, hid);
        }
      }
    }
  }

  /** {@code inv cat add "Mini UPS" --parent UPS --prefix UPS --icon battery --copy-fields UPS}. */
  @Command(name = "add", mixinStandardHelpOptions = true, description = "Create a category.")
  static final class Add implements Callable<Integer> {
    @ParentCommand CatCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Name.")
    String name;

    @Option(names = "--parent", description = "Parent category.")
    String parentName;

    @Option(names = "--prefix", description = "Asset tag prefix (2–6 letters).")
    String prefix;

    @Option(names = "--icon", description = "Icon name.")
    String icon;

    @Option(names = "--color", description = "Colour, e.g. '#16a34a'.")
    String color;

    @Option(names = "--consumable", description = "Tracked by quantity.")
    boolean consumable;

    @Option(names = "--serial-required", description = "Serial number required.")
    boolean serial;

    @Option(names = "--copy-fields", description = "Copy field definitions from this category.")
    String copyFrom;

    @Override
    public Integer call() {
      Inv root = parent.root;
      try (CliContext ctx = CliContext.open(root)) {
        CategoryService cs = new CategoryService(ctx.db);
        Category par = parentName == null ? null : cs.byName(parentName);
        Category c =
            cs.create(
                ctx.actor(),
                new Category(
                    null,
                    name,
                    par == null ? null : par.id(),
                    icon != null ? icon : par != null ? par.icon() : "box",
                    color != null ? color : par != null ? par.color() : "#6b7280",
                    prefix == null ? null : prefix.toUpperCase(Locale.ROOT),
                    consumable || (par != null && par.consumable()),
                    serial,
                    par == null ? null : par.defaultTemplateDymoId(),
                    par == null ? null : par.defaultTemplateZebraId(),
                    0));
        int copied = 0;
        if (copyFrom != null) {
          copied = cs.copyFields(ctx.actor(), cs.byName(copyFrom).id(), c.id());
        }
        if (!root.quiet()) {
          spec.commandLine()
              .getOut()
              .println(
                  root.json()
                      ? Out.json(
                          Map.of(
                              "id", c.id().toString(), "name", c.name(), "fields_copied", copied))
                      : "Created "
                          + c.name()
                          + (copied > 0 ? " (" + copied + " fields copied)" : ""));
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv cat field add "Mini UPS" runtime_min --label Runtime --type int --unit min}. */
  @Command(
      name = "field",
      mixinStandardHelpOptions = true,
      description = "Category fields.",
      subcommands = {Field.FieldAdd.class})
  static final class Field implements Runnable {
    @ParentCommand CatCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Override
    public void run() {
      spec.commandLine().usage(spec.commandLine().getOut());
    }

    @Command(name = "add", mixinStandardHelpOptions = true, description = "Add a field.")
    static final class FieldAdd implements Callable<Integer> {
      @ParentCommand Field parent;

      @CommandLine.Spec CommandLine.Model.CommandSpec spec;

      @Parameters(index = "0", description = "Category.")
      String category;

      @Parameters(index = "1", description = "Field key, e.g. runtime_min.")
      String key;

      @Option(names = "--label", description = "Label (default: from the key).")
      String label;

      @Option(
          names = "--type",
          defaultValue = "text",
          description =
              "text, long_text, int, decimal, bool, date, select, multi_select, url, bytes, item_ref.")
      String type;

      @Option(names = "--unit", description = "Unit, e.g. min.")
      String unit;

      @Option(names = "--options", split = ",", description = "Choices for select types.")
      List<String> options = new ArrayList<>();

      @Option(names = "--required", description = "Required on items saved from now on.")
      boolean required;

      @Override
      public Integer call() {
        Inv root = parent.parent.root;
        try (CliContext ctx = CliContext.open(root)) {
          CategoryService cs = new CategoryService(ctx.db);
          Category c = cs.byName(category);
          CustomFieldDef d =
              cs.addField(
                  ctx.actor(),
                  new CustomFieldDef(
                      null,
                      c.id(),
                      key,
                      label != null ? label : dev.homelabinv.core.i18n.Labels.humanize(key),
                      FieldType.parse(type),
                      unit,
                      options,
                      required,
                      false,
                      false,
                      0,
                      0));
          if (!root.quiet()) {
            spec.commandLine()
                .getOut()
                .println(
                    root.json()
                        ? Out.json(
                            Map.of("key", d.key(), "label", d.label(), "type", d.type().db()))
                        : "Added " + d.key() + " (" + d.type().db() + ") to " + c.name());
          }
          return Inv.OK;
        }
      }
    }
  }

  /** {@code inv cat edit "Mini UPS" --color '#16a34a' --dymo-template "DYMO – tag only"}. */
  @Command(name = "edit", mixinStandardHelpOptions = true, description = "Change a category.")
  static final class Edit implements Callable<Integer> {
    @ParentCommand CatCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Category.")
    String category;

    @Option(names = "--name", description = "New name.")
    String name;

    @Option(names = "--parent", description = "New parent (admin); 'none' for top level.")
    String parentName;

    @Option(names = "--icon", description = "Icon.")
    String icon;

    @Option(names = "--color", description = "Colour.")
    String color;

    @Option(names = "--prefix", description = "Asset tag prefix ('' to clear).")
    String prefix;

    @Option(names = "--consumable", arity = "1", description = "true/false.")
    Boolean consumable;

    @Option(names = "--serial-required", arity = "1", description = "true/false.")
    Boolean serial;

    @Option(names = "--dymo-template", description = "Default DYMO template.")
    String dymo;

    @Option(names = "--zebra-template", description = "Default Zebra template.")
    String zebra;

    @Override
    public Integer call() {
      Inv root = parent.root;
      try (CliContext ctx = CliContext.open(root)) {
        CategoryService cs = new CategoryService(ctx.db);
        Category c = cs.byName(category);
        UUID par =
            parentName == null
                ? c.parentId()
                : parentName.equalsIgnoreCase("none") ? null : cs.byName(parentName).id();
        Category n =
            new Category(
                c.id(),
                name != null ? name : c.name(),
                par,
                icon != null ? icon : c.icon(),
                color != null ? color : c.color(),
                prefix != null
                    ? (prefix.isBlank() ? null : prefix.toUpperCase(Locale.ROOT))
                    : c.tagPrefix(),
                consumable != null ? consumable : c.consumable(),
                serial != null ? serial : c.requiresSerial(),
                dymo != null ? template(ctx, dymo) : c.defaultTemplateDymoId(),
                zebra != null ? template(ctx, zebra) : c.defaultTemplateZebraId(),
                c.version(),
                c.builtinFields(),
                c.typesRequired(),
                c.typesMultiple());
        Category saved = cs.update(ctx.actor(), n);
        if (!root.quiet()) {
          spec.commandLine()
              .getOut()
              .println(
                  root.json() ? Out.json(Map.of("name", saved.name())) : "Updated " + saved.name());
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv cat hide "Fire extinguisher"}. */
  @Command(
      name = "hide",
      mixinStandardHelpOptions = true,
      description = "Hide a category from pickers and filters.")
  static final class Hide implements Callable<Integer> {
    @ParentCommand CatCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Category.")
    String category;

    @Override
    public Integer call() {
      return setHidden(parent.root, spec, category, true);
    }
  }

  /** {@code inv cat unhide "Fire extinguisher"}. */
  @Command(
      name = "unhide",
      mixinStandardHelpOptions = true,
      description = "Show a hidden category again.")
  static final class Unhide implements Callable<Integer> {
    @ParentCommand CatCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Category.")
    String category;

    @Override
    public Integer call() {
      return setHidden(parent.root, spec, category, false);
    }
  }

  static int setHidden(
      Inv root, CommandLine.Model.CommandSpec spec, String category, boolean hide) {
    try (CliContext ctx = CliContext.open(root)) {
      CategoryService cs = new CategoryService(ctx.db);
      Category c = cs.byName(category);
      cs.setHidden(ctx.actor(), c.id(), hide);
      if (!root.quiet()) {
        spec.commandLine().getOut().println((hide ? "Hidden: " : "Shown: ") + c.name());
      }
      return Inv.OK;
    }
  }

  /** {@code inv cat merge "Old disks" "Hard drive"} (admin). */
  @Command(
      name = "merge",
      mixinStandardHelpOptions = true,
      description = "Merge a category into another (admin).")
  static final class Merge implements Callable<Integer> {
    @ParentCommand CatCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Category to merge (deleted afterwards).")
    String from;

    @Parameters(index = "1", description = "Category that receives its items.")
    String into;

    @Override
    public Integer call() {
      Inv root = parent.root;
      try (CliContext ctx = CliContext.open(root)) {
        CategoryService cs = new CategoryService(ctx.db);
        Category a = cs.byName(from);
        Category b = cs.byName(into);
        int n = cs.merge(ctx.actor(), a.id(), b.id());
        if (!root.quiet()) {
          spec.commandLine()
              .getOut()
              .println(
                  root.json()
                      ? Out.json(Map.of("moved", n))
                      : "Merged " + a.name() + " into " + b.name() + ": " + n + " item(s) moved");
        }
        return Inv.OK;
      }
    }
  }

  /** {@code inv cat rm "Mini UPS"} (admin, only if empty). */
  @Command(
      name = "rm",
      mixinStandardHelpOptions = true,
      description = "Delete an empty category (admin).")
  static final class Rm implements Callable<Integer> {
    @ParentCommand CatCommand parent;

    @CommandLine.Spec CommandLine.Model.CommandSpec spec;

    @Parameters(index = "0", description = "Category.")
    String category;

    @Override
    public Integer call() {
      Inv root = parent.root;
      try (CliContext ctx = CliContext.open(root)) {
        CategoryService cs = new CategoryService(ctx.db);
        Category c = cs.byName(category);
        cs.delete(ctx.actor(), c.id(), c.version());
        if (!root.quiet()) {
          spec.commandLine().getOut().println("Deleted " + c.name());
        }
        return Inv.OK;
      }
    }
  }
}
