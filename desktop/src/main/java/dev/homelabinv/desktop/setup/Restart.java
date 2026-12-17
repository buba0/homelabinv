package dev.homelabinv.desktop.setup;

import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JOptionPane;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * "Restart now" after a change that needs it (language, database connection): starts this program
 * again with the same command line, then exits. If the command line is unknown, it only says to
 * restart by hand.
 */
public final class Restart {
  private static final Logger log = LoggerFactory.getLogger(Restart.class);

  private Restart() {}

  /** Asks; true when the user chose Restart now and a new process was started. */
  public static boolean offer(Component owner, String message) {
    int c =
        JOptionPane.showOptionDialog(
            owner,
            message,
            "Restart HomelabInv",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.INFORMATION_MESSAGE,
            null,
            new String[] {"Restart now", "Later"},
            "Restart now");
    if (c != 0) {
      return false;
    }
    List<String> cmd = command();
    if (cmd.isEmpty()) {
      JOptionPane.showMessageDialog(owner, "Please quit and start HomelabInv again.");
      return false;
    }
    try {
      new ProcessBuilder(cmd).inheritIO().start();
    } catch (java.io.IOException e) {
      log.warn("restart failed: {}", e.getMessage());
      JOptionPane.showMessageDialog(owner, "Please quit and start HomelabInv again.");
      return false;
    }
    System.exit(0);
    return true;
  }

  /** This process's command line (empty when the OS doesn't tell). */
  static List<String> command() {
    ProcessHandle.Info info = ProcessHandle.current().info();
    if (info.command().isEmpty()) {
      return List.of();
    }
    List<String> cmd = new ArrayList<>();
    cmd.add(info.command().get());
    info.arguments().ifPresent(a -> cmd.addAll(List.of(a)));
    return cmd;
  }
}
