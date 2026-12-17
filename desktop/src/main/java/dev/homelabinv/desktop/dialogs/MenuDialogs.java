package dev.homelabinv.desktop.dialogs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.db.BackupService;
import dev.homelabinv.core.db.DbStatus;
import dev.homelabinv.core.db.DbStatusService;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.ItemService;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.core.service.StockService;
import dev.homelabinv.core.update.AppVersion;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.components.HTable;
import dev.homelabinv.desktop.text.ValueArea;
import dev.homelabinv.desktop.theme.NimbusTheme;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import dev.homelabinv.desktop.util.UiState;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;
import net.miginfocom.swing.MigLayout;

/** Small dialogs behind menu items of SPEC-MENUS section 3 that had no screen of their own. */
public final class MenuDialogs {
  private static final ObjectMapper JSON = new ObjectMapper();

  private MenuDialogs() {}

  // ------------------------------------------------------------------ File → Open by Tag or Code

  /** SPEC-MENUS 3.2: a small dialog with the last 10 codes; opens an item or a location. */
  public static void openByCode(
      Window owner, AppContext ctx, Consumer<Item> openItem, Consumer<Location> openLocation) {
    List<String> recent = new ArrayList<>(UiState.getList("open.recent"));
    // FIXES F-05: one picker for an item or a location (tag, code, name, serial, MAC); ↓ in the
    // empty field lists the last 10; a scan picks and opens at once
    dev.homelabinv.desktop.components.Picker<dev.homelabinv.desktop.components.Pickers.Found> code =
        dev.homelabinv.desktop.components.Pickers.itemOrLocation(ctx, "open", null, recent);
    code.setEnterSubmits(true);
    code.field().setColumns(26);
    JDialog d = new JDialog(owner, "Open by Tag or Code", JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("openByCode");
    JPanel p = new JPanel(new MigLayout("insets 16, wrap 1", "[360!,fill]"));
    p.add(new JLabel("Asset tag, location code, name, serial or MAC"));
    p.add(code);
    if (!recent.isEmpty()) {
      p.add(dev.homelabinv.desktop.ui.Ui.secondaryLabel("↓ shows the last " + recent.size()));
    }
    JButton open = new JButton("Open");
    JButton cancel = new JButton("Cancel");
    p.add(open, "split 2, right, growx 0, gaptop 8");
    p.add(cancel, "growx 0");
    boolean[] ok = {false};
    String[] label = {null};
    open.addActionListener(
        e -> {
          String typed = code.value() == null ? code.typedText() : null;
          if (code.resolveTyped() && code.value() != null) {
            ok[0] = true;
            d.dispose();
          } else if (typed != null && !typed.isBlank()) {
            // PENDING-LABELS 5.1: a pending (or not printed) label isn't an item: fill it
            label[0] = dev.homelabinv.desktop.labels.FillLabelBox.waitingCode(ctx, typed);
            if (label[0] != null) {
              d.dispose();
            }
          }
        });
    cancel.addActionListener(e -> d.dispose());
    d.getRootPane().setDefaultButton(open);
    d.addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowOpened(java.awt.event.WindowEvent e) {
            // requestFocusInWindow before setVisible does nothing on a modal dialog
            code.field().requestFocusInWindow();
            code.field().selectAll();
          }
        });
    d.setContentPane(p);
    d.pack();
    d.setLocationRelativeTo(owner);
    d.setVisible(true);
    if (label[0] != null) {
      dev.homelabinv.desktop.labels.FillWindow.open(owner, ctx, label[0]);
      return;
    }
    if (!ok[0] || code.value() == null) {
      return;
    }
    dev.homelabinv.desktop.components.Pickers.Found found = code.value();
    String input = found.code();
    recent.remove(input);
    recent.add(0, input);
    UiState.putList("open.recent", recent.subList(0, Math.min(10, recent.size())));
    UiState.save();
    if (found.location() != null) {
      openLocation.accept(found.location());
    } else {
      openItem.accept(found.item());
    }
  }

  // ------------------------------------------------------------------ File → Backup Now

  /** Admin: dumps the database into a chosen folder (same as {@code inv backup}). */
  public static void backupNow(Window owner, AppContext ctx) {
    JFileChooser fc = new JFileChooser();
    fc.setDialogTitle("Backup to folder");
    fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
    if (fc.showSaveDialog(owner) != JFileChooser.APPROVE_OPTION) {
      return;
    }
    Path dir = fc.getSelectedFile().toPath();
    Background.run(
        () -> new BackupService(ctx.cfg(), ctx.db()).backup(dir, true, false),
        r ->
            JOptionPane.showMessageDialog(
                owner,
                "Backup written to\n"
                    + r.file()
                    + "\n"
                    + r.tables()
                    + " tables, "
                    + r.rows()
                    + " rows ("
                    + r.method()
                    + ")",
                "Backup Now",
                JOptionPane.INFORMATION_MESSAGE),
        e -> ErrorDialog.show(owner, e));
  }

  // ------------------------------------------------------------------ Admin → Settings

  /** All settings as key / JSON value; admins can edit, others only read (SPEC-MENUS 3.9). */
  public static void settings(Window owner, AppContext ctx) {
    boolean admin = ctx.can(Action.MANAGE_SETTINGS);
    Background.run(
        () ->
            ctx.db()
                .jdbi()
                .withHandle(
                    h ->
                        h.createQuery(
                                "SELECT setting_key, CAST(value AS CHAR) v FROM settings"
                                    + " ORDER BY setting_key")
                            .map((rs, c) -> new String[] {rs.getString(1), rs.getString(2)})
                            .list()),
        rows -> {
          DefaultTableModel m =
              new DefaultTableModel(new Object[] {"Setting", "Value (JSON)"}, 0) {
                private static final long serialVersionUID = 1L;

                @Override
                public boolean isCellEditable(int r, int c) {
                  return false;
                }
              };
          for (String[] r : rows) {
            boolean secret = r[0].contains("token") || r[0].contains("password");
            m.addRow(new Object[] {r[0], secret ? "\"••••••\"" : r[1]});
          }
          HTable t = new HTable(m);
          t.setName("settingsTable");
          t.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
          t.getColumnModel().getColumn(0).setPreferredWidth(Ui.px(220));
          t.getColumnModel().getColumn(1).setPreferredWidth(Ui.px(420));
          JDialog d = new JDialog(owner, "Settings", JDialog.ModalityType.APPLICATION_MODAL);
          JPanel p =
              new JPanel(new MigLayout("insets 10, wrap 1", "[grow,fill]", "[][grow,fill][]"));
          p.add(
              new JLabel(
                  admin
                      ? "Double-click a setting to change it. Values are JSON."
                      : "Settings are read-only: only admins can change them."));
          p.add(new JScrollPane(t));
          JButton edit = new JButton("Edit…");
          edit.setEnabled(admin);
          JButton close = new JButton("Close");
          close.addActionListener(e -> d.dispose());
          p.add(edit, "split 2, right, growx 0");
          p.add(close, "growx 0");
          Runnable doEdit =
              () -> {
                int r = t.getSelectedRow();
                if (r < 0 || !admin) {
                  return;
                }
                String key = (String) m.getValueAt(t.convertRowIndexToModel(r), 0);
                String current = rows.get(t.convertRowIndexToModel(r))[1];
                String v =
                    (String)
                        JOptionPane.showInputDialog(
                            d,
                            key,
                            "Change setting",
                            JOptionPane.PLAIN_MESSAGE,
                            null,
                            null,
                            current);
                if (v == null || v.equals(current)) {
                  return;
                }
                Background.run(
                    () -> {
                      JsonNode node = JSON.readTree(v);
                      ctx.db()
                          .jdbi()
                          .useTransaction(h -> SettingsService.put(h, ctx.actor(), key, node));
                      return node;
                    },
                    node -> {
                      rows.get(t.convertRowIndexToModel(r))[1] = node.toString();
                      m.setValueAt(node.toString(), r, 1);
                    },
                    e -> ErrorDialog.show(d, e));
              };
          edit.addActionListener(e -> doEdit.run());
          t.addMouseListener(
              new java.awt.event.MouseAdapter() {
                @Override
                public void mouseClicked(java.awt.event.MouseEvent e) {
                  if (e.getClickCount() == 2) {
                    doEdit.run();
                  }
                }
              });
          d.setContentPane(p);
          d.setSize(Ui.size(720, 520));
          d.setLocationRelativeTo(owner);
          d.setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }

  // ------------------------------------------------------------------ Admin → Deleted Items

  /** Soft-deleted items with Restore (SPEC 3 rule: admins restore within 30 days). */
  public static void deletedItems(Window owner, AppContext ctx, Runnable after) {
    ItemService items = new ItemService(ctx.db());
    Background.run(
        items::deleted,
        list -> {
          DefaultTableModel m =
              new DefaultTableModel(new Object[] {"Tag", "Name", "Serial"}, 0) {
                private static final long serialVersionUID = 1L;

                @Override
                public boolean isCellEditable(int r, int c) {
                  return false;
                }
              };
          for (Item i : list) {
            m.addRow(new Object[] {i.assetTag(), i.name(), i.serialNumber()});
          }
          HTable t = new HTable(m);
          t.setName("deletedTable");
          JDialog d = new JDialog(owner, "Deleted Items", JDialog.ModalityType.APPLICATION_MODAL);
          JPanel p =
              new JPanel(new MigLayout("insets 10, wrap 1", "[grow,fill]", "[][grow,fill][]"));
          p.add(
              new JLabel(
                  list.size() + " deleted item(s). Restore puts them back where they were."));
          p.add(new JScrollPane(t));
          JButton restore = new JButton("Restore");
          restore.setEnabled(ctx.can(Action.RESTORE_OR_PURGE));
          JButton close = new JButton("Close");
          close.addActionListener(e -> d.dispose());
          restore.addActionListener(
              e -> {
                List<Item> sel = new ArrayList<>();
                for (int r : t.getSelectedRows()) {
                  sel.add(list.get(t.convertRowIndexToModel(r)));
                }
                if (sel.isEmpty()) {
                  return;
                }
                Background.run(
                    () -> {
                      for (Item i : sel) {
                        items.restore(ctx.actor(), i.id());
                      }
                      return null;
                    },
                    x -> {
                      d.dispose();
                      after.run();
                    },
                    ex -> ErrorDialog.show(d, ex));
              });
          p.add(restore, "split 2, right, growx 0");
          p.add(close, "growx 0");
          d.setContentPane(p);
          d.setSize(Ui.size(620, 460));
          d.setLocationRelativeTo(owner);
          d.setVisible(true);
        },
        e -> ErrorDialog.show(owner, e));
  }

  // ------------------------------------------------------------------ Admin → Database Status

  public static void databaseStatus(Window owner, AppContext ctx) {
    Background.run(
        () -> new DbStatusService(ctx.db()).status(),
        st -> {
          StringBuilder b = new StringBuilder();
          b.append("Server: ").append(st.host()).append(':').append(st.port());
          b.append(" (").append(st.serverHostname()).append(")\n");
          b.append("Database: ").append(st.database()).append('\n');
          b.append("MySQL ").append(st.mysqlVersion()).append('\n');
          b.append("TLS: ").append(st.tlsCipher() == null ? "off" : st.tlsCipher()).append('\n');
          b.append("Schema: ").append(st.schema().current());
          b.append(" (this app expects ").append(st.schema().expected()).append(")\n");
          b.append("innodb_ft_min_token_size: ").append(st.ftMinTokenSize()).append('\n');
          b.append(String.format(Locale.ROOT, "Latency: %.1f ms%n%nRows:%n", st.latencyMs()));
          st.rowCounts()
              .forEach((k, v) -> b.append("  ").append(k).append(": ").append(v).append('\n'));
          ValueArea a = new ValueArea(b.toString());
          a.setFont(
              new java.awt.Font(
                  java.awt.Font.MONOSPACED, java.awt.Font.PLAIN, a.getFont().getSize()));
          JScrollPane sp = new JScrollPane(a);
          sp.setPreferredSize(Ui.size(480, 360));
          JOptionPane.showMessageDialog(
              owner, sp, "Database Status", JOptionPane.INFORMATION_MESSAGE);
        },
        e -> ErrorDialog.show(owner, e));
  }

  // ------------------------------------------------------------------ Help

  /** The CHANGELOG section of this version (bundled at build time). */
  public static void whatsNew(Window owner) {
    String version = AppVersion.current().version();
    String text = changelogSection(readChangelog(), version);
    JTextArea a = new ValueArea(text.isBlank() ? "No release notes for " + version + "." : text);
    JScrollPane sp = new JScrollPane(a);
    sp.setPreferredSize(Ui.size(560, 420));
    JOptionPane.showMessageDialog(
        owner, sp, "What's New in " + version, JOptionPane.INFORMATION_MESSAGE);
  }

  static String readChangelog() {
    try (InputStream in = MenuDialogs.class.getResourceAsStream("/CHANGELOG.md")) {
      return in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      return "";
    }
  }

  /** The "## x.y.z" section for {@code version} (without a leading v and build metadata). */
  static String changelogSection(String changelog, String version) {
    String v = version.replaceFirst("^v", "").replaceFirst("[+-].*$", "");
    String[] lines = changelog.split("\n", -1);
    StringBuilder b = new StringBuilder();
    boolean in = false;
    for (String line : lines) {
      if (line.startsWith("## ")) {
        if (in) {
          break;
        }
        in = line.substring(3).trim().startsWith(v);
        continue;
      }
      if (in) {
        b.append(line).append('\n');
      }
    }
    return b.toString().trim();
  }

  /** Where the desktop app writes its log (see logback.xml). */
  public static Path logDir() {
    String p = System.getProperty("hlinv.log.dir");
    return p != null ? Path.of(p) : dev.homelabinv.desktop.util.LogDir.path();
  }

  public static void openLogFolder(Component owner) {
    Path dir = logDir();
    try {
      Files.createDirectories(dir);
      if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
        Desktop.getDesktop().open(dir.toFile());
        return;
      }
    } catch (IOException | UnsupportedOperationException e) {
      // fall through to showing the path
    }
    JOptionPane.showMessageDialog(
        owner, new ValueArea(dir.toString()), "Log folder", JOptionPane.INFORMATION_MESSAGE);
  }

  /**
   * Help → Copy Diagnostics (SPEC-MENUS 3.10): versions, OS, look and feel, MySQL, schema and the
   * last 20 log lines with passwords masked.
   */
  public static String diagnostics(DbStatus st) {
    StringBuilder b = new StringBuilder();
    b.append("HomelabInv ").append(AppVersion.current().version()).append('\n');
    b.append("Java ")
        .append(System.getProperty("java.version"))
        .append(" (")
        .append(System.getProperty("java.vendor"))
        .append(")\n");
    b.append("OS ")
        .append(System.getProperty("os.name"))
        .append(' ')
        .append(System.getProperty("os.version"))
        .append(' ')
        .append(System.getProperty("os.arch"))
        .append('\n');
    b.append("Look and feel: ").append(NimbusTheme.activeLookAndFeel()).append('\n');
    b.append("UI scale: ").append(System.getProperty("sun.java2d.uiScale", "1.0")).append('\n');
    if (st == null) {
      b.append("MySQL: not connected\n");
    } else {
      b.append(
          String.format(
              Locale.ROOT,
              "MySQL %s, %.1f ms, schema %d%n",
              st.mysqlVersion(),
              st.latencyMs(),
              st.schema().current()));
    }
    b.append("\nLast log lines:\n");
    for (String line : lastLogLines(20)) {
      b.append(mask(line)).append('\n');
    }
    return b.toString();
  }

  public static void copyDiagnostics(Component owner, DbStatus st) {
    String text = diagnostics(st);
    Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
    JOptionPane.showMessageDialog(
        owner,
        "Diagnostics copied to the clipboard.",
        "Copy Diagnostics",
        JOptionPane.INFORMATION_MESSAGE);
  }

  static List<String> lastLogLines(int n) {
    Path f = logDir().resolve("homelabinv.log");
    try {
      List<String> all = Files.readAllLines(f, StandardCharsets.UTF_8);
      return all.subList(Math.max(0, all.size() - n), all.size());
    } catch (IOException e) {
      return List.of("(no log file at " + f + ")");
    }
  }

  static String mask(String line) {
    return line.replaceAll("(?i)(password|passwd|token|secret)([=:]\\s*)\\S+", "$1$2***");
  }

  // ------------------------------------------------------------------ Item

  /**
   * Item → Put Into…: an item picker for the parent (FIXES F-05: not the moved items, not their
   * parts, not consumables) and an optional slot.
   */
  public static void putInto(Window owner, AppContext ctx, List<Item> items, Runnable after) {
    ItemService s = new ItemService(ctx.db());
    java.util.Set<java.util.UUID> moved =
        items.stream().map(Item::id).collect(java.util.stream.Collectors.toSet());
    // computed once, on the picker's background thread
    java.util.function.Supplier<java.util.Set<java.util.UUID>> excluded =
        new java.util.function.Supplier<>() {
          private volatile java.util.Set<java.util.UUID> set;

          @Override
          public java.util.Set<java.util.UUID> get() {
            if (set == null) {
              java.util.Set<java.util.UUID> x = new java.util.HashSet<>(moved);
              for (java.util.UUID id : moved) {
                x.addAll(s.descendantIds(id));
              }
              set = x;
            }
            return set;
          }
        };
    var parent =
        dev.homelabinv.desktop.components.Pickers.item(
            ctx,
            "putIntoParent",
            i -> !i.consumable() && !excluded.get().contains(i.id()),
            "not the moved items, their parts or consumables");
    JTextField slot = new JTextField(8);
    slot.setName("putIntoSlot");
    JDialog d =
        new JDialog(
            owner,
            items.size() == 1
                ? "Put " + items.get(0).assetTag() + " into…"
                : "Put " + items.size() + " items into…",
            JDialog.ModalityType.APPLICATION_MODAL);
    d.setName("putIntoDialog");
    JButton ok = dev.homelabinv.desktop.ui.Buttons.primary("Put into");
    ok.setName("putIntoButton");
    JButton cancel = new JButton("Cancel");
    JPanel p =
        new JPanel(
            new MigLayout(
                dev.homelabinv.desktop.ui.Ui.dialogInsets() + ", wrap 2",
                dev.homelabinv.desktop.ui.Ui.formColumns()));
    p.add(new JLabel("Parent item"));
    p.add(parent, "w 380:440");
    p.add(new JLabel("Slot (optional)"));
    p.add(slot);
    p.add(dev.homelabinv.desktop.ui.Buttons.bar(d.getRootPane(), ok, cancel), "span 2, gaptop 8");
    cancel.addActionListener(e -> d.dispose());
    ok.addActionListener(
        e -> {
          if (!parent.resolveTyped() || parent.value() == null) {
            parent.requestFocusInWindow();
            return;
          }
          java.util.UUID par = parent.valueId();
          d.dispose();
          List<java.util.UUID> ids = items.stream().map(Item::id).toList();
          String sl = slot.getText().isBlank() ? null : slot.getText().trim();
          Background.run(
              () -> s.putInto(ctx.actor(), par, ids, sl),
              r -> {
                dev.homelabinv.desktop.actions.ItemUndo.moved( // SPEC-MENUS 6.4
                    ctx, "Put Into", items, () -> s.putInto(ctx.actor(), par, ids, sl));
                after.run();
              },
              x -> ErrorDialog.show(owner, x));
        });
    d.setContentPane(p);
    d.pack();
    dev.homelabinv.desktop.ui.Ui.centre(d, owner);
    d.setVisible(true);
  }

  /** Item → Take Out of Parent: back into the parent's location. */
  public static void takeOut(Window owner, AppContext ctx, List<Item> items, Runnable after) {
    ItemService s = new ItemService(ctx.db());
    Background.run(
        () -> {
          for (Item i : items) {
            if (i.parentId() != null) {
              s.takeOut(ctx.actor(), i.id(), null);
            }
          }
          return null;
        },
        r -> {
          List<Item> had = items.stream().filter(i -> i.parentId() != null).toList();
          dev.homelabinv.desktop.actions.ItemUndo.moved( // SPEC-MENUS 6.4
              ctx,
              "Take Out",
              had,
              () -> {
                for (Item i : had) {
                  s.takeOut(ctx.actor(), i.id(), null);
                }
              });
          after.run();
        },
        e -> ErrorDialog.show(owner, e));
  }

  /** Item → Use or Add Stock…: a signed quantity and a reason (SPEC 8.5). */
  public static void stock(Window owner, AppContext ctx, Item item, Runnable after) {
    JTextField qty = new JTextField("-1", 8);
    JComboBox<String> reason = new JComboBox<>(new String[] {"used", "restock", "correction"});
    dev.homelabinv.desktop.theme.Codes.labels(reason, "stock_reason");
    JTextField note = new JTextField(20);
    JPanel p = new JPanel(new MigLayout("insets 0, wrap 2", "[right][grow,fill]"));
    p.add(new JLabel(item.assetTag() + " " + item.name()), "span 2, left");
    p.add(new JLabel("Change (− uses, + adds)"));
    p.add(qty);
    p.add(new JLabel("Reason"));
    p.add(reason);
    p.add(new JLabel("Note"));
    p.add(note);
    reason.addActionListener(
        e -> {
          if ("restock".equals(reason.getSelectedItem()) && qty.getText().startsWith("-")) {
            qty.setText(qty.getText().substring(1));
          }
        });
    if (JOptionPane.showConfirmDialog(owner, p, "Use or Add Stock", JOptionPane.OK_CANCEL_OPTION)
        != JOptionPane.OK_OPTION) {
      return;
    }
    Background.run(
        () ->
            new StockService(ctx.db())
                .move(
                    ctx.actor(),
                    item.id(),
                    new BigDecimal(qty.getText().trim().replace(',', '.')),
                    (String) reason.getSelectedItem(),
                    note.getText().isBlank() ? null : note.getText()),
        r -> after.run(),
        e -> ErrorDialog.show(owner, e));
  }

  // ------------------------------------------------------------------ Tools → Test Print

  /** Pick a printer, print the calibration label (SPEC 6.3 step 7). */
  public static void testPrint(Window owner, AppContext ctx) {
    PrintService ps = new PrintService(ctx.db());
    Background.run(
        ps::printers,
        printers -> {
          if (printers.isEmpty()) {
            JOptionPane.showMessageDialog(owner, "No printers are set up yet (Tools → Printers).");
            return;
          }
          Map<String, Printer> byName = new LinkedHashMap<>();
          printers.forEach(pr -> byName.put(pr.name(), pr));
          Object pick =
              JOptionPane.showInputDialog(
                  owner,
                  "Printer",
                  "Test Print",
                  JOptionPane.PLAIN_MESSAGE,
                  null,
                  byName.keySet().toArray(),
                  byName.keySet().iterator().next());
          if (pick == null) {
            return;
          }
          Background.run(
              () -> ps.test(ctx.actor(), byName.get(pick.toString())),
              o ->
                  JOptionPane.showMessageDialog(
                      owner,
                      "Test label " + o.mode() + (o.warning() == null ? "." : ".\n" + o.warning()),
                      "Test Print",
                      JOptionPane.INFORMATION_MESSAGE),
              e -> ErrorDialog.show(owner, e));
        },
        e -> ErrorDialog.show(owner, e));
  }
}
