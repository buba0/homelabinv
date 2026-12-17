package dev.homelabinv.desktop.dialogs;

import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.service.IconService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.ui.CustomIcons;
import dev.homelabinv.desktop.ui.Icons;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.Component;
import java.awt.Window;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import net.miginfocom.swing.MigLayout;

/**
 * Icons for categories: the built-in set plus your own (stored in the database, so every device has
 * them). {@link #pick} is the chooser used by the category forms; {@link #panel} is the Icons tab
 * of Categories and Fields. "Add your own…" takes a PNG, JPEG, GIF or BMP file.
 */
public final class IconPicker {
  private IconPicker() {}

  /** A grid of icon names (built-in and {@code custom:…}) with a search field. */
  static final class Grid {
    final DefaultListModel<String> model = new DefaultListModel<>();
    final JList<String> list = new JList<>(model);
    final JTextField search = new JTextField(16);
    private final boolean builtins;

    Grid(boolean builtins) {
      this.builtins = builtins;
      list.setName("iconGrid");
      list.setLayoutOrientation(JList.HORIZONTAL_WRAP);
      list.setVisibleRowCount(-1);
      list.setFixedCellWidth(Ui.px(104));
      list.setFixedCellHeight(Ui.px(64));
      list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
      list.setCellRenderer(
          new DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;

            @Override
            public Component getListCellRendererComponent(
                JList<?> l, Object v, int i, boolean s, boolean f) {
              String n = String.valueOf(v);
              String custom = IconService.customName(n);
              super.getListCellRendererComponent(l, custom != null ? custom : n, i, s, f);
              setIcon(Icons.get(n, Ui.px(28), custom != null ? null : getForeground()));
              setVerticalTextPosition(BOTTOM);
              setHorizontalTextPosition(CENTER);
              setHorizontalAlignment(CENTER);
              setToolTipText(custom != null ? custom + " (your own icon)" : n);
              return this;
            }
          });
      search.setName("iconSearch");
      search.putClientProperty("JTextField.placeholderText", "Search icons");
      search
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                @Override
                public void insertUpdate(DocumentEvent e) {
                  fill();
                }

                @Override
                public void removeUpdate(DocumentEvent e) {
                  fill();
                }

