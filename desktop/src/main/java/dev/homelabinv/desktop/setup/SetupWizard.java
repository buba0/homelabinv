package dev.homelabinv.desktop.setup;

import dev.homelabinv.core.auth.AuthConfig;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.db.Schema;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.service.UserService;
import dev.homelabinv.core.setup.SetupMessages;
import dev.homelabinv.core.setup.SetupService;
import dev.homelabinv.core.update.Upstream;
import dev.homelabinv.desktop.ui.Tokens;
import dev.homelabinv.desktop.util.Background;
import java.awt.CardLayout;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JRadioButton;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.JTextComponent;
import net.miginfocom.swing.MigLayout;

/**
 * The setup wizard (RELEASE-PREP 4.3) on first start with no {@code config.toml}, and from Settings
 * → This computer → Run setup again: Language · Database · Logins · Labels · Updates · Summary.
 * Finish writes {@code config.toml} and puts the passwords in the OS keychain. No value for any
 * particular install is in here: fields start empty or from the user's own existing files.
 */
public final class SetupWizard extends JDialog {
  static final String[] LANGS = {"system", "en", "pl"};
  static final String[] TLS = {"preferred", "required", "verify", "disabled"};

  private final Path configPath;
  private final UnaryOperator<AppConfig> prepare;
  private final CardLayout cards = new CardLayout();
  private final JPanel body = new JPanel(cards);
  private final JLabel stepLabel = new JLabel(" ");
  private final JButton back = new JButton();
  private final JButton next = new JButton();
  private final JButton cancel = new JButton();
  private SetupMessages m = SetupMessages.forLanguage("system");
  private int page;
  private boolean saved;

  // language
  private final JComboBox<String> language = new JComboBox<>(LANGS);

  // database
  private final JTextField host = field("setup.db.host", 22);
  private final JTextField port = field("setup.db.port", 6);
  private final JTextField dbName = field("setup.db.name", 22);
  private final JTextField dbUser = field("setup.db.user", 22);
  private final JPasswordField dbPassword = password("setup.db.password");
  private final JComboBox<String> tls = new JComboBox<>(TLS);
  private final JTextField migrateUser = field("setup.db.migrate_user", 22);
  private final JPasswordField migratePassword = password("setup.db.migrate_password");
  private final JLabel dbStatus = status("setup.db.status");
  private final JButton testDb = button("setup.db.test");
  private final JButton schemaAction = button("setup.db.schema");
  private SetupService.Probe probe;
  private boolean createdHere;

  // logins
  private final JRadioButton builtin = new JRadioButton();
  private final JRadioButton external = new JRadioButton();
  private final JTextField adminUser = field("setup.admin.user", 18);
  private final JPasswordField adminPassword = password("setup.admin.password");
  private final JPasswordField adminRepeat = password("setup.admin.repeat");
  private final JTextField extDb = field("setup.ext.db", 18);
  private final JTextField extTable = field("setup.ext.table", 18);
  private final JTextField extColUser = field("setup.ext.col_username", 18);
  private final JTextField extColHash = field("setup.ext.col_hash", 18);
  private final JTextField extColId = field("setup.ext.col_id", 18);
  private final JTextField extColActive = field("setup.ext.col_active", 18);
  private final JTextField extTestUser = field("setup.ext.test_user", 18);
  private final JPasswordField extTestPassword = password("setup.ext.test_password");
  private final JButton testLogin = button("setup.ext.test");
  private final JLabel loginStatus = status("setup.logins.status");
  private String testedLogin; // the external username whose Test login worked
  private String testedPassword;

  // labels, updates
  private final JTextField prefix = field("setup.labels.prefix", 8);
  private final JCheckBox updates = new JCheckBox();
  private final JTextField repo = field("setup.updates.repo", 24);
  private final JTextField publicKey = field("setup.updates.key", 24);

  // summary
  private final JTextArea summary = new JTextArea(12, 50);
  private final JLabel finishStatus = status("setup.finish.status");

