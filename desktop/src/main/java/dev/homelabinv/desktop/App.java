package dev.homelabinv.desktop;

import dev.homelabinv.core.auth.AuthService;
import dev.homelabinv.core.auth.SessionService;
import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.config.PoolPurpose;
import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.db.DbStatusService;
import dev.homelabinv.core.db.SchemaState;
import dev.homelabinv.core.domain.AppUser;
import dev.homelabinv.core.error.AuthException;
import dev.homelabinv.core.error.HomelabInvException;
import dev.homelabinv.core.service.Actor;
import dev.homelabinv.desktop.dialogs.LoginDialog;
import dev.homelabinv.desktop.dialogs.MigrateDialog;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.setup.SetupWizard;
import dev.homelabinv.desktop.theme.NimbusTheme;
import dev.homelabinv.desktop.util.ErrorDialog;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Desktop entry point (SPEC 12.1, 12.2): Nimbus, config / setup wizard (RELEASE-PREP 4.3), schema
 * check, login, main window. The start-up runs on the main thread; dialogs are shown on the EDT,
 * database calls never run there.
 */
public final class App {
  static {
    dev.homelabinv.desktop.util.LogDir.init(); // before the first logger (SPEC-MENUS 3.10)
  }

  private static final Logger log = LoggerFactory.getLogger(App.class);

  private App() {}

  public static void main(String[] args) {
    Path configPath = AppConfig.defaultPath();
    for (int i = 0; i < args.length - 1; i++) {
      if (args[i].equals("--config")) {
        configPath = Path.of(args[i + 1]);
      }
    }
    AppConfig first = AppConfig.load(configPath);
    // RELEASE-PREP 4.2: ui.language (system, en, pl); changes take effect at the next start
    if (!first.language().equals("system")) {
      java.util.Locale.setDefault(first.locale());
    }
    dev.homelabinv.core.print.PrintService.localAgentName(first.get("agent.name", null));
    // SPEC-MENUS 4.1: before any AWT or Swing class loads
    dev.homelabinv.desktop.menu.MacIntegration.systemProperties(first.get("ui.theme", "light"));
    dev.homelabinv.desktop.update.PostUpdate.parse(args);
    if (dev.homelabinv.desktop.update.PostUpdate.verifyOnly()) {
      dev.homelabinv.desktop.update.PostUpdate.runVerifyOnly(configPath);
      return;
    }
    Thread.setDefaultUncaughtExceptionHandler(
        (t, e) -> {
          log.error("Uncaught exception on {}", t.getName(), e);
          SwingUtilities.invokeLater(() -> ErrorDialog.show(null, e));
        });
    Extensions.install();
    dev.homelabinv.desktop.util.UiState.useFile(configPath.resolveSibling("ui-state.json"));
    ui(
        () -> {
          // SPEC-MENUS 8.2 start-up order
          dev.homelabinv.desktop.menu.MacIntegration.installLookAndFeel();
          NimbusTheme.apply(
              NimbusTheme.Theme.parse(first.get("ui.theme", "light")),
              dev.homelabinv.desktop.theme.LiveTheme.effectiveSize(
                  first.getInt("ui.font_size", 13), first.get("ui.scale", "1.0")));
          dev.homelabinv.desktop.text.MacKeyBindings.install();
          dev.homelabinv.desktop.text.TextEditSupport.install();
          dev.homelabinv.desktop.text.Placeholders.install();
          dev.homelabinv.desktop.ui.AppIcon.installForAllWindows();
          dev.homelabinv.desktop.ui.DialogFit.install();
          dev.homelabinv.desktop.ui.FieldHelp.install();
          dev.homelabinv.desktop.actions.DialogKeys.install();
          return null;
        });
    try {
      start(configPath);
    } catch (RuntimeException e) {
      log.error("Start-up failed", e);
      ui(
          () -> {
            ErrorDialog.show(null, e);
            return null;
          });
      System.exit(1);
    }
  }

