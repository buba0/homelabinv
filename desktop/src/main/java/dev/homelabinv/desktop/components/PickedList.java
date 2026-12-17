package dev.homelabinv.desktop.components;

import dev.homelabinv.desktop.ui.Icons;
import dev.homelabinv.desktop.ui.Ui;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import net.miginfocom.swing.MigLayout;

/**
 * Several values from one picker (FIXES F-05): each pick is added to a list below it, with ✕ to
 * remove and, when asked, a quantity (parts used). The picker clears after each pick, so a scanner
 * can add items one after another.
 */
public final class PickedList<T> extends JPanel {
  private static final long serialVersionUID = 1L;

  private final Picker<T> picker;
  private final Function<T, UUID> id;
  private final Function<T, String> label;
  private final boolean quantities;
  private final JPanel rows =
      new JPanel(new MigLayout("insets 0, wrap 3, gap 4 2", "[grow,fill][][]"));
  private final Map<UUID, T> values = new LinkedHashMap<>();
  private final Map<UUID, JSpinner> qty = new LinkedHashMap<>();

  public PickedList(
      Picker<T> picker, Function<T, UUID> id, Function<T, String> label, boolean quantities) {
    super(new MigLayout("insets 0, wrap 1, hidemode 3", "[grow,fill]"));
    this.picker = picker;
    this.id = id;
    this.label = label;
    this.quantities = quantities;
    setOpaque(false);
    rows.setOpaque(false);
    setName(picker.getName() + "List");
    rows.setName(picker.getName() + "Rows");
    add(picker);
    add(rows);
    rows.setVisible(false);
    picker.onChange(
        v -> {
          if (v != null) {
            addValue(v);
            picker.setValue(null); // ready for the next pick or scan
          }
        });
  }

  public Picker<T> picker() {
    return picker;
  }

  /** Adds {@code v} (once; a second pick of the same value adds 1 to its quantity). */
  public void addValue(T v) {
    UUID k = id.apply(v);
    if (values.containsKey(k)) {
      JSpinner s = qty.get(k);
      if (s != null) {
        s.setValue(((BigDecimal) s.getValue()).add(BigDecimal.ONE));
      }
      return;
    }
    values.put(k, v);
    JLabel l = new JLabel(label.apply(v));
    l.setName("picked:" + label.apply(v));
    rows.add(l);
    if (quantities) {
      JSpinner s =
          new JSpinner(
              new SpinnerNumberModel(
                  BigDecimal.ONE, new BigDecimal("0.001"), null, BigDecimal.ONE));
      Ui.named(s, "Quantity of " + label.apply(v));
      qty.put(k, s);
      rows.add(s, Ui.w(80));
    } else {
      rows.add(new JLabel(""));
    }
    JButton x = Ui.named(new JButton(Icons.get("close", 12)), "Remove " + label.apply(v));
    x.addActionListener(
        e -> {
          Map<UUID, BigDecimal> q = quantities();
          q.remove(k);
          values.remove(k);
          rebuild(q);
        });
    rows.add(x);
    rows.setVisible(true);
    revalidateWindow();
  }

  private void rebuild(Map<UUID, BigDecimal> q) {
    List<T> keep = new ArrayList<>(values.values());
    values.clear();
    qty.clear();
    rows.removeAll();
    rows.setVisible(false);
    for (T t : keep) {
      addValue(t);
      JSpinner s = qty.get(id.apply(t));
      if (s != null && q.containsKey(id.apply(t))) {
        s.setValue(q.get(id.apply(t)));
      }
    }
    revalidateWindow();
  }

  private void revalidateWindow() {
    revalidate();
    repaint();
    java.awt.Window w = javax.swing.SwingUtilities.getWindowAncestor(this);
    if (w != null && w.isShowing()) {
      w.pack();
    }
  }

  public List<T> values() {
    return List.copyOf(values.values());
  }

  /** Quantity per value id (1 when this list has no quantities). */
  public Map<UUID, BigDecimal> quantities() {
    Map<UUID, BigDecimal> out = new LinkedHashMap<>();
    for (UUID k : values.keySet()) {
      JSpinner s = qty.get(k);
      out.put(k, s == null ? BigDecimal.ONE : (BigDecimal) s.getValue());
    }
    return out;
  }

  /** For Save: typed text left in the picker must match (it is then added). */
  public boolean resolveTyped() {
    return picker.resolveTyped(); // a match is added by the change listener
  }
}
