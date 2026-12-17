package dev.homelabinv.desktop.theme;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.homelabinv.desktop.ui.Tokens;
import java.awt.Color;
import java.awt.GraphicsEnvironment;
import javax.swing.BorderFactory;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.UIManager;
import javax.swing.border.LineBorder;
import org.assertj.swing.edt.GuiActionRunner;
import org.junit.jupiter.api.Test;

/** Theme, text size and UI scale change in the running app, without a restart. */
class LiveThemeTest {

  @Test
  void scaleMultipliesTheTextSize() {
    assertThat(LiveTheme.effectiveSize(13, "1.0")).isEqualTo(13);
    assertThat(LiveTheme.effectiveSize(13, "1.5")).isEqualTo(20);
    assertThat(LiveTheme.effectiveSize(14, "2.0")).isEqualTo(28);
    assertThat(LiveTheme.effectiveSize(13, "junk")).isEqualTo(13);
  }

  @Test
  void switchingThemeUpdatesOpenWindowsAndTokenColours() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "no display");
    try {
      Object[] r =
          GuiActionRunner.execute(
              () -> {
                LiveTheme.apply(NimbusTheme.Theme.LIGHT, 13);
                JFrame f = new JFrame("live");
                JPanel p = new JPanel();
                JLabel link = new JLabel("link");
                link.setForeground(Tokens.ACCENT.color());
                p.setBorder(BorderFactory.createLineBorder(Tokens.BORDER.color()));
                p.add(link);
                f.add(p);
                f.pack();
                f.setVisible(true);
                boolean lightBefore = !Tokens.dark();
                LiveTheme.apply(NimbusTheme.Theme.DARK, 16);
                Object[] out = {
                  lightBefore,
                  Tokens.dark(),
                  link.getForeground(),
                  ((LineBorder) p.getBorder()).getLineColor(),
                  UIManager.getFont("defaultFont").getSize(),
                  UIManager.getLookAndFeelDefaults().getColor("MenuItem[Enabled].textForeground")
                };
                LiveTheme.apply(NimbusTheme.Theme.LIGHT, 13);
                Object[] back = {Tokens.dark(), link.getForeground()};
                f.dispose();
                return new Object[] {out, back};
              });
      Object[] dark = (Object[]) r[0];
      Object[] light = (Object[]) r[1];
      assertThat(dark[0]).isEqualTo(true);
      assertThat(dark[1]).isEqualTo(true);
      assertThat(dark[2]).isEqualTo(Tokens.ACCENT.darkColor());
      assertThat(dark[3]).isEqualTo(Tokens.BORDER.darkColor());
      assertThat(dark[4]).isEqualTo(16);
      Color menu = (Color) dark[5];
      assertThat(menu.getRed() + menu.getGreen() + menu.getBlue()).isGreaterThan(3 * 180);
      assertThat(light[0]).isEqualTo(false);
      assertThat(light[1]).isEqualTo(Tokens.ACCENT.light());
    } finally {
      GuiActionRunner.execute(() -> LiveTheme.apply(NimbusTheme.Theme.LIGHT, 13));
    }
  }
}
