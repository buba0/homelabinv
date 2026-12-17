package dev.homelabinv.desktop.ui;

/** Test access to {@link FieldHelp}'s package-private helpers. */
public final class FieldHelpProbe {
  private FieldHelpProbe() {}

  public static boolean isField(javax.swing.JComponent c) {
    return FieldHelp.isField(c);
  }

  public static String labelOf(javax.swing.JComponent c) {
    return FieldHelp.labelOf(c);
  }
}
