package dev.homelabinv.desktop.components;

import dev.homelabinv.desktop.ui.Icons;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.JTextComponent;

/**
 * "Clear filters" buttons: one click puts every filter of a screen back to "show everything". The
 * button shows only while some filter is set.
 */
public final class ClearFilters {
  private ClearFilters() {}

  /** A "✕ Clear filters" button that runs {@code clear}. */
  public static JButton button(String name, Runnable clear) {
    JButton b = new JButton("Clear filters", Icons.get("close", 12));
    b.setName(name);
    b.setToolTipText("Remove all filters and show everything");
    b.addActionListener(e -> clear.run());
    return b;
  }

  /** A small ✕ button for a single filter field. */
  public static JButton icon(String name, Runnable clear) {
    JButton b = new JButton(Icons.get("close", 12));
    b.setName(name);
    b.setToolTipText("Clear the filter");
    b.getAccessibleContext().setAccessibleName("Clear the filter");
    b.setFocusable(false);
    b.addActionListener(e -> clear.run());
    return b;
  }

  /**
   * Shows {@code b} only while {@code active} is true, checked whenever a watched field changes.
   */
  public static void showWhen(JButton b, BooleanSupplier active, JComponent... watched) {
    Runnable update =
        () ->
            SwingUtilities.invokeLater(
                () -> {
                  boolean on = active.getAsBoolean();
                  if (b.isVisible() != on) {
                    b.setVisible(on);
                    if (b.getParent() != null) {
                      b.getParent().revalidate();
                      b.getParent().repaint();
                    }
                  }
                });
    for (JComponent c : watched) {
      if (c instanceof JTextComponent t) {
        t.getDocument()
            .addDocumentListener(
                new DocumentListener() {
                  @Override
                  public void insertUpdate(DocumentEvent e) {
                    update.run();
                  }

                  @Override
                  public void removeUpdate(DocumentEvent e) {
                    update.run();
                  }

                  @Override
                  public void changedUpdate(DocumentEvent e) {}
                });
      } else if (c instanceof JComboBox<?> box) {
        box.addActionListener(e -> update.run());
      } else if (c instanceof AbstractButton ab) {
        ab.addItemListener(e -> update.run());
      }
    }
    b.setVisible(active.getAsBoolean());
  }
}
