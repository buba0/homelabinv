package dev.homelabinv.desktop.actions;

import dev.homelabinv.desktop.text.TextEditSupport;
import java.awt.Component;
import java.awt.event.ActionEvent;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.Action;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTable;
import javax.swing.JTree;
import javax.swing.TransferHandler;
import javax.swing.text.DefaultEditorKit;
import javax.swing.text.JTextComponent;

/**
 * SPEC-MENUS 5.2: Edit menu commands that run the focused component's own action, with that
 * component as the event source (Swing's clipboard actions take their target from it). Works the
 * same in dialogs, because it uses the current focus owner.
 */
public final class FocusRoutedAction {
  /** What an Edit command does. */
  public enum Kind {
    CUT,
    COPY,
    PASTE,
    SELECT_ALL,
    UNDO,
    REDO
  }

  private FocusRoutedAction() {}

  /** The action name in the focused component's ActionMap. */
  static Object actionName(JComponent c, Kind k) {
    boolean text = c instanceof JTextComponent;
    return switch (k) {
      case CUT ->
          text ? DefaultEditorKit.cutAction : TransferHandler.getCutAction().getValue(Action.NAME);
      case COPY ->
          text
              ? DefaultEditorKit.copyAction
              : TransferHandler.getCopyAction().getValue(Action.NAME);
      case PASTE ->
          text
              ? DefaultEditorKit.pasteAction
              : TransferHandler.getPasteAction().getValue(Action.NAME);
      case SELECT_ALL -> text ? DefaultEditorKit.selectAllAction : "selectAll";
      case UNDO -> TextEditSupport.UNDO_ACTION;
      case REDO -> TextEditSupport.REDO_ACTION;
    };
  }

  /** The focused component's action for {@code k}, or {@code null}. */
  static Action target(Component owner, Kind k) {
    if (!(owner instanceof JComponent c)) {
      return null;
    }
    if (owner instanceof JTextComponent t) {
      TextEditSupport.attach(t);
    }
    return c.getActionMap().get(actionName(c, k));
  }

  /** Enabled when the focused component can do {@code k}. */
  public static Predicate<UiContext> enabled(Kind k) {
    return ui -> {
      Component f = ui.focus();
      Action a = target(f, k);
      if (a == null) {
        return false;
      }
      if (f instanceof JTextComponent t) {
        boolean editable = t.isEditable() && t.isEnabled();
        return switch (k) {
          case CUT, PASTE ->
              editable && !(k == Kind.CUT && t instanceof javax.swing.JPasswordField);
          case COPY -> !(t instanceof javax.swing.JPasswordField);
          case UNDO, REDO -> a.isEnabled();
          case SELECT_ALL -> true;
        };
      }
      if (k == Kind.UNDO || k == Kind.REDO) {
        return false;
      }
      return f instanceof JTable || f instanceof JList || f instanceof JTree;
    };
  }

  /** Runs the focused component's own action for {@code k}. */
  public static Consumer<UiContext> run(Kind k) {
    return ui -> {
      Component f = ui.focus();
      Action a = target(f, k);
      if (a != null && a.isEnabled()) {
        a.actionPerformed(
            new ActionEvent(
                f, ActionEvent.ACTION_PERFORMED, String.valueOf(actionName((JComponent) f, k))));
      }
    };
  }

  /** Undo/redo of the focused text component, for the Edit menu's dynamic name. */
  public static String undoName(UiContext ui, boolean undo) {
    if (ui.focus() instanceof JTextComponent t) {
      TextEditSupport.Undo u = TextEditSupport.undo(t);
      if (u != null && (undo ? u.canUndo() : u.canRedo())) {
        return undo ? u.getUndoPresentationName() : u.getRedoPresentationName();
      }
    }
    return null;
  }
}
