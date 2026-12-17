package dev.homelabinv.desktop.ui;

import java.util.LinkedHashMap;
import java.util.Map;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import net.miginfocom.swing.MigLayout;

/**
 * Builds a form the same way everywhere (FIXES F-18a): labels right-aligned in a fixed column,
 * fields growing, an optional hint under a field, an error line per field shown in red, and section
 * headings with 24 px above them.
 */
public final class FormBuilder {
  private final JPanel panel = new JPanel(new MigLayout(Ui.formLayout(), Ui.formColumns()));
  private final Map<JComponent, JLabel> errors = new LinkedHashMap<>();

  public FormBuilder() {
    panel.setOpaque(false);
  }

  /** A labelled field; a label ending in " *" marks it required. */
  public <T extends JComponent> T field(String label, T field) {
    return field(label, field, null);
  }

  public <T extends JComponent> T field(String label, T field, String hint) {
    JLabel l = new JLabel(label);
    l.setLabelFor(field);
    panel.add(l, "top, gaptop 4");
    panel.add(field);
    if (hint != null) {
      panel.add(new JLabel(""));
      panel.add(Ui.secondaryLabel(hint));
    }
    JLabel err = new JLabel();
    err.setForeground(Tokens.DANGER.color());
    err.setFont(Ui.secondary());
    err.setVisible(false);
    panel.add(new JLabel(""), "hidemode 3");
    panel.add(err, "hidemode 3");
    errors.put(field, err);
    return field;
  }

  /** A full-width row without a label (a check box, a note). */
  public <T extends JComponent> T row(T c) {
    panel.add(new JLabel(""));
    panel.add(c);
    return c;
  }

  public void section(String title) {
    panel.add(Ui.headingLabel(title), "span 2, " + Ui.sectionGap());
  }

  /** Shows {@code message} under the field (null clears it) and tints its border. */
  public void error(JComponent field, String message) {
    JLabel err = errors.get(field);
    if (err == null) {
      return;
    }
    boolean on = message != null && !message.isBlank();
    err.setText(on ? message : "");
    err.setVisible(on);
    field.putClientProperty("JComponent.outline", on ? "error" : null);
    panel.revalidate();
  }

  public void clearErrors() {
    errors.keySet().forEach(f -> error(f, null));
  }

  public boolean hasErrors() {
    return errors.values().stream().anyMatch(JLabel::isVisible);
  }

  public String errorOf(JComponent field) {
    JLabel l = errors.get(field);
    return l == null || !l.isVisible() ? null : l.getText();
  }

  public JPanel panel() {
    return panel;
  }
}
