package dev.homelabinv.desktop.text;

import dev.homelabinv.desktop.actions.Shortcuts;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.beans.PropertyChangeListener;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.InputMap;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPasswordField;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.event.UndoableEditEvent;
import javax.swing.text.AbstractDocument;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultEditorKit;
import javax.swing.text.Document;
import javax.swing.text.JTextComponent;
import javax.swing.text.Utilities;
import javax.swing.undo.CompoundEdit;
import javax.swing.undo.UndoManager;
import javax.swing.undo.UndoableEdit;

/**
 * SPEC-MENUS 5.3 and 7.1: undo/redo, the standard context menu and drag for every text component.
 * Installed once; each {@link JTextComponent} is set up the first time it gains focus (or when a
 * screen calls {@link #attach} itself).
 */
public final class TextEditSupport {
  /** Client property holding the component's {@link Undo}. */
  public static final String UNDO = "hlinv.undo";

  public static final String UNDO_ACTION = "undo";
  public static final String REDO_ACTION = "redo";

  private static boolean installed;

  private TextEditSupport() {}

  /** Watches focus so every text component gets set up on first focus. */
  public static synchronized void install() {
    if (installed) {
      return;
    }
    installed = true;
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .addPropertyChangeListener(
            "permanentFocusOwner",
            e -> {
              if (e.getNewValue() instanceof JTextComponent t) {
                attach(t);
              }
            });
  }

  /** The component's undo manager, or {@code null} before it was set up. */
  public static Undo undo(JTextComponent t) {
    return t.getClientProperty(UNDO) instanceof Undo u ? u : null;
  }

  /** After a form loads a record with {@code setText}, so undo can't empty the field again. */
  public static void resetUndo(JTextComponent t) {
    Undo u = undo(t);
    if (u != null) {
      u.discardAllEdits();
    }
  }

  /** Sets up {@code t} (idempotent). */
  public static void attach(JTextComponent t) {
    if (undo(t) != null) {
      return;
    }
    Undo u = new Undo();
    t.putClientProperty(UNDO, u);
    if (t.getDocument() != null) {
      t.getDocument().addUndoableEditListener(u);
    }
    PropertyChangeListener docChange =
        e -> {
          if (e.getOldValue() instanceof Document old) {
            old.removeUndoableEditListener(u);
          }
          if (e.getNewValue() instanceof Document now) {
            now.addUndoableEditListener(u);
          }
          u.discardAllEdits();
        };
    t.addPropertyChangeListener("document", docChange);
    t.getActionMap().put(UNDO_ACTION, new UndoAction(t, true));
    t.getActionMap().put(REDO_ACTION, new UndoAction(t, false));
    t.getActionMap().put(MacKeyBindings.DELETE_TO_LINE_START, new DeleteToLineStart());
    InputMap im = t.getInputMap(JComponent.WHEN_FOCUSED);
    for (KeyStroke ks : Shortcuts.all("edit.undo")) {
      im.put(ks, UNDO_ACTION);
    }
    for (KeyStroke ks : Shortcuts.all("edit.redo")) {
      im.put(ks, REDO_ACTION);
    }
    if (t.getComponentPopupMenu() == null) {
      t.setComponentPopupMenu(contextMenu(t));
    }
    if (!(t instanceof JPasswordField)) {
      t.setDragEnabled(true);
    }
  }

