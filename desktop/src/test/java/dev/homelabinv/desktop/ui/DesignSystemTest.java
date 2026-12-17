package dev.homelabinv.desktop.ui;

import static org.assertj.core.api.Assertions.assertThat;

import dev.homelabinv.desktop.actions.Shortcuts;
import dev.homelabinv.desktop.components.HTable;
import java.awt.Component;
import java.awt.image.BufferedImage;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.table.DefaultTableModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** FIXES F-18a: tokens, icons and the shared components. */
class DesignSystemTest {
  @AfterEach
  void reset() {
    Shortcuts.simulate(null);
  }

  @Test
  void everyIconDrawsSomethingAtEverySize() {
    for (String name : Icons.NAMES) {
      for (int size : new int[] {16, 20, 24}) {
        Icon i = Icons.get(name, size, java.awt.Color.BLACK);
        assertThat(i.getIconWidth()).isEqualTo(size);
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        var g = img.createGraphics();
        i.paintIcon(null, g, 0, 0);
        g.dispose();
        int painted = 0;
        for (int x = 0; x < size; x++) {
          for (int y = 0; y < size; y++) {
            if ((img.getRGB(x, y) >>> 24) > 0) {
              painted++;
            }
          }
        }
        assertThat(painted).as(name + " @" + size).isGreaterThan(size / 2);
      }
    }
  }

  @Test
  void everyTokenHasAColour() {
    for (Tokens t : Tokens.values()) {
      assertThat(t.color()).as(t.name()).isNotNull();
    }
  }

  @Test
  void dialogButtonsFollowThePlatformOrder() throws Exception {
    SwingUtilities.invokeAndWait(
        () -> {
          for (Shortcuts.Os os : new Shortcuts.Os[] {Shortcuts.Os.MAC, Shortcuts.Os.WINDOWS}) {
            Shortcuts.simulate(os);
            JButton ok = Buttons.primary("Save");
            JButton cancel = new JButton("Cancel");
            JPanel bar = Buttons.bar(null, ok, cancel, Buttons.danger("Delete"));
            int okAt = indexOf(bar, ok);
            int cancelAt = indexOf(bar, cancel);
            if (os == Shortcuts.Os.MAC) {
              assertThat(cancelAt).as("Mac: Cancel left of OK").isLessThan(okAt);
            } else {
              assertThat(okAt).as("Windows: OK first").isLessThan(cancelAt);
            }
          }
        });
  }

  private static int indexOf(JPanel p, Component c) {
    Component[] all = p.getComponents();
    for (int i = 0; i < all.length; i++) {
      if (all[i] == c) {
        return i;
      }
    }
    return -1;
  }

  @Test
  void formBuilderShowsAndClearsFieldErrors() throws Exception {
    SwingUtilities.invokeAndWait(
        () -> {
          FormBuilder f = new FormBuilder();
          JTextField name = f.field("Name *", new JTextField());
          f.section("Details");
          assertThat(f.hasErrors()).isFalse();
          f.error(name, "Give it a name.");
          assertThat(f.errorOf(name)).isEqualTo("Give it a name.");
          assertThat(f.hasErrors()).isTrue();
          f.clearErrors();
          assertThat(f.hasErrors()).isFalse();
          JLabel label = (JLabel) f.panel().getComponent(0);
          assertThat(label.getLabelFor()).isSameAs(name);
        });
  }

  @Test
  void badgeHidesAtZeroAndCapsAt99() throws Exception {
    SwingUtilities.invokeAndWait(
        () -> {
          Badge b = new Badge(Tokens.DANGER.color());
          assertThat(b.isVisible()).isFalse();
          b.setCount(3);
          assertThat(b.isVisible()).isTrue();
          b.setCount(250);
          assertThat(b.getToolTipText()).isEqualTo("250");
          b.setCount(0);
          assertThat(b.isVisible()).isFalse();
        });
  }

  @Test
  void inlineMessageHidesWhenEmpty() throws Exception {
    SwingUtilities.invokeAndWait(
        () -> {
          InlineMessage m = new InlineMessage(InlineMessage.Kind.ERROR, "Could not connect");
          assertThat(m.isVisible()).isTrue();
          m.setMessage(null);
          assertThat(m.isVisible()).isFalse();
        });
  }

  @Test
  void toastRemembersTheLastMessageEvenWithoutAWindow() {
    Toast.show(null, "Moved 3 items");
    assertThat(Toast.last()).isEqualTo("Moved 3 items");
  }

  @Test
  void tablesUseTheSharedLook() throws Exception {
    SwingUtilities.invokeAndWait(
        () -> {
          HTable t =
              new HTable(
                  new DefaultTableModel(new Object[][] {{"a", 12}}, new Object[] {"Name", "Qty"}) {
                    private static final long serialVersionUID = 1L;

                    @Override
                    public Class<?> getColumnClass(int c) {
                      return Object.class;
                    }
                  });
          t.installLook();
          assertThat(t.getRowHeight()).isGreaterThanOrEqualTo(HTable.defaultRowHeight());
          assertThat(t.getShowHorizontalLines()).isFalse();
          Component qty = t.prepareRenderer(t.getCellRenderer(0, 1), 0, 1);
          assertThat(((JLabel) qty).getHorizontalAlignment()).isEqualTo(JLabel.RIGHT);
          t.setEmptyText("No items here yet");
          assertThat(t.emptyText()).isEqualTo("No items here yet");
        });
  }

  private static double luminance(java.awt.Color c) {
    double[] v = {c.getRed() / 255.0, c.getGreen() / 255.0, c.getBlue() / 255.0};
    for (int i = 0; i < 3; i++) {
      v[i] = v[i] <= 0.03928 ? v[i] / 12.92 : Math.pow((v[i] + 0.055) / 1.055, 2.4);
    }
    return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2];
  }

  static double contrast(java.awt.Color a, java.awt.Color b) {
    double x = luminance(a);
    double y = luminance(b);
    return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
  }

  @Test
  void textContrastIsAtLeast45InBothThemes() {
    for (Tokens fg : new Tokens[] {Tokens.TEXT, Tokens.MUTED_TEXT, Tokens.DANGER, Tokens.WARNING}) {
      for (Tokens bg : new Tokens[] {Tokens.SURFACE, Tokens.SURFACE_ALT, Tokens.HOVER}) {
        assertThat(contrast(fg.light(), bg.light()))
            .as("light " + fg + " on " + bg)
            .isGreaterThanOrEqualTo(4.5);
        assertThat(contrast(fg.darkColor(), bg.darkColor()))
            .as("dark " + fg + " on " + bg)
            .isGreaterThanOrEqualTo(4.5);
      }
    }
  }

  @Test
  void appIconFilesAreWellFormed() throws Exception {
    java.io.ByteArrayOutputStream ico = new java.io.ByteArrayOutputStream();
    AppIcon.writeIco(ico);
    byte[] i = ico.toByteArray();
    assertThat(i[2]).isEqualTo((byte) 1);
    assertThat(i[4]).isEqualTo((byte) 8);
    java.io.ByteArrayOutputStream icns = new java.io.ByteArrayOutputStream();
    AppIcon.writeIcns(icns);
    byte[] n = icns.toByteArray();
    assertThat(new String(n, 0, 4, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("icns");
    assertThat(java.nio.ByteBuffer.wrap(n, 4, 4).getInt()).isEqualTo(n.length);
    assertThat(AppIcon.render(64).getRGB(32, 6) >>> 24).isEqualTo(255);
  }
}