  private static void start(Path configPath) {
    AppConfig cfg = AppConfig.load(configPath);
    Database db = null;
    while (db == null) {
      if (cfg.get("db.host").isEmpty() || cfg.get("db.user").isEmpty()) {
        dev.homelabinv.desktop.update.PostUpdate.reportOk(); // reached the setup wizard
        if (!ui(() -> SetupWizard.show(null, configPath))) {
          System.exit(0);
        }
        cfg = AppConfig.load(configPath);
      }
      dev.homelabinv.core.update.UpdateSource.configure(cfg);
      try {
        db = Database.open(cfg, PoolPurpose.DESKTOP);
      } catch (HomelabInvException e) {
        String msg = e.getMessage();
        int choice =
            ui(
                () ->
                    JOptionPane.showOptionDialog(
                        null,
                        "<html><body style='width:380px'>" + msg + "</body></html>",
                        "Can't reach the database",
                        JOptionPane.DEFAULT_OPTION,
                        JOptionPane.ERROR_MESSAGE,
                        null,
                        new String[] {"Retry", "Change connection…", "Quit"},
                        "Retry"));
        if (choice == 1) {
          if (ui(() -> SetupWizard.show(null, configPath))) {
            cfg = AppConfig.load(configPath);
          }
        } else if (choice != 0) {
          System.exit(0);
        }
      }
    }

    SchemaState schema = new DbStatusService(db).schemaState();
    // SPEC-UPDATE 4.4 step 6: connected to MySQL, so the new version is healthy
    dev.homelabinv.desktop.update.PostUpdate.reportOk();
    if (schema.kind() != SchemaState.Kind.CURRENT) {
      AppConfig c = cfg;
      SchemaState s = schema;
      MigrateDialog.Outcome o = ui(() -> MigrateDialog.show(null, c, s));
      if (o == MigrateDialog.Outcome.QUIT) {
        db.close();
        System.exit(0);
      }
      schema = new DbStatusService(db).schemaState();
    }
    loginAndShow(cfg, db, schema);
  }

  /** Steps 3–4: saved session or login dialog, then the main window. Also used after log out. */
  public static void loginAndShow(AppConfig cfg, Database db, SchemaState schema) {
    AuthService auth = new AuthService(db, cfg);
    SessionService sessions = new SessionService(db, auth);
    AppUser user = null;
    String token = cfg.get("session.token", null);
    if (token != null) {
      try {
        user = sessions.resume(token);
      } catch (AuthException e) {
        log.info("Saved session not valid: {}", e.getMessage());
        save(cfg, "session.token", null);
      }
    }
    while (user == null) {
      String last = cfg.get("ui.last_user", null);
      LoginDialog.Result r = ui(() -> LoginDialog.show(null, auth, db.host(), last));
      if (r == null) {
        db.close();
        System.exit(0);
      }
      user = r.user();
      Map<String, String> upd = new HashMap<>();
      upd.put("ui.last_user", user.username());
      if (r.remember()) {
        String old = cfg.get("session.token", null);
        upd.put("session.token", sessions.create(user, Actor.localHost()));
        if (old != null) {
          sessions.revoke(old);
        }
      }
      cfg.save(upd);
    }
    AppContext ctx = new AppContext(cfg, db, auth, sessions, user, schema);
    ui(
        () -> {
          MainFrame f = new MainFrame(ctx, () -> logout(ctx));
          setAppIcon(f); // FIXES F-18a
          f.setVisible(true);
          SwingUtilities.invokeLater(
              () -> dev.homelabinv.desktop.update.PostUpdate.afterWindow(f, ctx.db()));
          return null;
        });
  }

  private static void logout(AppContext ctx) {
    new Thread(
            () -> {
              ctx.sessions().revoke(ctx.cfg().get("session.token", null));
              save(ctx.cfg(), "session.token", null);
              loginAndShow(ctx.cfg(), ctx.db(), ctx.schema());
            },
            "logout")
        .start();
  }

  private static void save(AppConfig cfg, String key, String value) {
    Map<String, String> m = new HashMap<>();
    m.put(key, value);
    if (cfg.fileExists()) {
      cfg.save(m);
    }
  }

  /** Runs {@code s} on the EDT and waits for its result. */
  static <T> T ui(Supplier<T> s) {
    if (SwingUtilities.isEventDispatchThread()) {
      return s.get();
    }
    AtomicReference<T> ref = new AtomicReference<>();
    try {
      SwingUtilities.invokeAndWait(() -> ref.set(s.get()));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    } catch (InvocationTargetException e) {
      Throwable c = e.getCause();
      throw c instanceof RuntimeException re ? re : new IllegalStateException(c);
    }
    return ref.get();
  }

  /** The app icon on the window (dialogs inherit it) and, where supported, the Dock/taskbar. */
  static void setAppIcon(java.awt.Window w) {
    var images = dev.homelabinv.desktop.ui.AppIcon.images();
    w.setIconImages(images);
    try {
      if (java.awt.Taskbar.isTaskbarSupported()
          && java.awt.Taskbar.getTaskbar().isSupported(java.awt.Taskbar.Feature.ICON_IMAGE)) {
        java.awt.Taskbar.getTaskbar().setIconImage(images.get(images.size() - 1));
      }
    } catch (UnsupportedOperationException | SecurityException e) {
      // no Dock icon on this platform
    }
  }
}
