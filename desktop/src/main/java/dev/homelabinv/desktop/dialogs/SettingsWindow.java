package dev.homelabinv.desktop.dialogs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.domain.Printer;
import dev.homelabinv.core.notify.Channels;
import dev.homelabinv.core.print.PrintService;
import dev.homelabinv.core.service.SettingDefs;
import dev.homelabinv.core.service.SettingDefs.Def;
import dev.homelabinv.core.service.SettingsService;
import dev.homelabinv.desktop.AppContext;
import dev.homelabinv.desktop.frame.CommandPalette;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.ui.InlineMessage;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.ui.Ui;
import dev.homelabinv.desktop.util.Background;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.miginfocom.swing.MigLayout;

/**
 * FIXES F-17: the Settings window. Pages on the left (search at the top filters fields across all
 * pages), a form on the right built from {@link SettingDefs}: a control per type, help text,
 * validation as you type, Reset next to changed values, Discard changes / Save (Mod+S). Shared
 * settings need the admin role (read-only otherwise); Appearance and This computer are stored on
 * this machine. Admins can open the raw table with "Show all settings as a table".
 */
public final class SettingsWindow extends JDialog {
  private static final ObjectMapper JSON = new ObjectMapper();
  static final String SEARCH_PREFIX = "› ";

  private final AppContext ctx;
  private final boolean admin;
  private final Map<String, JsonNode> stored = new LinkedHashMap<>();
  private final Map<String, Field> fields = new LinkedHashMap<>();
  private final Map<String, String> localChanges = new LinkedHashMap<>();
  private final CardLayout cards = new CardLayout();
  private final JPanel right = new JPanel(cards);
  private final DefaultListModel<String> pageModel = new DefaultListModel<>();
  private final JList<String> pages = new JList<>(pageModel);
  private final JTextField search = new JTextField(18);
  private final JButton save = new JButton("Save");
  private final JButton discard = new JButton("Discard changes");
  private final JLabel status = new JLabel(" ");
  private final List<Printer> printers = new ArrayList<>();
  private final List<dev.homelabinv.core.domain.LabelTemplate> templates = new ArrayList<>();
  private boolean loading = true;

  /** One setting's row: control, Reset link, error line. */
  final class Field {
    final Def def;
    final JComponent control;
    final java.util.function.Supplier<String> get;
    final Consumer<String> set;
    final JLabel error = new JLabel(" ");
    final JLabel reset = new JLabel("<html><u>Reset</u></html>");
    final JPanel row;

