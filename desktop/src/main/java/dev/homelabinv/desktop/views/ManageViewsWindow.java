package dev.homelabinv.desktop.views;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.filter.ViewService;
import dev.homelabinv.core.filter.ViewService.Kind;
import dev.homelabinv.core.filter.ViewService.View;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.HTable;
import dev.homelabinv.desktop.components.Rows;
import dev.homelabinv.desktop.ui.InlineMessage;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Window;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.filechooser.FileNameExtensionFilter;
import net.miginfocom.swing.MigLayout;

/**
 * Manage Views (FILTERS.md 5.6): every view the user can open, on every screen, with edit, rename,
 * duplicate, delete, pin, and export / import as {@code *.homelabinv-view.json} (5.7). Non-modal;
 * one per main window.
 */
public final class ManageViewsWindow extends JDialog {
  private static final long serialVersionUID = 1L;
  static final String EXT = ".homelabinv-view.json";

  private static ManageViewsWindow open;

  /**
   * Picks a file: {@code (save, suggested name)} → path or null. Tests replace it; the app uses a
   * file chooser.
   */
  static Function<Object[], Path> chooser = ManageViewsWindow::choose;

  /** "Last used" cell: sorts by time, shows "3 d ago" (empty when never opened). */
  record LastUsed(java.time.Instant at) implements Comparable<LastUsed> {
    @Override
    public int compareTo(LastUsed o) {
      return java.util.Comparator.nullsFirst(java.time.Instant::compareTo).compare(at, o.at);
    }

    @Override
    public String toString() {
      return at == null
          ? ""
          : dev.homelabinv.core.service.HistoryText.ago(at, java.time.Instant.now());
    }
  }

  private final transient AppContext ctx;
  private transient java.util.Map<java.util.UUID, java.time.Instant> lastUsed = java.util.Map.of();
  private final transient Rows<View> model =
      new Rows<>(
          List.of("Name", "Screen", "Owner", "Shared", "Pinned", "Shortcut", "Last used"),
          v ->
              new Object[] {
                v.name(),
                v.screen(),
                v.kind() == Kind.BUILTIN ? "Built-in" : v.ownerName(),
                v.kind() == Kind.BUILTIN || v.shared() ? "Everyone" : "Only me",
                v.pinned() ? "Yes" : "",
                v.shortcut() == null
                    ? ""
                    : dev.homelabinv.desktop.actions.Shortcuts.text("view.view" + v.shortcut()),
                new LastUsed(lastUsed.get(v.id()))
              });
  final HTable table;
  final InlineMessage note = new InlineMessage(InlineMessage.Kind.INFO, null);
  final JButton edit = Ui.named(new JButton("Edit…"), "manageEdit");
  final JButton rename = Ui.named(new JButton("Rename…"), "manageRename");
  final JButton duplicate = Ui.named(new JButton("Duplicate"), "manageDuplicate");
  final JButton delete = Ui.named(new JButton("Delete"), "manageDelete");
  final JButton pin = Ui.named(new JButton("Pin"), "managePin");
  final JButton export = Ui.named(new JButton("Export…"), "manageExport");
  final JButton importFile = Ui.named(new JButton("Import…"), "manageImport");
  private final transient Runnable reload = this::reload;

  /** Opens (or brings to front) the window. */
  public static ManageViewsWindow open(AppContext ctx, Window owner) {
    if (open != null && open.isDisplayable()) {
      open.reload();
      open.toFront();
      return open;
    }
    open = new ManageViewsWindow(ctx, owner);
    open.setVisible(true);
    return open;
  }

  @SuppressWarnings("this-escape")
  ManageViewsWindow(AppContext ctx, Window owner) {
    super(owner, "Manage Views", ModalityType.MODELESS);
    setName("manageViews");
    this.ctx = ctx;
    table = Ui.named(new HTable(model), "viewsTable");
    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    table.setEmptyText("No views yet");
    table.getSelectionModel().addListSelectionListener(e -> update());
    edit.addActionListener(e -> withSelected(v -> ViewsUi.edit(ctx, this, v)));
    rename.addActionListener(e -> withSelected(v -> ViewsUi.rename(ctx, this, v)));
    duplicate.addActionListener(e -> withSelected(v -> ViewsUi.duplicate(ctx, this, v)));
    delete.addActionListener(e -> withSelected(v -> ViewsUi.delete(ctx, this, v)));
    pin.addActionListener(e -> withSelected(v -> ViewsUi.pin(ctx, this, v, !v.pinned())));
    export.addActionListener(e -> withSelected(this::exportView));
    importFile.addActionListener(e -> importView());
    JPanel p =
        new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1, gap " + Ui.S8, "[grow,fill]"));
    p.add(note);
    p.add(new JScrollPane(table), "grow, push, " + Ui.minW(640) + ", " + Ui.minH(280));
    JPanel buttons = new JPanel(new MigLayout("insets 0, gap " + Ui.S8));
    buttons.setOpaque(false);
    for (JButton b : List.of(edit, rename, duplicate, delete, pin, export)) {
      buttons.add(b);
    }
    buttons.add(importFile, "gapleft push");
    p.add(buttons);
    setContentPane(p);
    pack();
    setLocationRelativeTo(owner);
    ViewsUi.onChanged(reload);
    reload();
    update();
  }

