package dev.homelabinv.desktop.text;

import dev.homelabinv.desktop.actions.Shortcuts;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.net.URI;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTextField;
import javax.swing.Painter;
import javax.swing.UIDefaults;
import javax.swing.text.JTextComponent;

/**
 * A read-only value that can be selected and copied (SPEC-MENUS 5.5): asset tag, serial, MAC, IP,
 * hostname, location code. Looks like a label. It takes focus from the mouse, never from Tab: it is
 * focusable only from a mouse press until it loses focus again.
 */
public final class ValueField extends JTextField {
  private static final long serialVersionUID = 1L;

  /** Where "Search for This" sends the value (set by the main window). */
  public static volatile Consumer<String> searchHandler;

  /** Client property: a {@code Supplier<JMenuItem>} added at the end of the value menu. */
  public static final String EXTRA_MENU = "hlinv.extraMenu";

  private static final Pattern OPENABLE =
      Pattern.compile("(?i)^(https?://\\S+|\\d{1,3}(\\.\\d{1,3}){3}|[a-z0-9-]+(\\.[a-z0-9-]+)+)$");

  public ValueField() {
    this("");
  }

  public ValueField(String text) {
    super(text == null ? "" : text);
    setEditable(false);
    setBorder(BorderFactory.createEmptyBorder());
    setOpaque(false);
    setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
    noNimbusBackground(this, "TextField");
    setFocusable(false);
    addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent e) {
            if (!isFocusable()) {
              setFocusable(true);
              requestFocusInWindow();
            }
          }
        });
    addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent e) {
            if (!e.isTemporary()) {
              select(0, 0);
              setFocusable(false);
            }
          }
        });
    setComponentPopupMenu(valueMenu(this));
  }

  @Override
  public void setText(String t) {
    super.setText(t == null ? "" : t);
    setCaretPosition(0);
  }

  /** Turns off Nimbus's field background and border painters for one component. */
  static void noNimbusBackground(JComponent c, String prefix) {
    UIDefaults o = new UIDefaults();
    Painter<JComponent> none = (g, comp, w, h) -> {};
    // a text area outside a scroll pane uses the combined "+NotInScrollPane" states (F-18b)
    for (String state :
        new String[] {
          "Enabled",
          "Focused",
          "Disabled",
          "NotInScrollPane",
          "Enabled+NotInScrollPane",
          "Focused+NotInScrollPane",
          "Disabled+NotInScrollPane",
          "Selected"
        }) {
      o.put(prefix + "[" + state + "].backgroundPainter", none);
      o.put(prefix + "[" + state + "].borderPainter", none);
    }
    c.putClientProperty("Nimbus.Overrides", o);
    c.putClientProperty("Nimbus.Overrides.InheritDefaults", true);
  }

  /** SPEC-MENUS 7.2: Copy, Select All, Open (IPs, hostnames, URLs), Search for This. */
  static JPopupMenu valueMenu(JTextComponent t) {
    JPopupMenu m = new JPopupMenu();
    m.setName("valueContextMenu");
    JMenuItem copy = new JMenuItem("Copy");
    copy.setAccelerator(Shortcuts.key("edit.copy"));
    copy.addActionListener(e -> copyValue(t));
    JMenuItem all = new JMenuItem("Select All");
    all.setAccelerator(Shortcuts.key("edit.selectAll"));
    all.addActionListener(
        e -> {
          t.requestFocusInWindow();
          t.selectAll();
        });
    JMenuItem open = new JMenuItem("Open");
    open.addActionListener(e -> open(t.getText().trim()));
    JMenuItem search = new JMenuItem("Search for This");
    search.addActionListener(
        e -> {
          Consumer<String> h = searchHandler;
          String v = selectedOrAll(t);
          if (h != null && !v.isBlank()) {
            h.accept(v);
          }
        });
    m.add(copy);
    m.add(all);
    m.addSeparator();
    m.add(open);
    m.add(search);
    m.addPopupMenuListener(
        new javax.swing.event.PopupMenuListener() {
          @Override
          public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) {
            // FIXES F-13: a field may add a submenu (the item title's Copy Special ▸)
            for (java.awt.Component c : m.getComponents()) {
              if ("extra".equals(c.getName())) {
                m.remove(c);
              }
            }
            if (t.getClientProperty(EXTRA_MENU) instanceof java.util.function.Supplier<?> sup
                && sup.get() instanceof JMenuItem extra) {
              JPopupMenu.Separator sep = new JPopupMenu.Separator();
              sep.setName("extra");
              extra.setName("extra");
              m.add(sep);
              m.add(extra);
            }
            String v = t.getText().trim();
            copy.setEnabled(!v.isEmpty());
            open.setVisible(OPENABLE.matcher(v).matches());
            search.setEnabled(!v.isEmpty() && searchHandler != null);
          }

          @Override
          public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) {}

          @Override
          public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) {}
        });
    return m;
  }

  /** The selection, or the whole value when nothing is selected. */
  static String selectedOrAll(JTextComponent t) {
    String s = t.getSelectedText();
    return s == null || s.isEmpty() ? t.getText() : s;
  }

  static void copyValue(JTextComponent t) {
    String v = selectedOrAll(t);
    if (!v.isEmpty()) {
      Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(v), null);
    }
  }

  static void open(String v) {
    if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
      return;
    }
    try {
      Desktop.getDesktop().browse(URI.create(v.matches("(?i)^https?://.*") ? v : "http://" + v));
    } catch (java.io.IOException | IllegalArgumentException e) {
      Toolkit.getDefaultToolkit().beep();
    }
  }
}