                @Override
                public void changedUpdate(DocumentEvent e) {
                  fill();
                }
              });
      fill();
    }

    void fill() {
      String sel = list.getSelectedValue();
      String q = search.getText().strip().toLowerCase(Locale.ROOT);
      model.clear();
      List<String> all = new ArrayList<>();
      CustomIcons.names().forEach(n -> all.add(IconService.PREFIX + n));
      if (builtins) {
        all.addAll(Icons.NAMES);
      }
      for (String n : all) {
        if (q.isEmpty() || n.toLowerCase(Locale.ROOT).contains(q)) {
          model.addElement(n);
        }
      }
      if (sel != null) {
        list.setSelectedValue(sel, true);
      }
    }
  }

  /** Opens the chooser; returns the picked icon name, or null when cancelled. */
  public static String pick(Window owner, AppContext ctx, String current) {
    JDialog d = new JDialog(owner, "Icon", JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("iconPicker");
    Grid g = new Grid(true);
    String[] result = {null};
    JButton add = new JButton("Add your own…");
    add.setName("iconAdd");
    add.setEnabled(ctx.can(Action.EDIT_CATEGORIES));
    JButton del = new JButton("Delete");
    del.setName("iconDelete");
    del.setEnabled(false);
    JButton ok = new JButton("Choose");
    ok.setName("iconChoose");
    JButton cancel = new JButton("Cancel");
    Runnable sync =
        () -> {
          String s = g.list.getSelectedValue();
          ok.setEnabled(s != null);
          del.setEnabled(
              s != null && IconService.customName(s) != null && ctx.can(Action.MANAGE_CATEGORIES));
        };
    g.list.addListSelectionListener(e -> sync.run());
    add.addActionListener(
        e ->
            add(
                d,
                ctx,
                made -> {
                  g.fill();
                  g.list.setSelectedValue(made.ref(), true);
                }));
    del.addActionListener(e -> delete(d, ctx, g.list.getSelectedValue(), g::fill));
    ok.addActionListener(
        e -> {
          result[0] = g.list.getSelectedValue();
          d.dispose();
        });
    cancel.addActionListener(e -> d.dispose());
    g.list.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent e) {
            if (e.getClickCount() == 2 && g.list.getSelectedValue() != null) {
              ok.doClick();
            }
          }
        });
    JPanel p =
        new JPanel(new MigLayout(Ui.dialogInsets() + ", wrap 1", "[grow,fill]", "[][grow,fill][]"));
    p.add(g.search);
    p.add(new JScrollPane(g.list), "grow, " + Ui.minW(480) + ", " + Ui.minH(320));
    p.add(add, "split 4, growx 0");
    p.add(del, "growx 0");
    p.add(ok, "growx 0, gapleft push");
    p.add(cancel, "growx 0");
    d.setContentPane(p);
    d.getRootPane().setDefaultButton(ok);
    d.getRootPane()
        .registerKeyboardAction(
            e -> d.dispose(),
            javax.swing.KeyStroke.getKeyStroke("ESCAPE"),
            JComponent.WHEN_IN_FOCUSED_WINDOW);
    // pick up icons other devices added since the last sync
    Background.run(
        () -> {
          CustomIcons.refreshIfChanged(ctx.db());
          return null;
        },
        x -> g.fill(),
        e -> {});
    if (current != null) {
      g.list.setSelectedValue(current, true);
    }
    sync.run();
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
    return result[0];
  }

  /** The Icons tab of Categories and Fields: your own icons, Add your own…, Delete. */
  public static JPanel panel(AppContext ctx) {
    Grid g = new Grid(false);
    JLabel note =
        new JLabel(
            "Your own icons for categories. They are stored in the database, so every computer"
                + " sees them. PNG, JPEG, GIF or BMP, up to 2 MB; square pictures look best.");
    note.setForeground(Tokens.MUTED_TEXT.color());
    JLabel empty = new JLabel("No icons of your own yet · Add your own… to upload one");
    empty.setForeground(Tokens.MUTED_TEXT.color());
    JButton add = new JButton("Add your own…");
    add.setName("iconsTabAdd");
    add.setEnabled(ctx.can(Action.EDIT_CATEGORIES));
    JButton del = new JButton("Delete");
    del.setName("iconsTabDelete");
    del.setEnabled(false);
    JPanel p = new JPanel(new MigLayout("insets 12, wrap 1", "[grow,fill]", "[][][grow,fill][]"));
    p.setName("iconsPanel");
    Runnable refresh =
        () -> {
          g.fill();
          empty.setVisible(g.model.isEmpty());
        };
    g.list.addListSelectionListener(
        e ->
            del.setEnabled(g.list.getSelectedValue() != null && ctx.can(Action.MANAGE_CATEGORIES)));
    add.addActionListener(
        e ->
            add(
                javax.swing.SwingUtilities.getWindowAncestor(p),
                ctx,
                made -> {
                  refresh.run();
                  g.list.setSelectedValue(made.ref(), true);
                }));
    del.addActionListener(
        e ->
            delete(
                javax.swing.SwingUtilities.getWindowAncestor(p),
                ctx,
                g.list.getSelectedValue(),
                refresh));
    CustomIcons.onChange(refresh);
    p.add(note);
    p.add(g.search, "growx 0, " + Ui.w(240));
    p.add(new JScrollPane(g.list));
    p.add(empty, "hidemode 3");
    p.add(add, "split 2, growx 0");
    p.add(del, "growx 0");
    Background.run(
        () -> {
          CustomIcons.refreshIfChanged(ctx.db());
          return null;
        },
        x -> refresh.run(),
        e -> {});
    refresh.run();
    return p;
  }

  /** File chooser → name → upload; calls {@code after} with the stored icon. */
  static void add(
      Window owner, AppContext ctx, java.util.function.Consumer<IconService.CustomIcon> after) {
    JFileChooser fc = new JFileChooser();
    fc.setDialogTitle("Add your own icon");
    fc.setFileFilter(
        new FileNameExtensionFilter(
            "Pictures (PNG, JPEG, GIF, BMP)", "png", "jpg", "jpeg", "gif", "bmp"));
    if (fc.showOpenDialog(owner) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    java.io.File f = fc.getSelectedFile();
    String base = f.getName().replaceFirst("\\.[^.]+$", "");
    String suggested = IconService.normalise(base);
    String name =
        (String)
            JOptionPane.showInputDialog(
                owner,
                "Name for this icon (letters, digits, - or _):",
                "Add your own icon",
                JOptionPane.PLAIN_MESSAGE,
                null,
                null,
                suggested == null ? "" : suggested);
    if (name == null) {
      return;
    }
    Background.run(
        () -> {
          IconService.CustomIcon made =
              new IconService(ctx.db()).add(ctx.actor(), name, Files.readAllBytes(f.toPath()));
          CustomIcons.load(ctx.db());
          return made;
        },
        after::accept,
        e -> ErrorDialog.show(owner, e));
  }

  /** Deletes a custom icon after asking (refused while a category uses it). */
  static void delete(Window owner, AppContext ctx, String value, Runnable after) {
    String n = IconService.customName(value);
    if (n == null) {
      n = value;
    }
    if (n == null) {
      return;
    }
    String name = n;
    if (JOptionPane.showConfirmDialog(
            owner,
            "Delete the icon " + name + " from every computer?",
            "Delete icon",
            JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) {
      return;
    }
    Background.run(
        () -> {
          IconService s = new IconService(ctx.db());
          IconService.CustomIcon i =
              s.list().stream().filter(x -> x.name().equals(name)).findFirst().orElse(null);
          if (i != null) {
            s.delete(ctx.actor(), i.id());
          }
          CustomIcons.load(ctx.db());
          return null;
        },
        x -> after.run(),
        e -> ErrorDialog.show(owner, e));
  }
}
