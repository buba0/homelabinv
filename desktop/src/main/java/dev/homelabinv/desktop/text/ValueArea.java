package dev.homelabinv.desktop.text;

import java.awt.Cursor;
import javax.swing.BorderFactory;
import javax.swing.JTextArea;
import javax.swing.UIManager;

/**
 * Several lines of read-only, selectable text (SPEC-MENUS 5.5), e.g. the message in the error
 * dialog. Wraps at word boundaries and looks like a label.
 */
public final class ValueArea extends JTextArea {
  private static final long serialVersionUID = 1L;

  public ValueArea(String text) {
    super(text == null ? "" : text);
    setEditable(false);
    setLineWrap(true);
    setWrapStyleWord(true);
    setOpaque(false);
    setBorder(BorderFactory.createEmptyBorder());
    setFont(UIManager.getFont("Label.font"));
    setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
    ValueField.noNimbusBackground(this, "TextArea");
    setComponentPopupMenu(ValueField.valueMenu(this));
    setCaretPosition(0);
  }
}