  @Override
  public void dispose() {
    ViewsUi.removeOnChanged(reload);
    if (open == this) {
      open = null;
    }
    super.dispose();
  }

  void reload() {
    View sel = model.at(table);
    Background.run(
        () -> {
          ViewService vs = new ViewService(ctx.db());
          return java.util.Map.entry(vs.list(ctx.actor(), null), vs.lastUsed(ctx.actor()));
        },
        loaded -> {
          List<View> list = loaded.getKey();
          lastUsed = loaded.getValue();
          model.set(list);
          if (sel != null) {
            for (int i = 0; i < list.size(); i++) {
              if (list.get(i).id().equals(sel.id())) {
                int r = table.convertRowIndexToView(i);
                table.getSelectionModel().setSelectionInterval(r, r);
              }
            }
          }
          update();
        },
        e -> ErrorDialog.show(this, e));
  }

  /** Rows shown (tests). */
  List<View> views() {
    return model.rows();
  }

  /** The "Last used" text of a view's row (tests). */
  String lastUsedText(String name) {
    for (View v : model.rows()) {
      if (v.name().equals(name)) {
        return new LastUsed(lastUsed.get(v.id())).toString();
      }
    }
    return null;
  }

  void select(String name) {
    for (int i = 0; i < model.rows().size(); i++) {
      if (model.rows().get(i).name().equals(name)) {
        int r = table.convertRowIndexToView(i);
        table.getSelectionModel().setSelectionInterval(r, r);
        return;
      }
    }
  }

  private void update() {
    View v = model.at(table);
    boolean editable = v != null && v.editableBy(ctx.actor());
    edit.setEnabled(v != null);
    edit.setText(editable || v == null ? "Edit…" : "Save as New…");
    rename.setEnabled(editable);
    duplicate.setEnabled(v != null);
    delete.setEnabled(editable);
    pin.setEnabled(v != null);
    pin.setText(v != null && v.pinned() ? "Unpin" : "Pin");
    export.setEnabled(v != null);
    importFile.setEnabled(ctx.can(Action.VIEW));
  }

  private void withSelected(java.util.function.Consumer<View> c) {
    View v = model.at(table);
    if (v != null) {
      c.accept(v);
    }
  }

  // ------------------------------------------------------------ import / export

  void exportView(View v) {
    Path to = chooser.apply(new Object[] {true, safe(v.name()) + EXT});
    if (to == null) {
      return;
    }
    Path file = to.toString().endsWith(EXT) ? to : Path.of(to + EXT);
    ViewsUi.run(
        this,
        () -> {
          Files.writeString(file, new ViewService(ctx.db()).export(v), StandardCharsets.UTF_8);
          return file;
        },
        f -> note.setMessage("Exported \"" + v.name() + "\" to " + f.getFileName() + "."));
  }

  void importView() {
    Path from = chooser.apply(new Object[] {false, null});
    if (from == null) {
      return;
    }
    ViewsUi.run(
        this,
        () -> {
          ViewService vs = new ViewService(ctx.db());
          ViewService.Imported imp = vs.read(Files.readString(from, StandardCharsets.UTF_8));
          String name = ViewsUi.freeName(vs, ctx, imp.input().screen(), imp.input().name());
          View saved = vs.save(ctx.actor(), ViewsUi.asNew(imp.input(), name));
          return new Object[] {saved, imp.dropped()};
        },
        r -> {
          View saved = (View) r[0];
          @SuppressWarnings("unchecked")
          List<String> dropped = (List<String>) r[1];
          note.setMessage(
              "Imported \""
                  + saved.name()
                  + "\"."
                  + (dropped.isEmpty()
                      ? ""
                      : " Dropped conditions on fields this install doesn't have: "
                          + String.join(", ", dropped)
                          + "."));
          ViewsUi.changed();
        });
  }

  private static String safe(String name) {
    String s = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
    return s.isEmpty() ? "view" : s.toLowerCase(Locale.ROOT).replace(' ', '-');
  }

  private static Path choose(Object[] a) {
    boolean save = (Boolean) a[0];
    JFileChooser fc = new JFileChooser();
    fc.setFileFilter(new FileNameExtensionFilter("HomelabInv views (*" + EXT + ")", "json"));
    if (save) {
      fc.setSelectedFile(new java.io.File((String) a[1]));
    }
    int r = save ? fc.showSaveDialog(open) : fc.showOpenDialog(open);
    return r == JFileChooser.APPROVE_OPTION ? fc.getSelectedFile().toPath() : null;
  }
}
