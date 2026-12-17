package dev.homelabinv.desktop.scan;

import dev.homelabinv.core.domain.Item;
import dev.homelabinv.core.domain.Location;
import dev.homelabinv.core.scan.ScanProcessor.Mode;
import dev.homelabinv.desktop.frame.MainFrame;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import javax.swing.JComponent;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/**
 * Fill mode and Tag &amp; Place mode (PENDING-LABELS.md 6.1, 6.2): each docks its own panel under
 * the toolbar while its scan mode is on, and takes every scan. Leaving the mode (Esc, the mode
 * picker, Stop) shows the summary.
 */
public final class LabelScanModes {
  private static final Map<MainFrame, JComponent> ON = new WeakHashMap<>();

  private LabelScanModes() {}

  /**
   * Starts Fill mode with {@code queue} queued in code order (Fill These on Pending Labels, Fill
   * Them Now after Tag &amp; Place). An empty queue just starts the mode.
   */
  public static void fill(MainFrame frame, List<String> queue) {
    ScanController sc = ScanController.of(frame);
    if (sc.processor().mode() != Mode.FILL) {
      sc.mode(Mode.FILL);
    }
    if (ON.get(frame) instanceof FillModePanel p && !queue.isEmpty()) {
      p.queue(queue);
    }
  }

  /** Starts Tag &amp; Place mode. */
  public static void tagAndPlace(MainFrame frame) {
    if (ScanController.of(frame).processor().mode() != Mode.TAG_PLACE) {
      ScanController.of(frame).mode(Mode.TAG_PLACE);
    }
  }

  /** The docked panel of the current label mode, or null. */
  public static JComponent panel(MainFrame frame) {
    return ON.get(frame);
  }

  /** The scan mode changed from {@code was} to {@code now}. */
  static void modeChanged(MainFrame frame, ScanController sc, Mode was, Mode now) {
    JComponent old = ON.get(frame);
    if (was == now && old != null) {
      return;
    }
    if (old != null) {
      ON.remove(frame);
      sc.route(null);
      frame.hideUnderToolbar(old);
      if (old instanceof FillModePanel p) {
        p.stop();
      } else if (old instanceof TagPlacePanel p) {
        p.stop();
      }
    }
    if (now == Mode.FILL) {
      FillModePanel p =
          new FillModePanel(frame.ctx(), sc.processor().fillSession(), fillHooks(frame));
      ON.put(frame, p);
      frame.showUnderToolbar(p);
      sc.route(p::handle);
    } else if (now == Mode.TAG_PLACE) {
      TagPlacePanel p =
          new TagPlacePanel(frame.ctx(), sc.processor().tagPlaceSession(), tagHooks(frame));
      ON.put(frame, p);
      frame.showUnderToolbar(p);
      sc.route(p::handle);
    }
  }

  private static FillModePanel.Hooks fillHooks(MainFrame frame) {
    return new FillModePanel.Hooks() {
      @Override
      public void openItem(Item item) {
        frame.openItem(item);
      }

      @Override
      public void stopped(String summary) {
        frame.nav().refresh();
        SwingUtilities.invokeLater(
            () ->
                JOptionPane.showMessageDialog(
                    frame, summary + ".", "Fill mode", JOptionPane.INFORMATION_MESSAGE));
      }
    };
  }

  private static TagPlacePanel.Hooks tagHooks(MainFrame frame) {
    return new TagPlacePanel.Hooks() {
      @Override
      public boolean askMove(Item item, Location here) {
        Object[] opts = {"Move", "Ignore"};
        return JOptionPane.showOptionDialog(
                frame,
                item.assetTag() + " is an item. Move it here (" + here.code() + ")?",
                "Tag & Place",
                JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE,
                null,
                opts,
                opts[0])
            == 0;
      }

      @Override
      public void stopped(String summary, List<String> tagged) {
        frame.nav().refresh();
        SwingUtilities.invokeLater(
            () -> {
              if (tagged.isEmpty()) {
                JOptionPane.showMessageDialog(
                    frame, summary + ".", "Tag & Place", JOptionPane.INFORMATION_MESSAGE);
                return;
              }
              Object[] opts = {"Fill Them Now", "Close"};
              int c =
                  JOptionPane.showOptionDialog(
                      frame,
                      summary + ".",
                      "Tag & Place",
                      JOptionPane.DEFAULT_OPTION,
                      JOptionPane.INFORMATION_MESSAGE,
                      null,
                      opts,
                      opts[0]);
              if (c == 0) {
                fill(frame, tagged);
              }
            });
      }
    };
  }
}
