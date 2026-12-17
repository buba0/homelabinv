package dev.homelabinv.desktop.util;

import dev.homelabinv.desktop.ui.Ui;
import java.awt.Component;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.PrintWriter;
import java.io.StringWriter;
import javax.swing.JButton;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import net.miginfocom.swing.MigLayout;

/** Short message, a Details toggle with the stack trace, and a Copy button (SPEC 12.5). */
public final class ErrorDialog {
  private ErrorDialog() {}

  public static void show(Component parent, Throwable e) {
    if (dev.homelabinv.core.db.QueryCancel.isCancel(e)) {
      return; // a list query replaced by a newer one (FILTERS 8.6) is not an error
    }
    for (Throwable c = e; c != null; c = c.getCause()) {
      if (c instanceof dev.homelabinv.core.print.DymoNotFoundException d) {
        dev.homelabinv.desktop.dialogs.UsbDevices.notFound(parent, d); // FIXES B-01
        return;
      }
    }
    StringWriter sw = new StringWriter();
    e.printStackTrace(new PrintWriter(sw));
    JTextArea details = new JTextArea(sw.toString(), 14, 70);
    details.setEditable(false);
    JScrollPane scroll = new JScrollPane(details);
    scroll.setVisible(false);
    JToggleButton toggle = new JToggleButton("Details");
    JButton copy = new JButton("Copy");
    JPanel p = new JPanel(new MigLayout("insets 0, wrap 1", "[grow,fill]"));
    String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    // SPEC-MENUS 5.5: the message can be selected and copied
    dev.homelabinv.desktop.text.ValueArea text = new dev.homelabinv.desktop.text.ValueArea(msg);
    text.setColumns(42);
    p.add(text, "wmin " + Ui.px(300) + ", wmax " + Ui.px(520));
    JPanel buttons = new JPanel(new MigLayout("insets 0"));
    buttons.add(toggle);
    buttons.add(copy);
    p.add(buttons);
    p.add(scroll, "hidemode 3");
    toggle.addActionListener(
        a -> {
          scroll.setVisible(toggle.isSelected());
          javax.swing.SwingUtilities.getWindowAncestor(p).pack();
        });
    copy.addActionListener(
        a ->
            Toolkit.getDefaultToolkit()
                .getSystemClipboard()
                .setContents(new StringSelection(msg + "\n\n" + sw), null));
    JOptionPane.showMessageDialog(parent, p, "Error", JOptionPane.ERROR_MESSAGE);
  }
}