  /** The text context menu (SPEC-MENUS 7.1); password fields get only Paste and Select All. */
  static JPopupMenu contextMenu(JTextComponent t) {
    JPopupMenu m = new JPopupMenu();
    m.setName("textContextMenu");
    boolean password = t instanceof JPasswordField;
    JMenuItem undoItem = item("Undo", "edit.undo", t, UNDO_ACTION);
    JMenuItem redoItem = item("Redo", "edit.redo", t, REDO_ACTION);
    JMenuItem cut = item("Cut", "edit.cut", t, DefaultEditorKit.cutAction);
    JMenuItem copy = item("Copy", "edit.copy", t, DefaultEditorKit.copyAction);
    JMenuItem paste = item("Paste", "edit.paste", t, DefaultEditorKit.pasteAction);
    JMenuItem delete = new JMenuItem("Delete");
    delete.addActionListener(e -> t.replaceSelection(""));
    JMenuItem all = item("Select All", "edit.selectAll", t, DefaultEditorKit.selectAllAction);
    if (!password) {
      m.add(undoItem);
      m.add(redoItem);
      m.addSeparator();
      m.add(cut);
      m.add(copy);
    }
    m.add(paste);
    if (!password) {
      m.add(delete);
      m.addSeparator();
    }
    m.add(all);
    m.addPopupMenuListener(
        new PopupMenuListener() {
          @Override
          public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
            if (!t.isFocusOwner()) {
              t.requestFocusInWindow();
            }
            boolean editable = t.isEditable() && t.isEnabled();
            boolean selection = t.getSelectionStart() != t.getSelectionEnd();
            Undo u = undo(t);
            undoItem.setEnabled(editable && u != null && u.canUndo());
            redoItem.setEnabled(editable && u != null && u.canRedo());
            undoItem.setVisible(editable);
            redoItem.setVisible(editable);
            cut.setEnabled(editable && selection);
            copy.setEnabled(selection);
            paste.setEnabled(editable);
            delete.setEnabled(editable && selection);
            paste.setVisible(editable);
            delete.setVisible(editable);
          }

          @Override
          public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {}

          @Override
          public void popupMenuCanceled(PopupMenuEvent e) {}
        });
    return m;
  }

  private static JMenuItem item(String label, String shortcut, JTextComponent t, String action) {
    JMenuItem it = new JMenuItem(label);
    it.setAccelerator(Shortcuts.key(shortcut)); // shown only; the field's own keys do the work
    it.addActionListener(
        e -> {
          Action a = t.getActionMap().get(action);
          if (a != null) {
            a.actionPerformed(new ActionEvent(t, ActionEvent.ACTION_PERFORMED, action));
          }
        });
    return it;
  }

  /**
   * Undo manager that merges typed characters into one edit until a pause of a second, a space or a
   * caret jump, so one Undo removes a word (SPEC-MENUS 5.3 point 2).
   */
  public static final class Undo extends UndoManager {
    private static final long serialVersionUID = 1L;
    private static final long PAUSE_MS = 1000;
    private transient Typing typing;

    Undo() {
      setLimit(200);
    }

    @Override
    public synchronized void undoableEditHappened(UndoableEditEvent e) {
      UndoableEdit edit = e.getEdit();
      long now = System.currentTimeMillis();
      if (edit instanceof AbstractDocument.DefaultDocumentEvent d
          && d.getType() == javax.swing.event.DocumentEvent.EventType.INSERT
          && d.getLength() == 1) {
        boolean space = isSpace(d);
        if (typing != null
            && typing.isInProgress()
            && now - typing.last <= PAUSE_MS
            && d.getOffset() == typing.nextOffset
            && !space) {
          typing.addEdit(edit);
          typing.last = now;
          typing.nextOffset = d.getOffset() + 1;
          return;
        }
        endTyping();
        if (!space) {
          typing = new Typing(now, d.getOffset() + 1);
          typing.addEdit(edit);
          addEdit(typing);
          return;
        }
      } else {
        endTyping();
      }
      addEdit(edit);
    }

    private static boolean isSpace(AbstractDocument.DefaultDocumentEvent d) {
      try {
        String s = d.getDocument().getText(d.getOffset(), 1);
        return Character.isWhitespace(s.charAt(0));
      } catch (BadLocationException ex) {
        return false;
      }
    }

    private void endTyping() {
      if (typing != null) {
        typing.end();
        typing = null;
      }
    }

    @Override
    public synchronized void undo() {
      endTyping();
      super.undo();
    }

    @Override
    public synchronized void redo() {
      endTyping();
      super.redo();
    }

    @Override
    public synchronized boolean canUndo() {
      return typing != null && typing.isInProgress() ? true : super.canUndo();
    }

    @Override
    public synchronized void discardAllEdits() {
      endTyping();
      super.discardAllEdits();
    }
  }

  /** A run of typed characters. */
  static final class Typing extends CompoundEdit {
    private static final long serialVersionUID = 1L;
    long last;
    int nextOffset;

    Typing(long last, int nextOffset) {
      this.last = last;
      this.nextOffset = nextOffset;
    }

    @Override
    public String getPresentationName() {
      return "Typing";
    }

    @Override
    public String getUndoPresentationName() {
      return "Undo Typing";
    }

    @Override
    public String getRedoPresentationName() {
      return "Redo Typing";
    }
  }

  /** Undo or redo on one component; enabled when there is something to do. */
  static final class UndoAction extends AbstractAction {
    private static final long serialVersionUID = 1L;
    private final transient JTextComponent t;
    private final boolean undo;

    UndoAction(JTextComponent t, boolean undo) {
      super(undo ? "Undo" : "Redo");
      this.t = t;
      this.undo = undo;
    }

    @Override
    public boolean isEnabled() {
      Undo u = undo(t);
      return t.isEditable() && u != null && (undo ? u.canUndo() : u.canRedo());
    }

    @Override
    public void actionPerformed(ActionEvent e) {
      Undo u = undo(t);
      if (u == null || !t.isEditable()) {
        return;
      }
      try {
        if (undo && u.canUndo()) {
          u.undo();
        } else if (!undo && u.canRedo()) {
          u.redo();
        }
      } catch (javax.swing.undo.CannotUndoException | javax.swing.undo.CannotRedoException ex) {
        t.getToolkit().beep();
      }
    }
  }

  /** ⌘⌫ on the Mac: delete from the start of the line to the caret (or the selection). */
  static final class DeleteToLineStart extends AbstractAction {
    private static final long serialVersionUID = 1L;

    @Override
    public void actionPerformed(ActionEvent e) {
      if (!(e.getSource() instanceof JTextComponent t) || !t.isEditable()) {
        return;
      }
      if (t.getSelectionStart() != t.getSelectionEnd()) {
        t.replaceSelection("");
        return;
      }
      try {
        int caret = t.getCaretPosition();
        int start = Utilities.getRowStart(t, caret);
        if (start >= 0 && start < caret) {
          t.getDocument().remove(start, caret - start);
        }
      } catch (BadLocationException ex) {
        t.getToolkit().beep();
      }
    }
  }
}
