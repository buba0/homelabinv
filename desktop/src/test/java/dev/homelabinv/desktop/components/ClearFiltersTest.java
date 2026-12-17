package dev.homelabinv.desktop.components;

import static org.assertj.core.api.Assertions.assertThat;

import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/** "Clear filters" shows only while a filter is set and puts every filter back. */
class ClearFiltersTest {

  @Test
  void showsWhileAFilterIsSetAndClearsThemAll() throws Exception {
    JTextField vendor = new JTextField();
    JCheckBox open = new JCheckBox("Not received");
    JComboBox<String> action = new JComboBox<>(new String[] {"", "move"});
    int[] refreshed = {0};
    JButton[] b = {null};
    SwingUtilities.invokeAndWait(
        () -> {
          b[0] =
              ClearFilters.button(
                  "clear",
                  () -> {
                    vendor.setText("");
                    open.setSelected(false);
                    action.setSelectedIndex(0);
                    refreshed[0]++;
                  });
          ClearFilters.showWhen(
              b[0],
              () ->
                  !vendor.getText().isBlank() || open.isSelected() || action.getSelectedIndex() > 0,
              vendor,
              open,
              action);
        });
    assertThat(b[0].isVisible()).isFalse();
    SwingUtilities.invokeAndWait(() -> vendor.setText("Amazon"));
    SwingUtilities.invokeAndWait(() -> {});
    assertThat(b[0].isVisible()).isTrue();
    SwingUtilities.invokeAndWait(
        () -> {
          vendor.setText("");
          open.setSelected(true);
        });
    SwingUtilities.invokeAndWait(() -> {});
    assertThat(b[0].isVisible()).isTrue();
    SwingUtilities.invokeAndWait(() -> action.setSelectedIndex(1));
    SwingUtilities.invokeAndWait(() -> b[0].doClick());
    SwingUtilities.invokeAndWait(() -> {});
    assertThat(vendor.getText()).isEmpty();
    assertThat(open.isSelected()).isFalse();
    assertThat(action.getSelectedIndex()).isZero();
    assertThat(refreshed[0]).isEqualTo(1);
    assertThat(b[0].isVisible()).isFalse();
  }
}
