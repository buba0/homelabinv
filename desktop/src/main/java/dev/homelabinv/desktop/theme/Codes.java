package dev.homelabinv.desktop.theme;

import dev.homelabinv.core.i18n.Labels;
import java.awt.Component;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;

/**
 * Shows stored codes by their readable names (FIXES F-16) in combo boxes and tables: enum values
 * through {@link Labels#of(Enum)}, string codes of a given kind through {@link Labels#of(String,
 * String)}. The value itself stays the code.
 */
public final class Codes {
  private Codes() {}

  /** A combo of enum values shown by their readable names. */
  public static <E> JComboBox<E> combo(E[] values) {
    JComboBox<E> c = new JComboBox<>(values);
    labels(c);
    return c;
  }

  /** Combo of enum values. */
  public static void labels(JComboBox<?> combo) {
    labels(combo, null);
  }

  /** Combo of string codes of {@code kind} (or enum values when {@code kind} is null). */
  @SuppressWarnings({"unchecked", "rawtypes"})
  public static void labels(JComboBox<?> combo, String kind) {
    ((JComboBox) combo).setRenderer(list(kind));
  }

  public static DefaultListCellRenderer list(String kind) {
    return new DefaultListCellRenderer() {
      private static final long serialVersionUID = 1L;

      @Override
      public Component getListCellRendererComponent(
          JList<?> l, Object v, int i, boolean s, boolean f) {
        return super.getListCellRendererComponent(l, text(kind, v), i, s, f);
      }
    };
  }

  /** Table column of string codes of {@code kind}. */
  public static DefaultTableCellRenderer cell(String kind) {
    return new DefaultTableCellRenderer() {
      private static final long serialVersionUID = 1L;

      @Override
      public Component getTableCellRendererComponent(
          JTable t, Object v, boolean s, boolean f, int r, int c) {
        return super.getTableCellRendererComponent(t, text(kind, v), s, f, r, c);
      }
    };
  }

  /** The readable text for {@code v}: enum → name, code of {@code kind} → name, else as is. */
  public static Object text(String kind, Object v) {
    if (v instanceof Enum<?> e) {
      return Labels.of(e);
    }
    if (v instanceof dev.homelabinv.core.domain.Condition c) {
      return Labels.of(c); // FIXES F-03: from the conditions table
    }
    if (kind != null && v instanceof String s) {
      return s.isEmpty() ? "" : Labels.of(kind, s);
    }
    return v;
  }
}
