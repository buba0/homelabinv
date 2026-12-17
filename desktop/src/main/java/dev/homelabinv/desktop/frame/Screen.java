package dev.homelabinv.desktop.frame;

import javax.swing.JComponent;

/** A centre screen (SPEC 12.3). */
public interface Screen {
  /** Stable id used by the navigator, e.g. "items". */
  String id();

  JComponent component();

  /** Shows the screen for an argument (an item id, a location id, a filter, or null). */
  void open(Object arg);

  /** F5. */
  void refresh();

  /** Title for the window and history, e.g. "HL-000123 Dell R730". */
  default String title() {
    return id();
  }
}
