package dev.homelabinv.desktop.screens;

import dev.homelabinv.desktop.frame.Screen;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingConstants;

/** A screen that a later build phase fills in. */
public final class PlaceholderScreen implements Screen {
  private final String id;
  private final String title;
  private final JLabel label;

  public PlaceholderScreen(String id, String title) {
    this.id = id;
    this.title = title;
    this.label = new JLabel(title, SwingConstants.CENTER);
    label.setEnabled(false);
  }

  @Override
  public String id() {
    return id;
  }

  @Override
  public String title() {
    return title;
  }

  @Override
  public JComponent component() {
    return label;
  }

  @Override
  public void open(Object arg) {}

  @Override
  public void refresh() {}
}
