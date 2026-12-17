package dev.homelabinv.desktop.components;

import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTable;
import javax.swing.KeyStroke;

/**
 * Context menus (SPEC-MENUS 7): right-clicking an unselected row first selects only that row,
 * right-clicking inside the selection keeps it; Shift+F10 and the Menu key open the menu at the
 * selected row. The menu is built fresh each time, so enabled states are current.
 */
public final class Popups {
  private Popups() {}

  /** Installs a context menu built by {@code build} (null = no menu here). */
  public static void install(JComponent c, Supplier<JPopupMenu> build) {
    c.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent e) {
            maybe(e);
          }

          @Override
          public void mouseReleased(MouseEvent e) {
            maybe(e);
          }

          private void maybe(MouseEvent e) {
            if (!e.isPopupTrigger()) {
              return;
            }
            selectUnder(c, e);
            JPopupMenu m = build.get();
            if (m != null) {
              m.show(c, e.getX(), e.getY());
            }
          }
        });
    c.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke("shift F10"), "hlinv.popup");
    c.getInputMap(JComponent.WHEN_FOCUSED)
        .put(KeyStroke.getKeyStroke("CONTEXT_MENU"), "hlinv.popup");
    c.getActionMap()
        .put(
            "hlinv.popup",
            new javax.swing.AbstractAction() {
              private static final long serialVersionUID = 1L;

              @Override
              public void actionPerformed(java.awt.event.ActionEvent e) {
                JPopupMenu m = build.get();
                if (m == null) {
                  return;
                }
                java.awt.Rectangle r = new java.awt.Rectangle(8, 8, 0, 0);
                if (c instanceof JList<?> l && l.getSelectedIndex() >= 0) {
                  r = l.getCellBounds(l.getSelectedIndex(), l.getSelectedIndex());
                } else if (c instanceof JTable t && t.getSelectedRow() >= 0) {
                  r = t.getCellRect(t.getSelectedRow(), 0, true);
                }
                m.show(c, r.x + 8, r.y + r.height);
              }
            });
  }

  /** SPEC-MENUS 7: right-click on an unselected row selects only it. */
  public static void selectUnder(JComponent c, MouseEvent e) {
    if (c instanceof JList<?> l) {
      int i = l.locationToIndex(e.getPoint());
      if (i >= 0 && l.getCellBounds(i, i).contains(e.getPoint()) && !l.isSelectedIndex(i)) {
        l.setSelectedIndex(i);
      }
    } else if (c instanceof JTable t) {
      int r = t.rowAtPoint(e.getPoint());
      if (r >= 0 && !t.isRowSelected(r)) {
        t.setRowSelectionInterval(r, r);
      }
    }
    c.requestFocusInWindow();
  }

  /** A menu item running {@code r}. */
  public static JMenuItem item(String text, boolean enabled, Runnable r) {
    JMenuItem it = new JMenuItem(text);
    it.setEnabled(enabled);
    it.addActionListener(e -> r.run());
    return it;
  }

  /** Puts plain text on the clipboard. */
  public static void copy(String text) {
    Toolkit.getDefaultToolkit()
        .getSystemClipboard()
        .setContents(new StringSelection(text == null ? "" : text), null);
  }
}
