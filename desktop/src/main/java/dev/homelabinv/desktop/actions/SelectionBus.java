package dev.homelabinv.desktop.actions;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Screens publish their selection here; the action registry listens (SPEC-MENUS 8.1). EDT only. */
public final class SelectionBus {
  private static volatile Selection current = Selection.NONE;
  private static final List<Consumer<Selection>> LISTENERS = new CopyOnWriteArrayList<>();

  private SelectionBus() {}

  public static void publish(Selection s) {
    current = s == null ? Selection.NONE : s;
    for (Consumer<Selection> l : LISTENERS) {
      l.accept(current);
    }
  }

  public static Selection current() {
    return current;
  }

  public static void listen(Consumer<Selection> l) {
    LISTENERS.add(l);
  }

  public static void unlisten(Consumer<Selection> l) {
    LISTENERS.remove(l);
  }
}