  private SetupWizard(Window owner, Path configPath, UnaryOperator<AppConfig> prepare) {
    super(owner, "HomelabInv", ModalityType.APPLICATION_MODAL);
    setName("setupWizard");
    this.configPath = configPath;
    this.prepare = prepare;
    language.setName("setup.language");
    tls.setName("setup.db.tls");
    builtin.setName("setup.logins.builtin");
    external.setName("setup.logins.external");
    updates.setName("setup.updates.enabled");
    back.setName("setup.back");
    next.setName("setup.next");
    cancel.setName("setup.cancel");
    summary.setName("setup.summary");
    summary.setEditable(false);
    summary.setLineWrap(true);
    summary.setWrapStyleWord(true);
    ButtonGroup g = new ButtonGroup();
    g.add(builtin);
    g.add(external);
    builtin.setSelected(true);
    updates.setSelected(true);
    repo.setText(Upstream.REPO);
    port.setText("3306");
    dbName.setText("homelabinv");
    tls.setSelectedItem("preferred");
    prefill();

    for (JTextComponent t : List.of(host, port, dbName, dbUser, dbPassword, migrateUser)) {
      onChange(t, this::connectionChanged);
    }
    tls.addActionListener(a -> connectionChanged());
    for (JTextComponent t :
        List.of(extDb, extTable, extColUser, extColHash, extColId, extColActive, extTestUser)) {
      onChange(t, () -> testedLogin = null);
    }
    testDb.addActionListener(a -> testConnection());
    schemaAction.addActionListener(a -> migrateSchema());
    testLogin.addActionListener(a -> testExternalLogin());
    builtin.addActionListener(a -> buildPages());
    external.addActionListener(a -> buildPages());
    back.addActionListener(a -> go(page - 1));
    next.addActionListener(a -> nextOrFinish());
    cancel.addActionListener(a -> dispose());

    JPanel root = new JPanel(new MigLayout("insets 16, wrap 1", "[grow,fill]", "[][grow,fill][]"));
    JLabel icon = new JLabel(dev.homelabinv.desktop.ui.AppIcon.icon(64));
    root.add(icon, "split 2, growx 0");
    root.add(stepLabel, "growx");
    // the pages size the window (fonts and display scaling vary); a scroll bar appears only when
    // the screen is too small. A fixed pixel size cut off the bottom rows at 125 % scaling.
    javax.swing.JScrollPane scroll = new javax.swing.JScrollPane(body);
    scroll.setBorder(javax.swing.BorderFactory.createEmptyBorder());
    scroll.getVerticalScrollBar().setUnitIncrement(16);
    scroll.setHorizontalScrollBarPolicy(javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    root.add(scroll, "grow, push, wmin 560");
    root.add(finishStatus, "split 4, growx");
    root.add(cancel, "growx 0, tag cancel");
    root.add(back, "growx 0");
    root.add(next, "growx 0, tag ok");
    setContentPane(root);
    getRootPane().setDefaultButton(next);
    buildPages();
    go(0);
    pack();
    java.awt.Rectangle screen =
        getGraphicsConfiguration() == null
            ? new java.awt.Rectangle(0, 0, 1280, 800)
            : getGraphicsConfiguration().getBounds();
    setSize(Math.min(getWidth(), screen.width - 40), Math.min(getHeight(), screen.height - 80));
    setLocationRelativeTo(owner);
  }

  /**
   * Shows the wizard; true when {@code config.toml} was written. {@code prepare} lets tests give
   * the config a password store.
   */
  public static boolean show(Window owner, Path configPath, UnaryOperator<AppConfig> prepare) {
    SetupWizard w = new SetupWizard(owner, configPath, prepare);
    w.setVisible(true);
    return w.saved;
  }

  public static boolean show(Window owner, Path configPath) {
    return show(owner, configPath, c -> c);
  }

  // ------------------------------------------------------------------ prefill

  /**
   * Starting values from the user's own files: the current config.toml (Run setup again), else an
   * old {@code config.properties} next to it. Nothing is written back to the old file.
   */
  private void prefill() {
    AppConfig cur = AppConfig.load(configPath);
    Path old = configPath.resolveSibling("config.properties");
    AppConfig src =
        cur.fileExists() || !Files.isRegularFile(old) ? prepare.apply(cur) : AppConfig.load(old);
    src.get("db.host").ifPresent(host::setText);
    src.get("db.port").ifPresent(port::setText);
    src.get("db.name").ifPresent(dbName::setText);
    src.get("db.user").ifPresent(dbUser::setText);
    src.get("db.migrate_user").ifPresent(migrateUser::setText);
    try {
      tls.setSelectedItem(AppConfig.tlsWord(src.sslMode()));
      src.secret("db.password").ifPresent(dbPassword::setText);
      src.secret("db.migrate_password").ifPresent(migratePassword::setText);
    } catch (RuntimeException e) {
      // a bad value or an unreachable keychain: start empty
    }
    language.setSelectedItem(src.language());
    if (cur.fileExists()) {
      try {
        AuthConfig a = AuthConfig.from(cur);
        if (!a.builtin()) {
          external.setSelected(true);
          fillExternal(a.toConfig());
        }
      } catch (RuntimeException e) {
        // incomplete auth settings: the user fills them in
      }
      updates.setSelected(cur.getBool("update.enabled", true));
      cur.get("update.repo").ifPresent(repo::setText);
      cur.get("update.public_key").ifPresent(publicKey::setText);
    }
  }

  private void fillExternal(Map<String, String> v) {
    Optional.ofNullable(v.get("auth.db")).ifPresent(extDb::setText);
    Optional.ofNullable(v.get("auth.table")).ifPresent(extTable::setText);
    Optional.ofNullable(v.get("auth.col_username")).ifPresent(extColUser::setText);
    Optional.ofNullable(v.get("auth.col_hash")).ifPresent(extColHash::setText);
    Optional.ofNullable(v.get("auth.col_id")).ifPresent(extColId::setText);
    Optional.ofNullable(v.get("auth.col_active")).ifPresent(extColActive::setText);
  }

  // ------------------------------------------------------------------ pages

  private static final int PAGES = 6;

  private void buildPages() {
    String shown = currentCard();
    body.removeAll();
    body.add(languagePage(), "0");
    body.add(databasePage(), "1");
    body.add(loginsPage(), "2");
    body.add(labelsPage(), "3");
    body.add(updatesPage(), "4");
    body.add(summaryPage(), "5");
    back.setText(m.get("wizard.back"));
    cancel.setText(m.get("wizard.cancel"));
    setTitle(m.get("wizard.title"));
    cards.show(body, shown);
    body.revalidate();
    body.repaint();
    updateButtons();
    if (isShowing()) {
      growToFit();
    }
  }

  /** A page grew (e.g. the external users table fields): make the window taller if it fits. */
  private void growToFit() {
    java.awt.Dimension pref = getPreferredSize();
    java.awt.Rectangle screen = getGraphicsConfiguration().getBounds();
    int w = Math.min(Math.max(getWidth(), pref.width), screen.width - 40);
    int h = Math.min(Math.max(getHeight(), pref.height), screen.height - 80);
    if (w != getWidth() || h != getHeight()) {
      setSize(w, h);
    }
  }

  private String currentCard() {
    return String.valueOf(page);
  }

  private JPanel page(String titleKey, String introKey, Object... introArgs) {
    JPanel p = new JPanel(new MigLayout("insets 0, wrap 2", "[right]12[grow,fill]"));
    JLabel t = new JLabel(m.get(titleKey));
    t.setFont(t.getFont().deriveFont(java.awt.Font.BOLD, t.getFont().getSize2D() * 1.3f));
    p.add(t, "span 2, left, gapbottom 6");
    if (introKey != null) {
      p.add(wrap(m.get(introKey, introArgs)), "span 2, growx, gapbottom 10");
    }
    return p;
  }

  private static JLabel wrap(String text) {
    return new JLabel(
        "<html><body style='width:400px'>"
            + text.replace("&", "&amp;").replace("<", "&lt;")
            + "</body></html>");
  }

  private JPanel languagePage() {
    JPanel p = page("language.title", "language.intro");
    language.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              javax.swing.JList<?> list, Object v, int i, boolean sel, boolean focus) {
            String s =
                switch (String.valueOf(v)) {
                  case "en" -> m.get("language.en");
                  case "pl" -> m.get("language.pl");
                  default -> m.get("language.system", Locale.getDefault().getDisplayLanguage());
                };
            return super.getListCellRendererComponent(list, s, i, sel, focus);
          }
        });
    p.add(new JLabel(m.get("language.label")));
    p.add(language, "growx 0");
    p.add(new JLabel(""));
    p.add(wrap(m.get("wizard.restart")), "growx");
    return p;
  }

  private JPanel databasePage() {
    JPanel p = page("db.title", "db.intro");
    tls.setRenderer(
        new javax.swing.DefaultListCellRenderer() {
          @Override
          public java.awt.Component getListCellRendererComponent(
              javax.swing.JList<?> list, Object v, int i, boolean sel, boolean focus) {
            return super.getListCellRendererComponent(list, m.get("db.tls." + v), i, sel, focus);
          }
        });
    row(p, "db.host", host);
    row(p, "db.port", port, "growx 0");
    row(p, "db.name", dbName);
    row(p, "db.user", dbUser);
    row(p, "db.password", dbPassword);
    row(p, "db.tls", tls, "growx 0");
    p.add(wrap(m.get("db.migrate.intro")), "span 2, growx, gaptop 8");
    row(p, "db.migrate_user", migrateUser);
    row(p, "db.migrate_password", migratePassword);
    testDb.setText(m.get("db.test"));
    p.add(testDb, "span 2, split 2, growx 0, gaptop 8");
    p.add(schemaAction, "growx 0, hidemode 3");
    p.add(dbStatus, "span 2, growx, gaptop 4");
    refreshDbStatus();
    return p;
  }

  private JPanel loginsPage() {
    JPanel p = page("logins.title", "logins.intro");
    builtin.setText(m.get("logins.builtin"));
    external.setText(m.get("logins.external"));
    p.add(builtin, "span 2, left");
    p.add(external, "span 2, left, gapbottom 8");
    if (builtin.isSelected()) {
      if (probe != null && probe.builtinAdmin()) {
        p.add(wrap(m.get("logins.admin.exists")), "span 2, growx");
      } else {
        p.add(wrap(m.get("logins.admin.intro")), "span 2, growx");
        row(p, "logins.admin.user", adminUser);
        row(p, "logins.admin.password", adminPassword);
        row(p, "logins.admin.repeat", adminRepeat);
      }
    } else {
      row(p, "logins.ext.db", extDb);
      row(p, "logins.ext.table", extTable);
      row(p, "logins.ext.col_username", extColUser);
      row(p, "logins.ext.col_hash", extColHash);
      row(p, "logins.ext.col_id", extColId);
      row(p, "logins.ext.col_active", extColActive);
      p.add(wrap(m.get("logins.ext.test.intro")), "span 2, growx, gaptop 8");
      row(p, "db.user", extTestUser);
      row(p, "db.password", extTestPassword);
      testLogin.setText(m.get("logins.ext.test"));
      p.add(testLogin, "span 2, left, growx 0");
    }
    p.add(loginStatus, "span 2, growx, gaptop 4");
    return p;
  }

  private JPanel labelsPage() {
    boolean isNew = isNewDatabase();
    String shownPrefix = isNew ? prefixOrDefault() : probe.tagPrefix().orElse("?");
    JPanel p = page("labels.title", "labels.intro", shownPrefix);
    if (isNew) {
      if (prefix.getText().isBlank()) {
        prefix.setText(SetupService.DEFAULT_PREFIX);
      }
      row(p, "labels.prefix", prefix, "growx 0");
    } else {
      prefix.setText(shownPrefix);
      p.add(wrap(m.get("labels.kept", shownPrefix)), "span 2, growx");
    }
    return p;
  }

  private JPanel updatesPage() {
    JPanel p = page("updates.title", "updates.intro");
    updates.setText(m.get("updates.enabled"));
    p.add(updates, "span 2, left, gapbottom 8");
    row(p, "updates.repo", repo);
    row(p, "updates.key", publicKey);
    return p;
  }

  private JPanel summaryPage() {
    JPanel p = page("summary.title", "summary.intro");
    p.add(new javax.swing.JScrollPane(summary), "span 2, grow, push");
    return p;
  }

  private void row(JPanel p, String key, JComponent c) {
    row(p, key, c, "");
  }

  private void row(JPanel p, String key, JComponent c, String constraints) {
    JLabel l = new JLabel(m.get(key));
    l.setLabelFor(c);
    p.add(l);
    p.add(c, constraints);
  }

  // ------------------------------------------------------------------ navigation

  private void go(int to) {
    if (to < 0 || to >= PAGES) {
      return;
    }
    if (page == 0 && to == 1) {
      m = SetupMessages.forLanguage((String) language.getSelectedItem());
      page = to;
      buildPages();
    }
    page = to;
    if (to == 2 || to == 3) {
      buildPages(); // depend on what the database test found
    }
    if (to == 5) {
      summary.setText(summaryText());
    }
    finishStatus.setText(" ");
    cards.show(body, String.valueOf(page));
    updateButtons();
  }

  private void updateButtons() {
    stepLabel.setText(m.get("wizard.step", page + 1, PAGES));
    back.setEnabled(page > 0);
    next.setText(page == PAGES - 1 ? m.get("wizard.finish") : m.get("wizard.next"));
    next.setEnabled(
        page != 1
            || dbReady()
            || (probe == null && !host.getText().isBlank() && !dbUser.getText().isBlank()));
  }

  private boolean dbReady() {
    return probe != null && probe.schema().kind() == SchemaState.Kind.CURRENT;
  }

  private void nextOrFinish() {
    if (page == 1 && !dbReady() && probe == null) {
      // Next on the database page runs the connection test and goes on when the schema is ready
      // (users didn't see that Next waited for "Test connection")
      testConnection(
          () -> {
            if (dbReady()) {
              go(page + 1);
            }
          });
      return;
    }
    String problem = problem();
    if (problem != null) {
      error(page == 2 ? loginStatus : finishStatus, problem);
      return;
    }
    if (page == PAGES - 1) {
      finish();
    } else {
      go(page + 1);
    }
  }

  /** What stops leaving this page, or null. */
  private String problem() {
    return switch (page) {
      case 1 -> dbReady() ? null : m.get("db.needs_test");
      case 2 -> loginsProblem();
      case 3 -> {
        try {
          SetupService.checkPrefix(prefix.getText());
          yield null;
        } catch (RuntimeException e) {
          yield m.get("labels.invalid");
        }
      }
      default -> null;
    };
  }

  private String loginsProblem() {
    if (builtin.isSelected()) {
      if (probe != null && probe.builtinAdmin()) {
        return null;
      }
      String pw = new String(adminPassword.getPassword());
      if (adminUser.getText().isBlank()) {
        return m.get("logins.admin.user");
      }
      if (pw.length() < UserService.MIN_PASSWORD) {
        return m.get("logins.short", UserService.MIN_PASSWORD);
      }
      if (!pw.equals(new String(adminRepeat.getPassword()))) {
        return m.get("logins.mismatch");
      }
      return null;
    }
    try {
      externalConfig();
    } catch (RuntimeException e) {
      return e.getMessage();
    }
    return testedLogin == null ? m.get("logins.ext.needs_test") : null;
  }

  // ------------------------------------------------------------------ database

  private Map<String, String> dbValues() {
    int p;
    try {
      p = Integer.parseInt(port.getText().trim());
    } catch (NumberFormatException e) {
      p = 3306;
    }
    return SetupService.dbValues(
        host.getText(),
        p,
        dbName.getText(),
        dbUser.getText(),
        (String) tls.getSelectedItem(),
        migrateUser.getText());
  }

  private AppConfig trial() {
    return SetupService.trial(
        dbValues(),
        new String(dbPassword.getPassword()),
        new String(migratePassword.getPassword()));
  }

  private void connectionChanged() {
    probe = null;
    createdHere = false;
    refreshDbStatus();
    updateButtons();
  }

  private void testConnection() {
    testConnection(() -> {});
  }

  private void testConnection(Runnable then) {
    AppConfig t = trial();
    busy(dbStatus, true);
    Background.run(
        () -> SetupService.probe(t),
        p -> {
          busy(dbStatus, false);
          probe = p;
          if (!p.empty() && p.likelyMode().isPresent()) {
            boolean ext = p.likelyMode().get() == AuthConfig.Mode.EXTERNAL_TABLE;
            (ext ? external : builtin).setSelected(true);
          }
          if (!p.empty() && extDb.getText().isBlank()) {
            fillExternal(SetupService.suggestedExternal(p));
          }
          refreshDbStatus();
          updateButtons();
          then.run();
        },
        e -> {
          busy(dbStatus, false);
          probe = null;
          error(dbStatus, e.getMessage());
          updateButtons();
        });
  }

  private void migrateSchema() {
    AppConfig t = trial();
    boolean wasEmpty = probe != null && probe.empty();
    busy(dbStatus, true);
    Background.run(
        () -> {
          SetupService.migrate(t);
          return SetupService.probe(t);
        },
        p -> {
          busy(dbStatus, false);
          probe = p;
          createdHere = createdHere || wasEmpty;
          refreshDbStatus();
          updateButtons();
        },
        e -> {
          busy(dbStatus, false);
          error(dbStatus, e.getMessage());
        });
  }

  private void refreshDbStatus() {
    schemaAction.setVisible(false);
    if (probe == null) {
      dbStatus.setText(" ");
      return;
    }
    var st = probe.status();
    String head =
        m.get(
            "db.ok", st.mysqlVersion(), m.get(st.tlsCipher() == null ? "db.tls.off" : "db.tls.on"));
    SchemaState s = probe.schema();
    String line;
    boolean good = true;
    switch (s.kind()) {
      case EMPTY -> {
        line = m.get("db.empty");
        schemaAction.setText(m.get("db.create"));
        schemaAction.setVisible(true);
      }
      case OLDER -> {
        line = m.get("db.older", s.current(), Schema.EXPECTED_VERSION);
        schemaAction.setText(m.get("db.upgrade"));
        schemaAction.setVisible(true);
      }
      case NEWER -> {
        line = m.get("db.newer", s.current());
        good = false;
      }
      default ->
          line = createdHere ? m.get("db.migrated", s.current()) : m.get("db.current", s.current());
    }
    dbStatus.setForeground((good ? Tokens.SUCCESS : Tokens.DANGER).color());
    dbStatus.setText(
        "<html><body style='width:420px'>" + esc(head) + "<br>" + esc(line) + "</body></html>");
  }

  private boolean isNewDatabase() {
    return createdHere || probe == null || probe.empty();
  }

  private String prefixOrDefault() {
    return prefix.getText().isBlank() ? SetupService.DEFAULT_PREFIX : prefix.getText().trim();
  }

  // ------------------------------------------------------------------ logins

  private AuthConfig externalConfig() {
    return AuthConfig.external(
        extDb.getText().trim(),
        extTable.getText().trim(),
        blankOr(extColUser.getText(), "username"),
        blankOr(extColHash.getText(), "password_hash"),
        blankOr(extColId.getText(), "id"),
        extColActive.getText().isBlank()
            ? Optional.empty()
            : Optional.of(extColActive.getText().trim()));
  }

  private AuthConfig authConfig() {
    return builtin.isSelected() ? AuthConfig.builtin(dbName.getText().trim()) : externalConfig();
  }

  private static String blankOr(String s, String def) {
    return s == null || s.isBlank() ? def : s.trim();
  }

  private void testExternalLogin() {
    AuthConfig a;
    try {
      a = externalConfig();
    } catch (RuntimeException e) {
      error(loginStatus, e.getMessage());
      return;
    }
    AppConfig t = trial();
    String u = extTestUser.getText().trim();
    String pw = new String(extTestPassword.getPassword());
    busy(loginStatus, true);
    Background.run(
        () -> SetupService.testLogin(t, a, u, pw),
        ok -> {
          busy(loginStatus, false);
          if (ok) {
            testedLogin = u;
            testedPassword = pw;
            loginStatus.setForeground(Tokens.SUCCESS.color());
            loginStatus.setText(m.get("logins.ext.ok"));
          } else {
            testedLogin = null;
            error(loginStatus, m.get("logins.ext.bad"));
          }
        },
        e -> {
          busy(loginStatus, false);
          testedLogin = null;
          error(loginStatus, m.get("logins.ext.bad") + " " + e.getMessage());
        });
  }

  // ------------------------------------------------------------------ finish

  private String summaryText() {
    List<String> l = new ArrayList<>();
    String lang = (String) language.getSelectedItem();
    l.add(
        m.get("summary.language")
            + ": "
            + switch (lang) {
              case "en" -> m.get("language.en");
              case "pl" -> m.get("language.pl");
              default -> m.get("language.system", Locale.getDefault().getDisplayLanguage());
            });
    l.add(
        m.get("summary.database")
            + ": "
            + dbUser.getText().trim()
            + "@"
            + host.getText().trim()
            + ":"
            + port.getText().trim()
            + "/"
            + dbName.getText().trim()
            + " ("
            + m.get("db.tls." + tls.getSelectedItem())
            + ")");
    String logins;
    if (builtin.isSelected()) {
      logins =
          probe != null && probe.builtinAdmin()
              ? m.get("summary.logins.builtin.existing")
              : m.get("summary.logins.builtin", adminUser.getText().trim());
    } else {
      logins =
          m.get(
              "summary.logins.external", extDb.getText().trim() + "." + extTable.getText().trim());
    }
    l.add(m.get("summary.logins") + ": " + logins);
    l.add(m.get("summary.labels") + ": " + prefix.getText().trim());
    l.add(
        m.get("summary.updates")
            + ": "
            + (updates.isSelected()
                ? m.get("summary.updates.on", blankOr(repo.getText(), Upstream.REPO))
                : m.get("summary.updates.off")));
    l.add(m.get("summary.file") + ": " + configPath);
    String store;
    try {
      var s = prepare.apply(AppConfig.load(configPath)).secretStore();
      store = s == null ? "-" : s.describe();
    } catch (RuntimeException e) {
      store = e.getMessage();
    }
    l.add(m.get("summary.passwords") + ": " + m.get("summary.passwords.where", store));
    return String.join("\n", l);
  }

  private void finish() {
    AppConfig t = trial();
    boolean isNew = isNewDatabase();
    String pre = prefix.getText().trim();
    AuthConfig auth = authConfig();
    String adminName = builtin.isSelected() ? adminUser.getText().trim() : testedLogin;
    String adminPw =
        builtin.isSelected() ? new String(adminPassword.getPassword()) : testedPassword;
    boolean needAdmin = !(builtin.isSelected() && probe != null && probe.builtinAdmin());
    SetupService.Answers answers =
        new SetupService.Answers(
            (String) language.getSelectedItem(),
            dbValues(),
            new String(dbPassword.getPassword()),
            new String(migratePassword.getPassword()),
            auth,
            updates.isSelected(),
            repo.getText(),
            publicKey.getText());
    next.setEnabled(false);
    back.setEnabled(false);
    busy(finishStatus, true);
    Background.run(
        () -> {
          if (isNew) {
            SetupService.initNewDatabase(t, pre, ZoneId.systemDefault(), Locale.getDefault());
          }
          if (needAdmin && adminName != null) {
            SetupService.ensureAdmin(t, auth, adminName, adminPw);
          }
          AppConfig target = prepare.apply(AppConfig.load(configPath));
          return SetupService.writeConfig(target, answers);
        },
        where -> {
          busy(finishStatus, false);
          saved = true;
          dispose();
        },
        e -> {
          busy(finishStatus, false);
          updateButtons();
          error(finishStatus, e.getMessage());
        });
  }

  // ------------------------------------------------------------------ helpers

  private void busy(JLabel l, boolean on) {
    if (on) {
      l.setForeground(Tokens.MUTED_TEXT.color());
      l.setText(m.get("wizard.working"));
    }
    testDb.setEnabled(!on);
    schemaAction.setEnabled(!on);
    testLogin.setEnabled(!on);
  }

  private void error(JLabel l, String text) {
    l.setForeground(Tokens.DANGER.color());
    l.setText("<html><body style='width:420px'>" + esc(String.valueOf(text)) + "</body></html>");
  }

  private static String esc(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;");
  }

  private static JTextField field(String name, int cols) {
    JTextField f = new JTextField(cols);
    f.setName(name);
    return f;
  }

  private static JPasswordField password(String name) {
    JPasswordField f = new JPasswordField(18);
    f.setName(name);
    return f;
  }

  private static JLabel status(String name) {
    JLabel l = new JLabel(" ");
    l.setName(name);
    return l;
  }

  private static JButton button(String name) {
    JButton b = new JButton();
    b.setName(name);
    return b;
  }

  private static void onChange(JTextComponent t, Runnable r) {
    t.getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent e) {
                r.run();
              }

              @Override
              public void removeUpdate(DocumentEvent e) {
                r.run();
              }

              @Override
              public void changedUpdate(DocumentEvent e) {
                r.run();
              }
            });
  }

  /** The values the wizard would write, for tests. */
  Map<String, String> preview() {
    Map<String, String> v = new LinkedHashMap<>(dbValues());
    v.putAll(authConfig().toConfig());
    return v;
  }
}