    Field(
        Def def,
        JComponent control,
        java.util.function.Supplier<String> get,
        Consumer<String> set) {
      this.def = def;
      this.control = control;
      this.get = get;
      this.set = set;
      error.setForeground(Tokens.DANGER.color());
      error.setFont(Ui.secondary());
      error.setName("error." + def.key());
      reset.setName("reset." + def.key());
      reset.setForeground(Tokens.ACCENT.color());
      reset.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
      reset.setToolTipText("Back to " + shown(def, def.defaultValue()));
      reset.addMouseListener(
          new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent e) {
              if (control.isEnabled()) {
                set.accept(def.text(def.defaultValue()));
                changed();
              }
            }
          });
      control.setName("setting." + def.key());
      if (control.getToolTipText() == null) {
        control.setToolTipText(dev.homelabinv.desktop.ui.FieldHelp.setting(def));
      }
      row = new JPanel(new MigLayout("insets 0, gap 8, wrap 2", "[grow,fill][]"));
      row.setOpaque(false);
      row.add(control, "growx");
      row.add(reset);
      JLabel help = new JLabel(def.help());
      help.setFont(Ui.secondary());
      help.setForeground(Tokens.MUTED_TEXT.color());
      row.add(help, "span 2");
      row.add(error, "span 2, hidemode 3");
    }

    String text() {
      return get.get();
    }

    boolean dirty() {
      if (error() != null) {
        return true;
      }
      return !SettingDefs.Def.same(
          def.json(text()), stored.getOrDefault(def.key(), def.defaultValue()));
    }

    String error() {
      return def.validate(text());
    }

    void refresh() {
      String err = error();
      error.setText(err == null ? " " : err);
      error.setVisible(err != null);
      // channel cards and the matrix have no Reset: it would read as "delete this channel"
      reset.setVisible(def.type() != SettingDefs.Type.DIALOG && def.changedFromDefault(text()));
    }
  }

  private SettingsWindow(Window owner, AppContext ctx, String page) {
    super(owner, "Settings", ModalityType.APPLICATION_MODAL);
    this.ctx = ctx;
    this.admin = ctx.can(Action.MANAGE_SETTINGS);
    setName("settingsWindow");
    setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
    addWindowListener(
        new java.awt.event.WindowAdapter() {
          @Override
          public void windowClosing(java.awt.event.WindowEvent e) {
            close();
          }
        });
    search.setName("settingsSearch");
    search.putClientProperty("JTextField.placeholderText", "Search settings");
    pages.setName("settingsPages");
    pages.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    pages.setCellRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            super.getListCellRendererComponent(l, v, i, s, f);
            setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
            if (v instanceof String str && str.startsWith(SEARCH_PREFIX)) {
              setText(str.substring(SEARCH_PREFIX.length()));
            }
            return this;
          }
        });
    showPages(null);
    pages.addListSelectionListener(
        e -> {
          if (!e.getValueIsAdjusting() && pages.getSelectedValue() != null) {
            open(pages.getSelectedValue());
          }
        });
    search
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                filter();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                filter();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                filter();
              }
            });
    JCheckBox advanced = new JCheckBox("Show all settings as a table");
    advanced.setName("settingsAdvanced");
    advanced.setVisible(admin);
    advanced.addActionListener(
        e -> {
          if (advanced.isSelected()) {
            advanced.setSelected(false);
            MenuDialogs.settings(this, ctx);
          }
        });
    JPanel left = new JPanel(new MigLayout("insets 12, wrap 1", "[grow,fill]", "[][grow,fill][]"));
    left.add(search);
    JScrollPane pageScroll =
        new JScrollPane(
            pages,
            JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
            JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    left.add(pageScroll);
    left.add(advanced);
    save.setName("settingsSave");
    discard.setName("settingsDiscard");
    save.addActionListener(e -> save());
    discard.addActionListener(e -> discard());
    JButton close = new JButton("Close");
    close.addActionListener(e -> close());
    status.setName("settingsStatus");
    status.setForeground(Tokens.MUTED_TEXT.color());
    JPanel foot = new JPanel(new MigLayout("insets 8 16 12 16", "[grow][][][]"));
    foot.add(status);
    foot.add(discard);
    foot.add(close);
    foot.add(save);
    getRootPane().setDefaultButton(save);
    JPanel content =
        new JPanel(
            new MigLayout(
                "insets 0, gap 0",
                "[" + Ui.px(250) + ":pref, shrink 0][grow,fill]",
                "[grow,fill][]"));
    content.add(left, "growy");
    content.add(right, "grow, wrap");
    content.add(foot, "span 2, growx");
    setContentPane(content);
    getRootPane()
        .getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
        .put(
            KeyStroke.getKeyStroke(
                KeyEvent.VK_S, java.awt.Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()),
            "save");
    getRootPane()
        .getActionMap()
        .put(
            "save",
            new AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(java.awt.event.ActionEvent e) {
                if (save.isEnabled()) {
                  save();
                }
              }
            });
    setSize(Ui.size(900, 640));
    Ui.rememberBounds(this, "settings", 760, 520);
    setLocationRelativeTo(owner);
    load(page);
  }

  /** Opens Settings at a page (null = General). */
  public static void open(Window owner, AppContext ctx, String page) {
    new SettingsWindow(owner, ctx, page).setVisible(true);
  }

  /** Command palette entries: one per page and one per setting (FIXES F-11, F-17). */
  public static void registerPaletteSource() {
    CommandPalette.SOURCES.add(
        f -> {
          List<CommandPalette.Command> out = new ArrayList<>();
          for (String p : SettingDefs.PAGES) {
            out.add(
                new CommandPalette.Command(
                    "settings.page." + p,
                    p,
                    "Settings › " + p,
                    "",
                    null,
                    () -> open(f, f.ctx(), p)));
          }
          for (Def d : SettingDefs.all()) {
            out.add(
                new CommandPalette.Command(
                    "settings." + d.key(),
                    d.label(),
                    "Settings › " + d.page(),
                    "",
                    null,
                    () -> open(f, f.ctx(), d.page())));
          }
          return out;
        });
  }

  // ---------------------------------------------------------------- loading

  private void load(String page) {
    Background.run(
        () -> {
          Map<String, JsonNode> m = new LinkedHashMap<>();
          ctx.db()
              .jdbi()
              .useHandle(
                  h ->
                      h.createQuery("SELECT setting_key, CAST(value AS CHAR) FROM settings")
                          .map((rs, c) -> new String[] {rs.getString(1), rs.getString(2)})
                          .list()
                          .forEach(
                              r -> {
                                try {
                                  m.put(r[0], JSON.readTree(r[1]));
                                } catch (Exception e) {
                                  // a broken value: shown as the default
                                }
                              }));
          List<Printer> ps;
          List<dev.homelabinv.core.domain.LabelTemplate> ts;
          try {
            ps = new PrintService(ctx.db()).printers();
            ts = new PrintService(ctx.db()).templates();
          } catch (RuntimeException e) {
            ps = List.of();
            ts = List.of();
          }
          return new Object[] {m, ps, ts};
        },
        r -> {
          @SuppressWarnings("unchecked")
          Map<String, JsonNode> m = (Map<String, JsonNode>) r[0];
          @SuppressWarnings("unchecked")
          List<Printer> ps = (List<Printer>) r[1];
          stored.putAll(m);
          printers.addAll(ps);
          @SuppressWarnings("unchecked")
          List<dev.homelabinv.core.domain.LabelTemplate> ts =
              (List<dev.homelabinv.core.domain.LabelTemplate>) r[2];
          templates.addAll(ts);
          for (String p : SettingDefs.PAGES) {
            right.add(new JScrollPane(buildPage(p)), p);
          }
          loading = false;
          changed();
          String start = page == null || !SettingDefs.PAGES.contains(page) ? "General" : page;
          right.revalidate();
          right.repaint();
          pages.setSelectedValue(start, true);
          cards.show(right, start);
        },
        e -> ErrorDialog.show(this, e));
  }

  private JPanel buildPage(String page) {
    JPanel p = new JPanel(new MigLayout("insets 16 24 16 24, wrap 2", "[right]16[grow,fill,360:]"));
    p.setName("page." + page);
    JLabel title = Ui.titleLabel(page);
    p.add(title, "span 2, left, gapbottom 12");
    boolean local = page.equals("Appearance") || page.equals("This computer");
    boolean adminPage = page.equals("Users and roles") || page.equals("Sign-in");
    if (!local && !admin) {
      p.add(
          new InlineMessage(
              InlineMessage.Kind.INFO,
              adminPage
                  ? "Only admins can see or change these settings."
                  : "Only admins can change these settings."),
          "span 2, growx, gapbottom 8");
    }
    for (Def d : SettingDefs.page(page)) {
      if (adminPage && !admin && d.type() == SettingDefs.Type.SECRET
          || d.type() == SettingDefs.Type.DIALOG) {
        continue; // DIALOG settings (notification channels, matrix) get their own controls
      }
      Field f = field(d);
      enable(f.control, admin);
      fields.put(d.key(), f);
      p.add(new JLabel(d.label()), "aligny top, gaptop 4");
      p.add(f.row, "gapbottom 8");
    }
    switch (page) {
      case "General" -> tagExample(p);
      case "Appearance" -> appearance(p);
      case "Scanning" -> scannerTest(p);
      case "Labels and printing" -> {
        p.add(new JLabel(""));
        p.add(links(goTo("Printers…", "Printers"), action("Label templates…", "tools.templates")));
      }
      case "Pending labels" -> pendingLabelsPage(p);
      case "Printers" -> printersPage(p);
      case "Notifications" -> notificationsPage(p);
      case "Data and backups" -> {
        p.add(new JLabel(""));
        p.add(
            links(
                action("Back up now…", "file.backup"), action("Deleted items…", "admin.deleted")));
      }
      case "Categories, fields, conditions, link types" -> {
        p.add(
            new JLabel(
                "Categories, custom fields, conditions and link types have their own window."),
            "span 2, left");
        p.add(new JLabel(""));
        p.add(links(action("Open Categories and Fields…", "tools.categories")));
      }
      case "Users and roles" -> {
        p.add(new JLabel("Who may sign in and what each person can do."), "span 2, left");
        p.add(new JLabel(""));
        p.add(links(action("Open Users and Roles…", "admin.users")));
      }
      case "Database" -> databasePage(p);
      case "This computer" -> thisComputer(p);
      default -> {
        // fields only
      }
    }
    return p;
  }

  /** Enables a control and everything inside it (spinner boxes, secret fields). */
  static void enable(Component c, boolean on) {
    c.setEnabled(on);
    if (c instanceof java.awt.Container k && !(c instanceof JComboBox<?>)) {
      for (Component x : k.getComponents()) {
        enable(x, on);
      }
    }
  }

  private JPanel links(JComponent... cs) {
    JPanel row = new JPanel(new MigLayout("insets 0, gap 8"));
    row.setOpaque(false);
    for (JComponent c : cs) {
      row.add(c);
    }
    return row;
  }

  /** A button that runs one of the main window's actions (disabled when it can't run). */
  private JButton action(String text, String id) {
    JButton b = new JButton(text);
    b.setName("settingsLink." + id);
    MainFrame mf = MainFrame.instance();
    if (mf == null || mf.actions().get(id) == null) {
      b.setEnabled(false);
      return b;
    }
    mf.actions().refreshNow();
    b.setEnabled(mf.actions().get(id).isEnabled());
    b.addActionListener(e -> mf.actions().run(id));
    return b;
  }

  /** A button that opens another page of this window. */
  private JButton goTo(String text, String page) {
    JButton b = new JButton(text);
    b.setName("settingsGoTo." + page);
    b.addActionListener(
        e -> {
          search.setText("");
          pages.setSelectedValue(page, true);
        });
    return b;
  }

  // ---------------------------------------------------------------- controls

  private Field field(Def d) {
    String initial = d.text(stored.getOrDefault(d.key(), d.defaultValue()));
    Field f =
        switch (d.type()) {
          case BOOL -> {
            JCheckBox c = new JCheckBox("On");
            c.setSelected(Boolean.parseBoolean(initial));
            c.addActionListener(e -> changed());
            yield new Field(
                d, c, () -> String.valueOf(c.isSelected()), v -> c.setSelected("true".equals(v)));
          }
          case INT -> {
            int min = d.min() == null ? 0 : d.min();
            int max = d.max() == null ? Integer.MAX_VALUE : d.max();
            int v0 = parseInt(initial, min);
            JSpinner sp =
                new JSpinner(new SpinnerNumberModel(Math.max(min, Math.min(max, v0)), min, max, 1));
            sp.addChangeListener(e -> changed());
            JPanel box = new JPanel(new MigLayout("insets 0, gap 6", "[90!][]"));
            box.setOpaque(false);
            box.add(sp);
            box.add(new JLabel(d.unit() == null ? "" : d.unit()));
            box.setName("setting." + d.key());
            sp.setName("spin." + d.key());
            yield new Field(
                d,
                box,
                () -> String.valueOf(sp.getValue()),
                v -> sp.setValue(Math.max(min, Math.min(max, parseInt(v, min)))));
          }
          case SECRET -> {
            JPasswordField pw = new JPasswordField(initial, 24);
            JPanel box = secretBox(pw);
            onEdit(pw);
            yield new Field(
                d, box, () -> new String(pw.getPassword()), v -> pw.setText(v == null ? "" : v));
          }
          case CHOICE -> {
            JComboBox<String> c = new JComboBox<>(d.codes().toArray(String[]::new));
            c.setRenderer(
                new DefaultListCellRenderer() {
                  private static final long serialVersionUID = 1L;

                  @Override
                  public Component getListCellRendererComponent(
                      JList<?> l, Object v, int i, boolean s, boolean fo) {
                    return super.getListCellRendererComponent(
                        l, v == null ? "" : d.choiceLabel(v.toString()), i, s, fo);
                  }
                });
            c.setSelectedItem(initial);
            c.addActionListener(e -> changed());
            yield new Field(
                d,
                c,
                () -> c.getSelectedItem() == null ? "" : c.getSelectedItem().toString(),
                c::setSelectedItem);
          }
          case TIMEZONE, CURRENCY -> {
            List<String> opts =
                d.type() == SettingDefs.Type.TIMEZONE
                    ? ZoneId.getAvailableZoneIds().stream()
                        .filter(z -> z.contains("/") && !z.startsWith("Etc/"))
                        .sorted()
                        .toList()
                    : Currency.getAvailableCurrencies().stream()
                        .map(Currency::getCurrencyCode)
                        .sorted()
                        .toList();
            JComboBox<String> c =
                new JComboBox<>(new DefaultComboBoxModel<>(opts.toArray(String[]::new)));
            c.setEditable(true);
            c.setSelectedItem(initial);
            c.addActionListener(e -> changed());
            if (c.getEditor().getEditorComponent() instanceof JTextField tf) {
              onEdit(tf);
            }
            yield new Field(
                d,
                c,
                () -> {
                  Object v =
                      c.getEditor().getEditorComponent() instanceof JTextField tf
                          ? tf.getText()
                          : c.getSelectedItem();
                  return v == null ? "" : v.toString();
                },
                c::setSelectedItem);
          }
          case PRINTER -> {
            JComboBox<Object> c = new JComboBox<>();
            c.addItem("(none)");
            printers.forEach(c::addItem);
            c.setRenderer(
                new DefaultListCellRenderer() {
                  private static final long serialVersionUID = 1L;

                  @Override
                  public Component getListCellRendererComponent(
                      JList<?> l, Object v, int i, boolean s, boolean fo) {
                    return super.getListCellRendererComponent(
                        l, v instanceof Printer pr ? pr.name() : v, i, s, fo);
                  }
                });
            Consumer<String> set =
                v -> {
                  // match by id among the combo's own items: a printer saved on this page
                  // (Detect…) comes back as a new record with a new version
                  c.setSelectedIndex(0);
                  for (int i = 0; i < c.getItemCount(); i++) {
                    if (c.getItemAt(i) instanceof Printer pr
                        && hex(pr).equalsIgnoreCase(v == null ? "" : v)) {
                      c.setSelectedIndex(i);
                    }
                  }
                };
            set.accept(initial);
            c.addActionListener(e -> changed());
            yield new Field(
                d, c, () -> c.getSelectedItem() instanceof Printer pr ? hex(pr) : "", set);
          }
          case DIALOG -> {
            JLabel l =
                new JLabel(
                    stored.get(d.key()) == null || stored.get(d.key()).isNull()
                        ? "Not set up"
                        : "Set up");
            l.setForeground(Tokens.MUTED_TEXT.color());
            String[] raw = {initial};
            yield new Field(d, l, () -> raw[0], v -> raw[0] = v);
          }
          default -> {
            JTextField t = new JTextField(initial, 24);
            if (d.type() == SettingDefs.Type.TIME || d.type() == SettingDefs.Type.TIME_RANGE) {
              t.setColumns(12);
              t.putClientProperty(
                  "JTextField.placeholderText",
                  d.type() == SettingDefs.Type.TIME ? "08:00" : "03:00-05:00");
            }
            onEdit(t);
            yield new Field(d, t, t::getText, t::setText);
          }
        };
    f.refresh();
    return f;
  }

  /** A password field with a Show toggle (secrets are masked until asked). */
  static JPanel secretBox(JPasswordField pw) {
    JToggleButton show = new JToggleButton("Show");
    if (pw.getName() != null) {
      show.setName("show." + pw.getName());
    }
    char echo = pw.getEchoChar();
    show.addActionListener(e -> pw.setEchoChar(show.isSelected() ? (char) 0 : echo));
    JPanel box = new JPanel(new MigLayout("insets 0, gap 6", "[grow,fill][]"));
    box.setOpaque(false);
    box.add(pw);
    box.add(show);
    return box;
  }

  private static String hex(Printer p) {
    return p.id().toString().replace("-", "");
  }

  private static int parseInt(String s, int def) {
    try {
      return Integer.parseInt(s.trim());
    } catch (RuntimeException e) {
      return def;
    }
  }

  private void onEdit(javax.swing.text.JTextComponent t) {
    t.getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                changed();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                changed();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                changed();
              }
            });
  }

  private static String shown(Def d, JsonNode v) {
    String t = d.text(v);
    if (d.type() == SettingDefs.Type.BOOL) {
      return "true".equals(t) ? "on" : "off";
    }
    if (d.type() == SettingDefs.Type.CHOICE) {
      return d.choiceLabel(t);
    }
    if (t.isEmpty()) {
      return "empty";
    }
    return t + (d.unit() == null ? "" : " " + d.unit());
  }

  // ---------------------------------------------------------------- page extras

  private final JLabel tagExample = new JLabel();

  private void tagExample(JPanel p) {
    tagExample.setName("tagExample");
    tagExample.setFont(Ui.mono());
    p.add(new JLabel("Next tag looks like"));
    p.add(tagExample);
  }

  private void updateTagExample() {
    Field pre = fields.get("tag.prefix");
    Field dig = fields.get("tag.digits");
    if (pre == null || dig == null) {
      return;
    }
    int n = parseInt(dig.text(), 6);
    String prefix = pre.text().isBlank() ? "HL" : pre.text().trim();
    tagExample.setText(
        prefix + "-" + String.format(Locale.ROOT, "%0" + Math.max(1, Math.min(10, n)) + "d", 124));
  }

  private void appearance(JPanel p) {
    String theme = ctx.cfg().get("ui.theme", "light");
    JToggleButton light = themeTile("Light", false);
    JToggleButton dark = themeTile("Dark", true);
    javax.swing.ButtonGroup g = new javax.swing.ButtonGroup();
    g.add(light);
    g.add(dark);
    (theme.equalsIgnoreCase("dark") ? dark : light).setSelected(true);
    light.addActionListener(e -> local("ui.theme", "light"));
    dark.addActionListener(e -> local("ui.theme", "dark"));
    p.add(new JLabel("Theme"), "aligny top");
    p.add(links(light, dark), "wrap");
    int size = ctx.cfg().getInt("ui.font_size", 13);
    JSlider slider = new JSlider(11, 20, Math.max(11, Math.min(20, size)));
    slider.setName("textSize");
    slider.setMajorTickSpacing(1);
    slider.setSnapToTicks(true);
    slider.setPaintTicks(true);
    JLabel sample = new JLabel("HL-000124 Dell R730 · 24 U rack");
    sample.setFont(sample.getFont().deriveFont((float) slider.getValue()));
    slider.addChangeListener(
        e -> {
          sample.setFont(sample.getFont().deriveFont((float) slider.getValue()));
          local("ui.font_size", String.valueOf(slider.getValue()));
        });
    p.add(new JLabel("Text size"), "aligny top");
    JPanel ts = new JPanel(new MigLayout("insets 0, wrap 1", "[grow,fill]"));
    ts.setOpaque(false);
    ts.add(slider);
    ts.add(sample);
    p.add(ts);
    JComboBox<String> scale = new JComboBox<>(new String[] {"1.0", "1.25", "1.5", "2.0"});
    scale.setName("uiScale");
    scale.setSelectedItem(ctx.cfg().get("ui.scale", "1.0"));
    scale.setRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            return super.getListCellRendererComponent(
                l,
                v == null ? "" : Math.round(Double.parseDouble(v.toString()) * 100) + " %",
                i,
                s,
                f);
          }
        });
    scale.addActionListener(e -> local("ui.scale", (String) scale.getSelectedItem()));
    p.add(new JLabel("UI scale"));
    p.add(scale, "growx 0");
    // RELEASE-PREP 4.2: ui.language, used from the next start
    JComboBox<String> lang = new JComboBox<>(new String[] {"system", "en", "pl"});
    lang.setName("uiLanguage");
    lang.setSelectedItem(ctx.cfg().language());
    lang.setRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean f) {
            String t =
                switch (String.valueOf(v)) {
                  case "en" -> "English";
                  case "pl" -> "Polski";
                  default -> "System (" + Locale.getDefault().getDisplayLanguage() + ")";
                };
            return super.getListCellRendererComponent(l, t, i, s, f);
          }
        });
    lang.addActionListener(e -> local("ui.language", (String) lang.getSelectedItem()));
    p.add(new JLabel("Language"));
    p.add(lang, "growx 0");
    JLabel note =
        new JLabel(
            "Changes apply to every open window when you save; the language after a restart.");
    note.setFont(Ui.secondary());
    note.setForeground(Tokens.MUTED_TEXT.color());
    p.add(new JLabel(""));
    p.add(note);
  }

  /** A theme preview tile: a tiny window drawn in that theme's colours. */
  private static JToggleButton themeTile(String name, boolean dark) {
    Color bg = dark ? new Color(0x2b2b2b) : new Color(0xf8fafc);
    Color bar = dark ? new Color(0x3c3f41) : new Color(0xd6d9df);
    Color text = dark ? new Color(0xe6e6e6) : new Color(0x111827);
    javax.swing.Icon icon =
        new javax.swing.Icon() {
          @Override
          public void paintIcon(Component c, java.awt.Graphics g, int x, int y) {
            java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
            g2.setRenderingHint(
                java.awt.RenderingHints.KEY_ANTIALIASING,
                java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(bg);
            g2.fillRoundRect(x, y, 120, 72, 10, 10);
            g2.setColor(bar);
            g2.fillRoundRect(x, y, 120, 14, 10, 10);
            g2.fillRect(x, y + 8, 120, 6);
            g2.fillRect(x + 6, y + 20, 28, 46);
            g2.setColor(new Color(0x2563eb));
            g2.fillRoundRect(x + 40, y + 22, 40, 8, 4, 4);
            g2.setColor(text);
            for (int i = 0; i < 3; i++) {
              g2.fillRect(x + 40, y + 38 + i * 9, 70 - i * 14, 3);
            }
            g2.dispose();
          }

          @Override
          public int getIconWidth() {
            return 120;
          }

          @Override
          public int getIconHeight() {
            return 72;
          }
        };
    JToggleButton b = new JToggleButton(name, icon);
    b.setName("theme" + name);
    b.setVerticalTextPosition(javax.swing.SwingConstants.BOTTOM);
    b.setHorizontalTextPosition(javax.swing.SwingConstants.CENTER);
    return b;
  }

  private void scannerTest(JPanel p) {
    JTextField test = new JTextField(24);
    test.setName("scannerTest");
    test.putClientProperty("JTextField.placeholderText", "Click here, then scan a label");
    JLabel result = new JLabel("Nothing scanned yet.");
    result.setName("scannerTestResult");
    List<Long> times = new ArrayList<>();
    test.addKeyListener(
        new java.awt.event.KeyAdapter() {
          @Override
          public void keyTyped(KeyEvent e) {
            if (e.getKeyChar() != '\n') {
              times.add(System.nanoTime());
            }
          }

          @Override
          public void keyPressed(KeyEvent e) {
            if (e.getKeyCode() != KeyEvent.VK_ENTER) {
              return;
            }
            String read = test.getText();
            result.setText(scanVerdict(read, times, fields));
            times.clear();
            test.setText("");
          }
        });
    p.add(new JLabel("Test your scanner"), "aligny top");
    JPanel box = new JPanel(new MigLayout("insets 0, wrap 1", "[grow,fill]"));
    box.setOpaque(false);
    box.add(test);
    box.add(result);
    p.add(box);
  }

  /** "Scan detected: HL-000124 (9 characters, 4 ms apart)" or why it looked like typing. */
  static String scanVerdict(String read, List<Long> times, Map<String, Field> fields) {
    if (read.isEmpty()) {
      return "Nothing was read. Is the scanner set to send Enter after each code?";
    }
    int burst =
        fields.get("scan.burst_ms") == null ? 35 : parseInt(fields.get("scan.burst_ms").text(), 35);
    int min =
        fields.get("scan.min_length") == null
            ? 6
            : parseInt(fields.get("scan.min_length").text(), 6);
    double avg = 0;
    if (times.size() > 1) {
      avg = (times.get(times.size() - 1) - times.get(0)) / 1e6 / (times.size() - 1);
    }
    String what = String.format(Locale.ROOT, "%d characters, %.0f ms apart", read.length(), avg);
    if (read.length() >= min && avg <= burst) {
      return "Scan detected: " + read + " (" + what + ")";
    }
    if (read.length() < min) {
      return "Looked like typing: shorter than " + min + " characters (" + what + ")";
    }
    return "Looked like typing: keys came slower than " + burst + " ms (" + what + ")";
  }

  // ---------------------------------------------------------------- printers page (issue #1)

  /** Printers whose connection was changed by Detect…, written on Save. */
  private final Map<java.util.UUID, Printer> pendingPrinters = new LinkedHashMap<>();

  private final JPanel printerRows =
      new JPanel(new MigLayout("insets 0, gap 8 4, wrap 1", "[grow,fill]"));

  /**
   * FIXES F-17 / issue #1: one row per printer with Test print and Detect… right here. Detect…
   * (B-01) puts the picked USB device into the row; it is written with Save like any setting.
   */
  private void printersPage(JPanel p) {
    printerRows.setOpaque(false);
    printerRows.setName("settingsPrinters");
    p.add(printerRows, "span 2, growx");
    JButton add = new JButton("Add printer…");
    add.setName("settingsAddPrinter");
    add.setEnabled(admin && ctx.can(Action.MANAGE_PRINTERS));
    add.addActionListener(
        e -> {
          if (PrinterDialog.edit(this, ctx, null)) {
            Background.run(
                () -> new PrintService(ctx.db()).printers(),
                ps -> {
                  printers.clear();
                  printers.addAll(ps);
                  rebuildPrinterRows();
                },
                ex -> ErrorDialog.show(this, ex));
          }
        });
    JLabel hint =
        new JLabel(
            "Detect… lists the USB label makers this computer can see and uses the one you pick.");
    hint.setFont(Ui.secondary());
    hint.setForeground(Tokens.MUTED_TEXT.color());
    p.add(add, "span 2, left, split 2");
    p.add(hint);
    rebuildPrinterRows();
  }

  private void rebuildPrinterRows() {
    printerRows.removeAll();
    if (printers.isEmpty()) {
      JLabel none = new JLabel("No printers yet · Add printer… sets one up.");
      none.setName("settingsPrintersEmpty");
      none.setForeground(Tokens.MUTED_TEXT.color());
      printerRows.add(none);
    }
    for (Printer saved : printers) {
      printerRows.add(printerRow(saved));
    }
    printerRows.revalidate();
    printerRows.repaint();
  }

  private JPanel printerRow(Printer saved) {
    Printer pr = pendingPrinters.getOrDefault(saved.id(), saved);
    String n = saved.name();
    JPanel row = new JPanel(new MigLayout("insets 8 10 8 10, gap 10 2, wrap 3", "[grow,fill][][]"));
    row.setName("printerRow." + n);
    row.setBorder(BorderFactory.createLineBorder(Tokens.BORDER.color()));
    JLabel name = new JLabel(n + (pr.isDefault() ? "  · Default" : ""));
    name.setFont(name.getFont().deriveFont(java.awt.Font.BOLD));
    JButton test = new JButton("Test print");
    test.setName("printerTest." + n);
    test.setEnabled(ctx.can(Action.PRINT_LABELS));
    JButton detect = new JButton("Detect…");
    detect.setName("printerDetect." + n);
    detect.setToolTipText("List the USB label makers this computer can see (FIXES B-01)");
    detect.setEnabled(admin && ctx.can(Action.MANAGE_PRINTERS));
    JLabel what =
        new JLabel(
            dev.homelabinv.core.i18n.Labels.of("printer_driver", pr.driver())
                + " · "
                + (pr.viaAgent() ? "via " + pr.agentName() : "This computer"));
    what.setForeground(Tokens.MUTED_TEXT.color());
    JLabel conn =
        new JLabel(
            pr.connection() + (pendingPrinters.containsKey(saved.id()) ? "  (not saved)" : ""));
    conn.setName("printerConnection." + n);
    conn.setFont(Ui.mono());
    JLabel result = new JLabel(" ");
    result.setName("printerResult." + n);
    result.setFont(Ui.secondary());
    test.addActionListener(
        e -> {
          test.setEnabled(false);
          result.setForeground(Tokens.MUTED_TEXT.color());
          result.setText("Printing a test label…");
          Background.run(
              () -> new PrintService(ctx.db()).test(ctx.actor(), saved),
              o -> {
                test.setEnabled(true);
                result.setText(printOutcome(saved, o));
              },
              ex -> {
                test.setEnabled(true);
                result.setForeground(Tokens.DANGER.color());
                result.setText("Test print failed: " + ex.getMessage());
              });
        });
    detect.addActionListener(
        e ->
            UsbDevices.show(
                this,
                c -> {
                  // same as PrinterDialog's Detect…: a USB DYMO, printed by whoever prints
                  Printer np =
                      new Printer(
                          saved.id(),
                          saved.name(),
                          "dymo_lm",
                          c,
                          saved.model(),
                          saved.media(),
                          saved.dpi(),
                          "",
                          saved.isDefault(),
                          saved.settings(),
                          saved.version());
                  if (np.connection().equals(saved.connection())
                      && np.driver().equals(saved.driver())
                      && !saved.viaAgent()) {
                    pendingPrinters.remove(saved.id());
                  } else {
                    pendingPrinters.put(saved.id(), np);
                  }
                  rebuildPrinterRows();
                  changed();
                }));
    row.add(name);
    row.add(test, "spany 2, aligny center");
    row.add(detect, "spany 2, aligny center");
    row.add(what);
    row.add(conn, "span 3");
    row.add(result, "span 3, hidemode 3");
    return row;
  }

  /** "Sent to DYMO." / "PDF saved: …" / "Queued for agent …". */
  static String printOutcome(Printer p, PrintService.Outcome o) {
    return switch (o.mode()) {
      case "sent" -> "Test label sent to " + p.name() + ".";
      case "pdf" -> "Test label saved as PDF: " + o.pdf();
      default ->
          "Test label queued for agent "
              + p.agentName()
              + "."
              + (o.warning() == null ? "" : " " + o.warning());
    };
  }

  // ---------------------------------------------------------------- notifications page (issue #1)

  /** One input of a channel card: a JSON key of {@code notify.<channel>}. */
  private record ChannelInput(String key, String label, String kind, String placeholder) {}

  /** The inputs of each channel, in the shapes {@link Channels} reads. */
  static final Map<String, List<ChannelInput>> CHANNEL_INPUTS =
      Map.of(
          "ntfy",
          List.of(
              new ChannelInput("url", "Server", "text", "http://ntfy.example:8080"),
              new ChannelInput("topic", "Topic", "text", "homelab"),
              new ChannelInput("token", "Access token", "secret", "optional")),
          "email",
          List.of(
              new ChannelInput("host", "SMTP server", "text", "smtp.example.com"),
              new ChannelInput("port", "Port", "port", ""),
              new ChannelInput("security", "Security", "security", ""),
              new ChannelInput("user", "User name", "text", "optional"),
              new ChannelInput("password", "Password", "secret", ""),
              new ChannelInput("from", "From", "text", "homelab@example.com"),
              new ChannelInput("to", "To", "text", "me@example.com, you@example.com")),
          "discord",
          List.of(
              new ChannelInput(
                  "webhook", "Webhook URL", "secret", "https://discord.com/api/webhooks/…")));

  static final Map<String, String> CHANNEL_NAMES =
      Map.of("ntfy", "ntfy", "email", "Email", "discord", "Discord");

  private static final int SMTP_PORT = 587;

  /**
   * FIXES F-17 / issue #1: each channel as a card (on/off, its fields, Send test), then the event ×
   * channel matrix as a checkbox grid. All of them are ordinary fields of the window, so Save,
   * Discard and the unsaved-changes count work as on every other page.
   */
  private void notificationsPage(JPanel p) {
    for (String c : Channels.ALL) {
      Def d = SettingDefs.of("notify." + c).orElseThrow();
      Field f = channelCard(d, c);
      enable(f.control, admin);
      fields.put(d.key(), f);
      p.add(f.row, "span 2, growx, gapbottom 12");
    }
    Def md = SettingDefs.of("notify.matrix").orElseThrow();
    Field mf = matrix(md);
    enable(mf.control, admin);
    fields.put(md.key(), mf);
    p.add(Ui.titleLabel("Which events go where"), "span 2, left, gaptop 8");
    p.add(mf.row, "span 2, growx");
  }

  // ---------------------------------------------------------------- Pending labels (9.2)

  /**
   * PENDING-LABELS.md 9.2: the printer for blank labels (a printer, the PDF sheet or none) and the
   * blank-label template each printer starts with. Both are JSON settings with their own controls.
   */
  private void pendingLabelsPage(JPanel p) {
    Def pd = SettingDefs.of("labels.blank_printer").orElseThrow();
    JComboBox<Object[]> printer = new JComboBox<>();
    printer.addItem(new Object[] {"", "The first Zebra"});
    for (Printer pr : printers) {
      printer.addItem(new Object[] {pr.id().toString(), pr.name()});
    }
    printer.addItem(new Object[] {"pdf", "PDF sheet"});
    printer.addItem(new Object[] {"none", "None (mark as printed)"});
    printer.setRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean fo) {
            return super.getListCellRendererComponent(
                l, v instanceof Object[] a ? a[1] : v, i, s, fo);
          }
        });
    printer.setToolTipText(dev.homelabinv.desktop.ui.FieldHelp.setting(pd));
    Consumer<String> setPrinter =
        v -> {
          JsonNode n = parse(v);
          String want = n == null || !n.isTextual() ? "" : n.asText().replace("-", "");
          printer.setSelectedIndex(0);
          for (int i = 0; i < printer.getItemCount(); i++) {
            if (String.valueOf(printer.getItemAt(i)[0]).replace("-", "").equalsIgnoreCase(want)) {
              printer.setSelectedIndex(i);
            }
          }
        };
    setPrinter.accept(pd.text(stored.getOrDefault(pd.key(), pd.defaultValue())));
    printer.addActionListener(e -> changed());
    Field pf =
        new Field(
            pd,
            printer,
            () -> {
              Object[] v = (Object[]) printer.getSelectedItem();
              String k = v == null ? "" : String.valueOf(v[0]);
              return k.isEmpty() ? "" : JSON.getNodeFactory().textNode(k).toString();
            },
            setPrinter);
    enable(pf.control, admin);
    fields.put(pd.key(), pf);
    p.add(new JLabel(pd.label()), "aligny top, gaptop 4");
    p.add(pf.row, "gapbottom 8");

    Def td = SettingDefs.of("labels.blank_templates").orElseThrow();
    JPanel grid = new JPanel(new MigLayout("insets 0, wrap 2, gap 8 4", "[][grow,fill]"));
    grid.setOpaque(false);
    Map<String, JComboBox<Object>> combos = new LinkedHashMap<>();
    List<Printer> withPdf = new ArrayList<>(printers);
    if (printers.stream().noneMatch(x -> "sheet".equals(x.family()))) {
      withPdf.add(dev.homelabinv.desktop.labels.BatchPrinter.PDF_SHEET);
    }
    for (Printer pr : withPdf) {
      String key = dev.homelabinv.desktop.labels.PendingSettings.key(pr);
      JComboBox<Object> c = new JComboBox<>();
      c.setName("blankTemplate." + pr.name());
      c.addItem("(the printer's blank tag)");
      dev.homelabinv.desktop.labels.PendingSettings.blankTemplates(templates, pr)
          .forEach(c::addItem);
      c.setRenderer(
          new DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;

            @Override
            public Component getListCellRendererComponent(
                JList<?> l, Object v, int i, boolean s, boolean fo) {
              return super.getListCellRendererComponent(
                  l,
                  v instanceof dev.homelabinv.core.domain.LabelTemplate t ? t.name() : v,
                  i,
                  s,
                  fo);
            }
          });
      c.addActionListener(e -> changed());
      combos.put(key, c);
      grid.add(new JLabel(pr.name()));
      grid.add(c);
    }
    Consumer<String> setTemplates =
        v -> {
          JsonNode n = parse(v);
          combos.forEach(
              (k, c) -> {
                c.setSelectedIndex(0);
                JsonNode id = n == null ? null : n.get(k);
                for (int i = 1; i < c.getItemCount(); i++) {
                  if (id != null
                      && c.getItemAt(i) instanceof dev.homelabinv.core.domain.LabelTemplate t
                      && t.id().toString().equals(id.asText())) {
                    c.setSelectedIndex(i);
                  }
                }
              });
        };
    setTemplates.accept(td.text(stored.getOrDefault(td.key(), td.defaultValue())));
    Field tf =
        new Field(
            td,
            grid,
            () -> {
              com.fasterxml.jackson.databind.node.ObjectNode o = JSON.createObjectNode();
              combos.forEach(
                  (k, c) -> {
                    if (c.getSelectedItem() instanceof dev.homelabinv.core.domain.LabelTemplate t) {
                      o.put(k, t.id().toString());
                    }
                  });
              return o.isEmpty() ? "" : o.toString();
            },
            setTemplates);
    enable(tf.control, admin);
    fields.put(td.key(), tf);
    p.add(new JLabel(td.label()), "aligny top, gaptop 4");
    p.add(tf.row, "gapbottom 8");
    p.add(new JLabel(""));
    p.add(links(action("Open Pending Labels", "view.pendingLabels")));
  }

  private static boolean nullish(JsonNode n) {
    return n == null || n.isNull() || n.isMissingNode();
  }

  private static JsonNode parse(String text) {
    try {
      return text == null || text.isBlank() ? null : JSON.readTree(text);
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      return null;
    }
  }

  private Field channelCard(Def d, String channel) {
    String name = CHANNEL_NAMES.get(channel);
    JPanel card =
        new JPanel(new MigLayout("insets 12 14 12 14, gap 10 6, wrap 2", "[right][grow,fill]"));
    card.setBorder(BorderFactory.createLineBorder(Tokens.BORDER.color()));
    JCheckBox on = new JCheckBox("On");
    on.setName("notifyOn." + channel);
    JLabel title = new JLabel(name);
    title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD, title.getFont().getSize2D() + 1));
    card.add(title, "span 2, split 2, left");
    card.add(on, "gapleft push");
    // the stored object the card edits: keys the card doesn't know survive a save
    JsonNode[] base = {null};
    Map<String, javax.swing.text.JTextComponent> texts = new LinkedHashMap<>();
    JSpinner port = new JSpinner(new SpinnerNumberModel(SMTP_PORT, 1, 65535, 1));
    port.setEditor(new JSpinner.NumberEditor(port, "#"));
    JComboBox<String> security = new JComboBox<>(new String[] {"starttls", "ssl", "none"});
    security.setRenderer(
        new DefaultListCellRenderer() {
          private static final long serialVersionUID = 1L;

          @Override
          public Component getListCellRendererComponent(
              JList<?> l, Object v, int i, boolean s, boolean fo) {
            String t =
                switch (String.valueOf(v)) {
                  case "ssl" -> "SSL/TLS";
                  case "none" -> "None";
                  default -> "STARTTLS";
                };
            return super.getListCellRendererComponent(l, t, i, s, fo);
          }
        });
    boolean[] quiet = {false};
    boolean[] touched = {false};
    Runnable edited =
        () -> {
          // filling in a channel that isn't set up yet switches it on (unless you switched it)
          if (!quiet[0] && !touched[0] && nullish(base[0]) && !on.isSelected()) {
            on.setSelected(true);
          }
          changed();
        };
    for (ChannelInput in : CHANNEL_INPUTS.get(channel)) {
      card.add(new JLabel(in.label()));
      String id = "notify." + channel + "." + in.key();
      switch (in.kind()) {
        case "port" -> {
          port.setName(id);
          port.addChangeListener(e -> edited.run());
          card.add(port, "growx 0, w 90!");
        }
        case "security" -> {
          security.setName(id);
          security.addActionListener(e -> edited.run());
          card.add(security, "growx 0");
        }
        default -> {
          javax.swing.text.JTextComponent t =
              in.kind().equals("secret") ? new JPasswordField(24) : new JTextField(24);
          t.setName(id);
          t.putClientProperty("JTextField.placeholderText", in.placeholder());
          t.getDocument()
              .addDocumentListener(
                  new DocumentListener() {
                    @Override
                    public void insertUpdate(DocumentEvent e) {
                      edited.run();
                    }

                    @Override
                    public void removeUpdate(DocumentEvent e) {
                      edited.run();
                    }

                    @Override
                    public void changedUpdate(DocumentEvent e) {
                      edited.run();
                    }
                  });
          texts.put(in.key(), t);
          card.add(t instanceof JPasswordField pw ? secretBox(pw) : t);
        }
      }
    }
    on.addActionListener(
        e -> {
          touched[0] = true;
          changed();
        });
    java.util.function.Supplier<String> get =
        () -> {
          com.fasterxml.jackson.databind.node.ObjectNode o =
              base[0] != null && base[0].isObject()
                  ? ((com.fasterxml.jackson.databind.node.ObjectNode) base[0]).deepCopy()
                  : JSON.createObjectNode();
          boolean any = false;
          for (var e : texts.entrySet()) {
            String v = e.getValue().getText().trim();
            if (v.isEmpty()) {
              o.remove(e.getKey());
            } else {
              o.put(e.getKey(), v);
              any = true;
            }
          }
          if (channel.equals("email")) {
            int pv = (Integer) port.getValue();
            if (o.has("port") || pv != SMTP_PORT) {
              o.put("port", pv);
            }
            String sv = String.valueOf(security.getSelectedItem());
            if (o.has("security") || !sv.equals("starttls")) {
              o.put("security", sv);
            }
          }
          if (!any) {
            return ""; // nothing filled in: the channel isn't set up
          }
          if (!on.isSelected()) {
            o.put("enabled", false);
          } else if (o.has("enabled")) {
            o.put("enabled", true);
          }
          return o.toString();
        };
    Consumer<String> set =
        v -> {
          JsonNode n = parse(v);
          base[0] = n;
          quiet[0] = true;
          for (var e : texts.entrySet()) {
            JsonNode x = n == null ? null : n.get(e.getKey());
            e.getValue().setText(nullish(x) ? "" : x.asText());
          }
          JsonNode pn = n == null ? null : n.get("port");
          port.setValue(
              nullish(pn) ? SMTP_PORT : Math.max(1, Math.min(65535, pn.asInt(SMTP_PORT))));
          JsonNode sn = n == null ? null : n.get("security");
          security.setSelectedItem(nullish(sn) ? "starttls" : sn.asText("starttls"));
          on.setSelected(Channels.isOn(n));
          touched[0] = false;
          quiet[0] = false;
        };
    JButton test = new JButton("Send test");
    test.setName("notifyTest." + channel);
    JLabel result = new JLabel(" ");
    result.setName("notifyResult." + channel);
    result.setFont(Ui.secondary());
    test.addActionListener(
        e -> {
          JsonNode cfg = parse(get.get());
          result.setForeground(Tokens.MUTED_TEXT.color());
          if (cfg == null) {
            result.setForeground(Tokens.DANGER.color());
            result.setText("Fill in the fields first.");
            return;
          }
          test.setEnabled(false);
          result.setText("Sending…");
          Background.run(
              () -> {
                Channels.send(
                    channel,
                    cfg,
                    new Channels.Message(
                        "test", "HomelabInv test", "Test message from " + ctx.actor().username()));
                return true;
              },
              ok -> {
                test.setEnabled(admin);
                result.setText("Sent via " + name + ". Check that it arrived.");
              },
              ex -> {
                test.setEnabled(admin);
                result.setForeground(Tokens.DANGER.color());
                result.setText("Not sent: " + ex.getMessage());
              });
        });
    card.add(new JLabel(""));
    card.add(test, "split 2, growx 0");
    card.add(result);
    set.accept(d.text(stored.getOrDefault(d.key(), d.defaultValue())));
    Field f = new Field(d, card, get, set);
    f.refresh();
    return f;
  }

  /** notify.matrix as a grid: one row per event, one column per channel (missing = on). */
  private Field matrix(Def d) {
    JPanel grid =
        new JPanel(
            new MigLayout(
                "insets 8 0 0 0, gap 24 2, wrap " + (Channels.ALL.size() + 1),
                "[left]" + "[center]".repeat(Channels.ALL.size())));
    grid.setOpaque(false);
    JLabel head = new JLabel("Event");
    head.setFont(head.getFont().deriveFont(java.awt.Font.BOLD));
    grid.add(head);
    for (String c : Channels.ALL) {
      JLabel l = new JLabel(CHANNEL_NAMES.get(c));
      l.setFont(l.getFont().deriveFont(java.awt.Font.BOLD));
      grid.add(l);
    }
    Map<String, JCheckBox> boxes = new LinkedHashMap<>();
    for (String k : Channels.KINDS) {
      grid.add(new JLabel(dev.homelabinv.core.i18n.Labels.of("notification_kind", k)));
      for (String c : Channels.ALL) {
        JCheckBox b = new JCheckBox();
        b.setName("matrix." + k + "." + c);
        b.getAccessibleContext()
            .setAccessibleName(
                dev.homelabinv.core.i18n.Labels.of("notification_kind", k)
                    + " by "
                    + CHANNEL_NAMES.get(c));
        b.addActionListener(e -> changed());
        boxes.put(k + "|" + c, b);
        grid.add(b);
      }
    }
    JsonNode[] base = {null};
    java.util.function.Supplier<String> get =
        () -> {
          com.fasterxml.jackson.databind.node.ObjectNode o =
              base[0] != null && base[0].isObject()
                  ? ((com.fasterxml.jackson.databind.node.ObjectNode) base[0]).deepCopy()
                  : JSON.createObjectNode();
          for (String k : Channels.KINDS) {
            for (String c : Channels.ALL) {
              boolean box = boxes.get(k + "|" + c).isSelected();
              if (box != Channels.matrixOn(base[0], k, c)) {
                com.fasterxml.jackson.databind.node.ObjectNode row =
                    o.get(k) instanceof com.fasterxml.jackson.databind.node.ObjectNode r
                        ? r
                        : o.putObject(k);
                row.put(c, box);
              }
            }
          }
          return o.isEmpty() && nullish(base[0]) ? "" : o.toString();
        };
    Consumer<String> set =
        v -> {
          base[0] = parse(v);
          for (String k : Channels.KINDS) {
            for (String c : Channels.ALL) {
              boxes.get(k + "|" + c).setSelected(Channels.matrixOn(base[0], k, c));
            }
          }
        };
    set.accept(d.text(stored.getOrDefault(d.key(), d.defaultValue())));
    Field f = new Field(d, grid, get, set);
    f.refresh();
    return f;
  }

  private void databasePage(JPanel p) {
    JLabel[] v = new JLabel[5];
    String[] names = {"Server", "Database", "MySQL version", "Schema version", "Latency"};
    for (int i = 0; i < v.length; i++) {
      v[i] = new JLabel("…");
      v[i].setName("db." + i);
      p.add(new JLabel(names[i]));
      p.add(v[i]);
    }
    p.add(new JLabel(""));
    p.add(links(action("Migrate…", "admin.migrate"), action("Database status…", "admin.dbStatus")));
    Background.run(
        () -> new dev.homelabinv.core.db.DbStatusService(ctx.db()).status(),
        st -> {
          v[0].setText(st.host() + ":" + st.port());
          v[1].setText(st.database());
          v[2].setText(st.mysqlVersion());
          v[3].setText(
              st.schema().current()
                  + (st.schema().current() == st.schema().expected()
                      ? " (up to date)"
                      : " (this app expects " + st.schema().expected() + ")"));
          v[4].setText(String.format(Locale.ROOT, "%.1f ms", st.latencyMs()));
        },
        e -> v[0].setText("Can't read the status: " + e.getMessage()));
  }

  private void thisComputer(JPanel p) {
    java.nio.file.Path cfg = ctx.cfg().path();
    JLabel file = new JLabel(cfg == null ? "(none)" : cfg.toString());
    file.setFont(Ui.mono());
    p.add(new JLabel("Settings file"));
    p.add(file);
    JButton reveal =
        new JButton(
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac")
                ? "Show in Finder"
                : "Show in folder");
    reveal.setEnabled(cfg != null && java.awt.Desktop.isDesktopSupported());
    reveal.addActionListener(
        e -> {
          try {
            java.awt.Desktop.getDesktop().open(cfg.toAbsolutePath().getParent().toFile());
          } catch (Exception ex) {
            status.setText("Can't open the folder: " + ex.getMessage());
          }
        });
    // RELEASE-PREP 4.3: database connection, logins and updates of this computer
    JButton setup = new JButton("Run setup again…");
    setup.setName("runSetup");
    setup.setEnabled(cfg != null);
    setup.addActionListener(
        e -> {
          if (dev.homelabinv.desktop.setup.SetupWizard.show(this, cfg)) {
            dev.homelabinv.desktop.setup.Restart.offer(
                this, "The new connection and login settings are used after a restart.");
          }
        });
    p.add(new JLabel(""));
    p.add(links(reveal, setup));
    // the location new items start in on this computer
    dev.homelabinv.desktop.components.Picker<dev.homelabinv.core.domain.Location> defLoc =
        dev.homelabinv.desktop.components.Pickers.location(ctx, "defaultLocation");
    defLoc.setToolTipText(null);
    java.util.UUID defId = dev.homelabinv.desktop.ui.DefaultLocation.id(ctx.cfg());
    if (defId != null) {
      dev.homelabinv.desktop.util.Background.run(
          () ->
              new dev.homelabinv.core.service.LocationService(ctx.db())
                  .tree().stream()
                      .map(n -> n.location())
                      .filter(l -> l.id().equals(defId))
                      .findFirst()
                      .orElse(null),
          l -> {
            if (l != null) {
              loading = true;
              defLoc.setValue(l);
              loading = false;
            }
          },
          e -> {});
    }
    defLoc.onChange(
        l -> {
          if (!loading) {
            local(
                dev.homelabinv.desktop.ui.DefaultLocation.KEY, l == null ? "" : l.id().toString());
          }
        });
    p.add(new JLabel("Default location for new items"));
    p.add(defLoc);
    JLabel defHelp =
        new JLabel("New items start here on this computer. Empty = pick one each time.");
    defHelp.setFont(Ui.secondary());
    defHelp.setForeground(Tokens.MUTED_TEXT.color());
    p.add(new JLabel(""));
    p.add(defHelp);
    JLabel agent = new JLabel(ctx.cfg().get("agent.name", "This computer runs no print agent"));
    p.add(new JLabel("Print agent"));
    p.add(agent);
    JLabel note =
        new JLabel(
            "Theme, text size and UI scale are on the Appearance page; they apply only here.");
    note.setFont(Ui.secondary());
    note.setForeground(Tokens.MUTED_TEXT.color());
    p.add(new JLabel(""));
    p.add(note);
  }

  // ---------------------------------------------------------------- search

  private void showPages(List<Def> results) {
    pageModel.clear();
    if (results == null) {
      SettingDefs.PAGES.forEach(pageModel::addElement);
      return;
    }
    for (Def d : results) {
      pageModel.addElement(SEARCH_PREFIX + d.page() + " › " + d.label());
    }
    for (String p : SettingDefs.PAGES) {
      if (p.toLowerCase(Locale.ROOT).contains(search.getText().trim().toLowerCase(Locale.ROOT))) {
        pageModel.addElement(p);
      }
    }
  }

  private void filter() {
    String q = search.getText();
    showPages(q.isBlank() ? null : SettingDefs.search(q));
    if (!pageModel.isEmpty() && !q.isBlank()) {
      pages.setSelectedIndex(0);
    }
  }

  /** Shown entries of the page list (the GUI test reads them). */
  List<String> entries() {
    List<String> out = new ArrayList<>();
    for (int i = 0; i < pageModel.size(); i++) {
      out.add(pageModel.get(i));
    }
    return out;
  }

  private void open(String entry) {
    if (loading) {
      return;
    }
    if (entry.startsWith(SEARCH_PREFIX)) {
      String rest = entry.substring(SEARCH_PREFIX.length());
      String page = rest.substring(0, rest.indexOf(" › "));
      String label = rest.substring(rest.indexOf(" › ") + 3);
      cards.show(right, page);
      for (Field f : fields.values()) {
        if (f.def.page().equals(page) && f.def.label().equals(label)) {
          f.row.scrollRectToVisible(f.row.getBounds());
          javax.swing.SwingUtilities.invokeLater(
              () -> {
                Component focus = f.control;
                if (f.control instanceof JPanel box && box.getComponentCount() > 0) {
                  focus = box.getComponent(0);
                }
                focus.requestFocusInWindow();
              });
        }
      }
    } else {
      cards.show(right, entry);
    }
  }

  // ---------------------------------------------------------------- save

  private void local(String key, String value) {
    if (value.equals(ctx.cfg().get(key, null))) {
      localChanges.remove(key);
    } else {
      localChanges.put(key, value);
    }
    changed();
  }

  private List<Field> dirtyFields() {
    return fields.values().stream().filter(Field::dirty).toList();
  }

  private void changed() {
    if (loading) {
      return;
    }
    fields.values().forEach(Field::refresh);
    updateTagExample();
    List<Field> dirty = dirtyFields();
    boolean any = !dirty.isEmpty() || !localChanges.isEmpty() || !pendingPrinters.isEmpty();
    boolean errors = dirty.stream().anyMatch(f -> f.error() != null);
    save.setEnabled(any && !errors);
    discard.setEnabled(any);
    int n = dirty.size() + localChanges.size() + pendingPrinters.size();
    status.setText(
        errors
            ? "Fix the marked fields to save."
            : any ? n + (n == 1 ? " change not saved" : " changes not saved") : " ");
  }

  private void save() {
    List<Field> dirty = dirtyFields();
    if (dirty.stream().anyMatch(f -> f.error() != null)) {
      return;
    }
    Map<String, JsonNode> writes = new LinkedHashMap<>();
    for (Field f : dirty) {
      writes.put(f.def.key(), f.def.json(f.text()));
    }
    Map<String, String> locals = new LinkedHashMap<>(localChanges);
    List<Printer> printerWrites = new ArrayList<>(pendingPrinters.values());
    save.setEnabled(false);
    status.setText("Saving…");
    Background.run(
        () -> {
          if (!writes.isEmpty()) {
            ctx.db()
                .tx(
                    h -> {
                      writes.forEach((k, v) -> SettingsService.put(h, ctx.actor(), k, v));
                      return null;
                    });
          }
          if (!locals.isEmpty() && ctx.cfg().fileExists()) {
            ctx.cfg().save(locals);
          }
          PrintService ps = new PrintService(ctx.db());
          List<Printer> savedPrinters = new ArrayList<>();
          for (Printer pr : printerWrites) {
            savedPrinters.add(ps.savePrinter(ctx.actor(), pr));
          }
          return savedPrinters;
        },
        savedPrinters -> {
          stored.putAll(writes);
          localChanges.clear();
          for (Printer sp : savedPrinters) {
            pendingPrinters.remove(sp.id());
            printers.replaceAll(pr -> pr.id().equals(sp.id()) ? sp : pr);
          }
          if (!savedPrinters.isEmpty()) {
            rebuildPrinterRows();
          }
          changed();
          status.setText("Saved.");
          if (locals.containsKey("ui.language")) {
            dev.homelabinv.desktop.setup.Restart.offer(
                this, "The language changes after HomelabInv restarts.");
          }
          MainFrame mf = MainFrame.instance();
          if (mf != null) {
            if (locals.containsKey("ui.font_size")) {
              mf.setFontSize(Integer.parseInt(locals.get("ui.font_size"))); // also theme, scale
            } else if (locals.containsKey("ui.theme") || locals.containsKey("ui.scale")) {
              mf.applyAppearance();
            }
            if (!writes.isEmpty()) {
              mf.sharedSettingsChanged(writes.keySet());
            }
          }
        },
        e -> {
          changed();
          ErrorDialog.show(this, e);
        });
  }

  private void discard() {
    loading = true;
    for (Field f : fields.values()) {
      f.set.accept(f.def.text(stored.getOrDefault(f.def.key(), f.def.defaultValue())));
    }
    localChanges.clear();
    if (!pendingPrinters.isEmpty()) {
      pendingPrinters.clear();
      rebuildPrinterRows();
    }
    loading = false;
    changed();
  }

  /** True when there is nothing unsaved, or the user chose Save or Discard. */
  private boolean confirmLeave() {
    if (!save.isEnabled() && !discard.isEnabled()) {
      return true;
    }
    Object[] opts = {"Save", "Discard changes", "Cancel"};
    int r =
        JOptionPane.showOptionDialog(
            this,
            "Save your changes to Settings?",
            "Unsaved changes",
            JOptionPane.YES_NO_CANCEL_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            opts,
            opts[0]);
    if (r == 0) {
      if (!save.isEnabled()) {
        return false;
      }
      save();
      return true;
    }
    if (r == 1) {
      discard();
      return true;
    }
    return false;
  }

  private void close() {
    if (confirmLeave()) {
      dispose();
    }
  }
}
