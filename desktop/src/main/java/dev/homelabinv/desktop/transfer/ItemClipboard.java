package dev.homelabinv.desktop.transfer;

import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * SPEC-MENUS 6.3: which items are on the clipboard and whether they were cut. Cut items show dimmed
 * and in italics until a paste, Esc, or another Cut or Copy (including one in another app).
 */
public final class ItemClipboard {
  private static Set<UUID> ids = Set.of();
  private static List<UUID> order = List.of();
  private static boolean cut;
  private static final List<Runnable> LISTENERS = new ArrayList<>();
  private static boolean listening;

  private ItemClipboard() {}

  /** Records items put on the clipboard by Cut ({@code cut}) or Copy. EDT only. */
  public static void set(List<UUID> items, boolean isCut) {
    order = List.copyOf(items);
    ids = new HashSet<>(items);
    cut = isCut;
    listen();
    fire();
  }

  /** Clears the cut marks (after a paste, on Esc). The system clipboard keeps its text. */
  public static void clear() {
    if (ids.isEmpty()) {
      return;
    }
    ids = Set.of();
    order = List.of();
    cut = false;
    fire();
  }

  public static boolean isCut(UUID id) {
    return cut && ids.contains(id);
  }

  public static boolean cut() {
    return cut && !ids.isEmpty();
  }

  public static List<UUID> ids() {
    return order;
  }

  public static void onChange(Runnable r) {
    LISTENERS.add(r);
  }

  private static void fire() {
    for (Runnable r : List.copyOf(LISTENERS)) {
      r.run();
    }
  }

  /** Another app (or a text copy) replacing the clipboard ends the cut. */
  private static void listen() {
    if (listening || java.awt.GraphicsEnvironment.isHeadless()) {
      return;
    }
    listening = true;
    try {
      Clipboard c = Toolkit.getDefaultToolkit().getSystemClipboard();
      c.addFlavorListener(
          e ->
              javax.swing.SwingUtilities.invokeLater(
                  () -> {
                    try {
                      if (!c.isDataFlavorAvailable(ItemSelection.FLAVOR)) {
                        clear();
                      }
                    } catch (IllegalStateException busy) {
                      // clipboard busy: keep the marks
                    }
                  }));
    } catch (RuntimeException e) {
      // no clipboard access
    }
  }
}
