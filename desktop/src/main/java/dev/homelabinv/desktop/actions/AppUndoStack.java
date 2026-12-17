package dev.homelabinv.desktop.actions;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * App-level undo (SPEC-MENUS 6.4): the user's 20 most recent actions in this session. Each entry
 * undoes and redoes through the normal services (they check roles and write history). Entries for
 * actions with side effects are pushed as not undoable, so the menu can say "Can't Undo …".
 */
public final class AppUndoStack {
  /** One undoable (or not) action. Undo and redo run on a background thread by the caller. */
  public record Entry(String name, boolean undoable, Step undo, Step redo) {}

  /** A step that may fail (e.g. "Changed by someone else since"). */
  @FunctionalInterface
  public interface Step {
    void run() throws Exception;
  }

  /** The session's stack (the main window's Edit → Undo). */
  public static final AppUndoStack SESSION = new AppUndoStack();

  private static final int LIMIT = 20;
  private final Deque<Entry> undo = new ArrayDeque<>();
  private final Deque<Entry> redo = new ArrayDeque<>();

  public synchronized void push(Entry e) {
    undo.push(e);
    while (undo.size() > LIMIT) {
      undo.removeLast();
    }
    redo.clear();
  }

  /** A side-effect action that can't be undone ("Can't Undo Status Change"). */
  public void pushNotUndoable(String name) {
    push(new Entry(name, false, null, null));
  }

  public synchronized Entry peekUndo() {
    return undo.peek();
  }

  public synchronized Entry peekRedo() {
    return redo.peek();
  }

  public synchronized boolean canUndo() {
    return !undo.isEmpty() && undo.peek().undoable();
  }

  public synchronized boolean canRedo() {
    return !redo.isEmpty();
  }

  /** Takes the entry to undo off the stack (call {@link #undone} when it worked). */
  public synchronized Entry popUndo() {
    return canUndo() ? undo.pop() : null;
  }

  public synchronized void undone(Entry e) {
    redo.push(e);
  }

  public synchronized Entry popRedo() {
    return redo.isEmpty() ? null : redo.pop();
  }

  public synchronized void redone(Entry e) {
    undo.push(e);
  }

  /** Menu names: "Undo Move", "Can't Undo Status Change", or {@code null} when empty. */
  public synchronized String undoName() {
    Entry e = undo.peek();
    if (e == null) {
      return null;
    }
    return (e.undoable() ? "Undo " : "Can't Undo ") + e.name();
  }

  public synchronized String redoName() {
    Entry e = redo.peek();
    return e == null ? null : "Redo " + e.name();
  }
}
