package dev.homelabinv.desktop.tags;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.desktop.dialogs.ClaimDialog;
import dev.homelabinv.desktop.dialogs.PrintDialog;
import dev.homelabinv.desktop.frame.MainFrame;
import dev.homelabinv.desktop.scan.ScanController;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/**
 * Scan → Reassign Mode (LABEL-REASSIGN.md 5.3): two scans per label move, defaults set once in a
 * bar under the toolbar, Finish prints what is needed. While it is on, every scan goes to the mode
 * and F4, Mod+N and Esc belong to it.
 */
public final class ReassignScanMode {
  private static final Map<MainFrame, On> ON = new WeakHashMap<>();

  private record On(ReassignScanPanel panel, KeyEventDispatcher keys) {}

  private ReassignScanMode() {}

  /** Turns the mode on or off for {@code frame}. Off = Finish. */
  public static void toggle(MainFrame frame) {
    On on = ON.get(frame);
    if (on != null) {
      on.panel().finish();
      return;
    }
    ReassignScanPanel panel = new ReassignScanPanel(frame.ctx(), hooks(frame));
    KeyEventDispatcher keys = keys(frame, panel);
    ON.put(frame, new On(panel, keys));
    frame.showUnderToolbar(panel);
    ScanController.of(frame).route(panel::handle);
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keys);
  }

  /** True while the mode is on. */
  public static boolean active(MainFrame frame) {
    return ON.containsKey(frame);
  }

  private static void off(MainFrame frame) {
    On on = ON.remove(frame);
    if (on == null) {
      return;
    }
    KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(on.keys());
    ScanController.of(frame).route(null);
    frame.hideUnderToolbar(on.panel());
  }

  /** F4, Mod+N and Esc while the main window has focus. */
  private static KeyEventDispatcher keys(MainFrame frame, ReassignScanPanel panel) {
    int mod = Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx();
    return e -> {
      if (e.getID() != KeyEvent.KEY_PRESSED
          || KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow() != frame) {
        return false;
      }
      boolean step2 = panel.session().step() == dev.homelabinv.core.scan.ReassignScan.Step.DEVICE;
      if (step2 && e.getKeyCode() == KeyEvent.VK_F4 && e.getModifiersEx() == 0) {
        SwingUtilities.invokeLater(panel::pick);
        return true;
      }
      if (step2 && e.getKeyCode() == KeyEvent.VK_N && (e.getModifiersEx() & mod) == mod) {
        SwingUtilities.invokeLater(panel::newItem);
        return true;
      }
      if (step2 && e.getKeyCode() == KeyEvent.VK_ESCAPE && e.getModifiersEx() == 0) {
        panel.cancel();
        return true;
      }
      return false;
    };
  }

  private static ReassignScanPanel.Hooks hooks(MainFrame frame) {
    return new ReassignScanPanel.Hooks() {
      @Override
      public void decide(String code, Item to, Runnable onDone) {
        ReassignLabelWindow.openFor(frame, code, to, onDone);
      }

      @Override
      public void pick(Consumer<Item> picked) {
        var picker = dev.homelabinv.desktop.components.Pickers.item(frame.ctx(), "reassignPick");
        int r =
            JOptionPane.showConfirmDialog(
                frame,
                picker,
                "Pick the device that gets the label",
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE);
        if (r == JOptionPane.OK_OPTION && picker.value() != null) {
          picked.accept(picker.value());
        }
      }

      @Override
      public void newItem(
          String code, Function<Map<String, Object>, Item> create, Consumer<Item> done) {
        ClaimDialog.fromLabel(frame, frame.ctx(), code, create, done);
      }

      @Override
      public void claimNew(String code, Consumer<Item> done) {
        ClaimDialog.open(frame, frame.ctx(), code, null, done);
      }

      @Override
      public void finished(int moved, List<Item> toPrint) {
        off(frame);
        frame.nav().refresh();
        JOptionPane.showMessageDialog(
            frame,
            moved + (moved == 1 ? " label moved." : " labels moved."),
            "Reassign Mode",
            JOptionPane.INFORMATION_MESSAGE);
        if (!toPrint.isEmpty()) {
          PrintDialog.forItems(frame, frame.ctx(), toPrint);
        }
      }
    };
  }
}
