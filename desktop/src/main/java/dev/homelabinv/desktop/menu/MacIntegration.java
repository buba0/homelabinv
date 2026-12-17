package dev.homelabinv.desktop.menu;

import dev.homelabinv.desktop.actions.ActionRegistry;
import dev.homelabinv.desktop.actions.Shortcuts;
import javax.swing.UIManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** macOS integration (SPEC-MENUS 4): system properties, the screen menu bar under Nimbus. */
public final class MacIntegration {
  private static final Logger log = LoggerFactory.getLogger(MacIntegration.class);

  private MacIntegration() {}

  /**
   * SPEC-MENUS 4.1. Must run before any AWT or Swing class loads. Harmless on other systems (the
   * properties are only read by the macOS toolkit). The jpackage launchers set the first two too.
   */
  public static void systemProperties(String theme) {
    System.setProperty("apple.laf.useScreenMenuBar", "true");
    System.setProperty("apple.awt.application.name", "HomelabInv");
    System.setProperty(
        "apple.awt.application.appearance",
        "dark".equalsIgnoreCase(theme) ? "NSAppearanceNameDarkAqua" : "system");
  }

  /**
   * SPEC-MENUS 4.2: sets Nimbus; on the Mac it first borrows the Aqua menu bar UI so the menu bar
   * can sit at the top of the screen while everything else stays Nimbus. Call on the EDT before any
   * component is created.
   */
  public static void installLookAndFeel() {
    Object macMenuBarUi = null;
    if (Shortcuts.mac()) {
      try {
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()); // Aqua, briefly
        macMenuBarUi = UIManager.get("MenuBarUI");
      } catch (ReflectiveOperationException | javax.swing.UnsupportedLookAndFeelException e) {
        log.warn("Aqua look and feel not available; the menu bar stays in the window", e);
      }
    }
    setNimbus();
    if (macMenuBarUi != null) {
      UIManager.put("MenuBarUI", macMenuBarUi); // only the menu bar uses Aqua
    }
  }

  /**
   * SPEC-MENUS 4.3: About, Settings and Quit in the HomelabInv app menu run the same actions as
   * Help → About, Admin → Settings and File → Exit elsewhere. 4.2: a menu bar when no window is
   * open. Does nothing where the desktop doesn't support it.
   */
  public static void install(dev.homelabinv.desktop.frame.MainFrame frame, ActionRegistry actions) {
    if (!Shortcuts.mac() || !java.awt.Desktop.isDesktopSupported()) {
      return;
    }
    java.awt.Desktop d = java.awt.Desktop.getDesktop();
    try {
      if (d.isSupported(java.awt.Desktop.Action.APP_ABOUT)) {
        d.setAboutHandler(e -> actions.run("help.about"));
      }
      if (d.isSupported(java.awt.Desktop.Action.APP_PREFERENCES)) {
        d.setPreferencesHandler(e -> actions.run("admin.settings"));
      }
      if (d.isSupported(java.awt.Desktop.Action.APP_QUIT_HANDLER)) {
        d.setQuitHandler(
            (e, response) -> {
              if (frame.confirmQuit()) {
                response.performQuit();
              } else {
                response.cancelQuit();
              }
            });
      }
      if (d.isSupported(java.awt.Desktop.Action.APP_QUIT_STRATEGY)) {
        d.setQuitStrategy(java.awt.desktop.QuitStrategy.CLOSE_ALL_WINDOWS);
      }
      if (d.isSupported(java.awt.Desktop.Action.APP_MENU_BAR)) {
        javax.swing.JMenuBar none = new javax.swing.JMenuBar();
        javax.swing.JMenu file = new javax.swing.JMenu("File");
        file.add(new javax.swing.JMenuItem(actions.get("file.newQuick")));
        none.add(file);
        d.setDefaultMenuBar(none);
      }
    } catch (RuntimeException e) {
      log.warn("macOS app menu integration failed", e);
    }
  }

  static void setNimbus() {
    for (UIManager.LookAndFeelInfo info : UIManager.getInstalledLookAndFeels()) {
      if ("Nimbus".equals(info.getName())) {
        try {
          UIManager.setLookAndFeel(info.getClassName());
        } catch (ReflectiveOperationException | javax.swing.UnsupportedLookAndFeelException e) {
          log.warn("Nimbus look and feel not available", e);
        }
        return;
      }
    }
    log.warn("Nimbus look and feel not installed");
  }
}
