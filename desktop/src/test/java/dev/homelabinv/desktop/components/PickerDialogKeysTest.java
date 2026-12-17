package dev.homelabinv.desktop.components;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.awt.event.KeyEvent;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JPanel;
import org.assertj.swing.core.BasicRobot;
import org.assertj.swing.core.Robot;
import org.assertj.swing.edt.GuiActionRunner;
import org.assertj.swing.fixture.DialogFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** FIXES F-05: in a real dialog, Esc closes the suggestion list first, then the dialog. */
class PickerDialogKeysTest {
  Robot robot;

  @AfterEach
  void tearDown() {
    if (robot != null) {
      robot.cleanUp();
    }
  }

  @Test
  void escClosesTheListThenTheDialog() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display");
    dev.homelabinv.desktop.actions.DialogKeys.install();
    robot = BasicRobot.robotWithNewAwtHierarchy();
    JDialog d =
        GuiActionRunner.execute(
            () -> {
              JDialog x = new JDialog((java.awt.Frame) null, "Picker keys", true);
              x.setName("pickerKeys");
              Picker<PickerTest.Thing> p = new Picker<>("keys", PickerTest.spec());
              JPanel c = new JPanel();
              c.add(p);
              JButton ok = new JButton("OK");
              c.add(ok);
              x.getRootPane().setDefaultButton(ok);
              x.getRootPane()
                  .registerKeyboardAction(
                      e -> x.dispose(),
                      javax.swing.KeyStroke.getKeyStroke("ESCAPE"),
                      JPanel.WHEN_IN_FOCUSED_WINDOW);
              x.setContentPane(c);
              x.pack();
              x.setLocationRelativeTo(null);
              return x;
            });
    DialogFixture f = new DialogFixture(robot, d);
    f.show();
    f.textBox("keysPick").focus();
    f.textBox("keysPick").enterText("disk");
    @SuppressWarnings("unchecked")
    Picker<PickerTest.Thing> p = (Picker<PickerTest.Thing>) f.panel("keysPicker").target();
    long end = System.currentTimeMillis() + 5000;
    while (!GuiActionRunner.execute(p::popupShowing) && System.currentTimeMillis() < end) {
      Thread.sleep(50);
    }
    assertThat(GuiActionRunner.execute(p::popupShowing)).isTrue();
    f.textBox("keysPick").pressAndReleaseKeys(KeyEvent.VK_ESCAPE);
    assertThat(GuiActionRunner.execute(p::popupShowing)).isFalse();
    f.requireVisible();
    System.err.println(
        "FOCUS after first Esc: "
            + GuiActionRunner.execute(
                () ->
                    String.valueOf(
                        java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
                            .getFocusOwner())));
    f.textBox("keysPick").pressAndReleaseKeys(KeyEvent.VK_ESCAPE);
    f.requireNotVisible();
  }
}
