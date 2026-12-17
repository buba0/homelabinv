package dev.homelabinv.desktop.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.UIManager;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.Test;

/** Dialogs grow to fit their content so the buttons aren't below a scroll; dark menus are light. */
class DialogFitTest {

  @Test
  void aTooSmallDialogGrowsToItsContentWithinTheScreen() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display");
    int[] result =
        GuiActionRunner.execute(
            () -> {
              JDialog d = new JDialog((java.awt.Frame) null, "Fit");
              JPanel form = new JPanel();
              form.setPreferredSize(new Dimension(420, 600));
              JPanel root = new JPanel(new BorderLayout());
              root.add(new JScrollPane(form), BorderLayout.CENTER);
              root.add(new JButton("Save"), BorderLayout.SOUTH);
              d.setContentPane(root);
              d.setSize(300, 250); // a fixed default that was too small
              d.setLocation(50, 50);
              d.addNotify();
              DialogFit.fit(d);
              Rectangle area = DialogFit.workArea(d);
              Dimension pref = d.getPreferredSize();
              int[] r = {
                d.getWidth(),
                d.getHeight(),
                Math.min(pref.width, area.width),
                Math.min(pref.height, area.height),
                area.contains(d.getBounds()) ? 1 : 0
              };
              d.dispose();
              return r;
            });
    assertThat(result[0]).isEqualTo(result[2]);
    assertThat(result[1]).isEqualTo(result[3]);
    assertThat(result[4]).isEqualTo(1);
  }

  @Test
  void aBigEnoughDialogIsLeftAlone() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display");
    Dimension size =
        GuiActionRunner.execute(
            () -> {
              JDialog d = new JDialog((java.awt.Frame) null, "Fit");
              d.add(new JButton("OK"));
              d.setSize(500, 300);
              d.addNotify();
              DialogFit.fit(d);
              Dimension s = d.getSize();
              d.dispose();
              return s;
            });
    assertThat(size).isEqualTo(new Dimension(500, 300));
  }

  @Test
  void darkThemeMenuTextIsLight() throws Exception {
    // on the EDT: a GUI test before this one may still have Swing work in flight, and Nimbus
    // derives its colours as the defaults change
    Throwable[] failed = new Throwable[1];
    javax.swing.SwingUtilities.invokeAndWait(
        () -> {
          try {
            darkThemeMenuTextIsLightOnEdt();
          } catch (Throwable e) {
            failed[0] = e;
          }
        });
    if (failed[0] instanceof Error err) {
      throw err;
    }
    if (failed[0] instanceof Exception ex) {
      throw ex;
    }
  }

  private static void darkThemeMenuTextIsLightOnEdt() throws Exception {
    UIManager.setLookAndFeel("javax.swing.plaf.nimbus.NimbusLookAndFeel");
    try {
      dev.homelabinv.desktop.theme.NimbusTheme.apply(
          dev.homelabinv.desktop.theme.NimbusTheme.Theme.DARK, 13);
      for (String k :
          new String[] {
            "MenuBar:Menu[Enabled].textForeground",
            "Menu[Enabled].textForeground",
            "MenuItem[Enabled].textForeground",
            "CheckBoxMenuItem[Enabled].textForeground"
          }) {
        java.awt.Color c = UIManager.getLookAndFeelDefaults().getColor(k);
        assertThat(c.getRed() + c.getGreen() + c.getBlue()).as(k).isGreaterThan(3 * 180);
      }
      // the highlighted row of lists, tables and suggestion lists
      java.awt.Color list = new javax.swing.JList<String>().getSelectionForeground();
      java.awt.Color table = new javax.swing.JTable().getSelectionForeground();
      assertThat(list.getRed() + list.getGreen() + list.getBlue()).isGreaterThan(3 * 200);
      assertThat(table.getRed() + table.getGreen() + table.getBlue()).isGreaterThan(3 * 200);
    } finally {
      for (String k :
          new String[] {
            "control",
            "info",
            "nimbusBase",
            "nimbusBlueGrey",
            "nimbusLightBackground",
            "nimbusFocus",
            "nimbusSelectionBackground",
            "nimbusSelectedText",
            "text",
            "nimbusDisabledText"
          }) {
        UIManager.put(k, null);
      }
      UIManager.setLookAndFeel("javax.swing.plaf.nimbus.NimbusLookAndFeel");
    }
  }
}
