package dev.homelabinv.desktop.ui;

import dev.homelabinv.desktop.actions.Shortcuts;
import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import javax.swing.Action;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import net.miginfocom.swing.MigLayout;

/**
 * Buttons (FIXES F-18a): one primary (filled accent) per view, destructive ones red and set apart,
 * and dialog buttons in the platform's order: on the Mac Cancel sits left of the default button, on
 * Windows and Linux the default (OK) comes first.
 */
public final class Buttons {
  private Buttons() {}

  public static JButton primary(String text) {
    return style(new JButton(text));
  }

  public static JButton primary(Action a) {
    return style(new JButton(a));
  }

  private static JButton style(JButton b) {
    b.putClientProperty("hlinv.primary", true);
    // Nimbus: tint the button with the accent colour
    javax.swing.UIDefaults o = new javax.swing.UIDefaults();
    o.put("Button.background", Tokens.ACCENT.color());
    o.put("Button.textForeground", Color.WHITE);
    o.put("Button[Enabled].textForeground", Color.WHITE);
    o.put("Button[Focused].textForeground", Color.WHITE);
    o.put("Button[MouseOver].textForeground", Color.WHITE);
    o.put("Button[Pressed].textForeground", Color.WHITE);
    o.put("Button[Default].textForeground", Color.WHITE);
    o.put("Button[Default+Focused].textForeground", Color.WHITE);
    o.put("Button[Default+MouseOver].textForeground", Color.WHITE);
    o.put("Button[Default+Pressed].textForeground", Color.WHITE);
    b.putClientProperty("Nimbus.Overrides", o);
    b.putClientProperty("Nimbus.Overrides.InheritDefaults", true);
    b.setForeground(Color.WHITE);
    return b;
  }

  /** A destructive button: red text, placed away from the default button by {@link #bar}. */
  public static JButton danger(String text) {
    JButton b = new JButton(text);
    b.putClientProperty("hlinv.danger", true);
    b.setForeground(Tokens.DANGER.color());
    return b;
  }

  /**
   * The dialog's button row in platform order. {@code ok} becomes the default button (Enter),
   * {@code cancel} answers Esc (via DialogKeys). {@code extra} buttons go on the left, a
   * destructive one first.
   */
  public static JPanel bar(JRootPane root, JButton ok, JButton cancel, JButton... extra) {
    JPanel p = new JPanel(new MigLayout("insets 0, gap " + Ui.S8, "[]push[][]"));
    p.setOpaque(false);
    List<JComponent> left = new ArrayList<>(List.of(extra));
    JPanel l = new JPanel(new MigLayout("insets 0, gap " + Ui.S8));
    l.setOpaque(false);
    left.forEach(l::add);
    p.add(l);
    if (Shortcuts.mac()) {
      if (cancel != null) {
        p.add(cancel);
      }
      if (ok != null) {
        p.add(ok);
      }
    } else {
      if (ok != null) {
        p.add(ok);
      }
      if (cancel != null) {
        p.add(cancel);
      }
    }
    if (root != null && ok != null) {
      root.setDefaultButton(ok);
    }
    return p;
  }
}
