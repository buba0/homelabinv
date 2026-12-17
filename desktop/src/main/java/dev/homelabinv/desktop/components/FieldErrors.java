package dev.homelabinv.desktop.components;

import dev.homelabinv.core.error.ValidationException;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.border.Border;

/**
 * Inline validation (SPEC 12.4, 12.5): a red border on the field and the message under it. Fields
 * register under the service's field names (e.g. "serial_number", "custom.rpm").
 */
public final class FieldErrors {
  private final Map<String, JComponent> fields = new LinkedHashMap<>();
  private final Map<String, JLabel> labels = new LinkedHashMap<>();
  private final Map<String, Border> borders = new LinkedHashMap<>();

  /** Registers a field and returns the message label to place under it. */
  public JLabel register(String name, JComponent field) {
    fields.put(name, field);
    borders.put(name, field.getBorder());
    JLabel l = new JLabel(" ");
    l.setForeground(dev.homelabinv.desktop.ui.Tokens.DANGER.color());
    l.setFont(l.getFont().deriveFont(l.getFont().getSize2D() - 1f));
    l.setVisible(false);
    l.setName("error." + name);
    labels.put(name, l);
    return l;
  }

  public void clear() {
    fields.forEach(
        (k, f) -> {
          f.setBorder(borders.get(k));
          labels.get(k).setVisible(false);
        });
  }

  /** Shows the error next to its field; false when the field isn't on this form. */
  public boolean show(ValidationException e) {
    clear();
    String f = e.field();
    if (f == null) {
      return false;
    }
    JComponent c = fields.get(f);
    if (c == null && f.startsWith("custom")) {
      c = fields.get("custom");
      f = "custom";
    }
    if (c == null) {
      return false;
    }
    c.setBorder(
        BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(dev.homelabinv.desktop.ui.Tokens.DANGER.color(), 1),
            borders.get(f)));
    JLabel l = labels.get(f);
    l.setText(e.getMessage());
    l.setVisible(true);
    c.requestFocusInWindow();
    return true;
  }
}
