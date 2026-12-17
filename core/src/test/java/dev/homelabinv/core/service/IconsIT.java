package dev.homelabinv.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.domain.Category;
import dev.homelabinv.core.error.PermissionDeniedException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.testing.TestDb;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Your own icons: stored in the database (so every device has them), used by categories. */
class IconsIT {
  static TestDb t;
  static IconService icons;
  static CategoryService cats;

  @BeforeAll
  static void setUp() {
    t = TestDb.fresh("icons");
    icons = new IconService(t.db);
    cats = new CategoryService(t.db);
  }

  @AfterAll
  static void tearDown() {
    t.close();
  }

  static byte[] picture(int w, int h, String format) throws Exception {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics();
    g.setColor(Color.ORANGE);
    g.fillRect(0, 0, w, h);
    g.dispose();
    ByteArrayOutputStream o = new ByteArrayOutputStream();
    ImageIO.write(img, format, o);
    return o.toByteArray();
  }

  @Test
  void addScalesStoresAndShowsUpEverywhere() throws Exception {
    IconService.Stamp before = icons.stamp();
    IconService.CustomIcon i = icons.add(t.editor, "Mini UPS", picture(512, 256, "jpg"));
    assertThat(i.name()).isEqualTo("mini-ups");
    assertThat(i.ref()).isEqualTo("custom:mini-ups");
    assertThat(i.width()).isEqualTo(128);
    assertThat(i.height()).isEqualTo(64);
    BufferedImage stored = ImageIO.read(new ByteArrayInputStream(i.png()));
    assertThat(stored.getWidth()).isEqualTo(128);
    // another device (a new service on the same database) sees it, and the stamp changed
    assertThat(new IconService(t.db).list())
        .extracting(IconService.CustomIcon::name)
        .contains("mini-ups");
    assertThat(icons.stamp()).isNotEqualTo(before);
    // small pictures are not blown up
    assertThat(icons.add(t.editor, "dot", picture(16, 16, "png")).width()).isEqualTo(16);
  }

  @Test
  void refusesBadInputAndViewers() throws Exception {
    assertThatThrownBy(() -> icons.add(t.editor, "notes", "hello".getBytes()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("PNG, JPEG, GIF or BMP");
    assertThatThrownBy(() -> icons.add(t.editor, "  !!  ", picture(8, 8, "png")))
        .isInstanceOf(ValidationException.class);
    icons.add(t.editor, "fan", picture(8, 8, "png"));
    assertThatThrownBy(() -> icons.add(t.editor, "Fan", picture(8, 8, "png")))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("already");
    assertThatThrownBy(() -> icons.add(t.viewer, "nope", picture(8, 8, "png")))
        .isInstanceOf(PermissionDeniedException.class);
  }

  @Test
  void deleteOnlyWhenNoCategoryUsesItAndOnlyAdmins() throws Exception {
    IconService.CustomIcon i = icons.add(t.editor, "rack-kit", picture(32, 32, "png"));
    Category c =
        cats.create(
            t.editor,
            new Category(
                null, "Rail kits", null, i.ref(), "#6b7280", null, false, false, null, null, 0));
    assertThat(cats.get(c.id()).icon()).isEqualTo("custom:rack-kit");
    assertThat(icons.usedBy("rack-kit")).containsExactly("Rail kits");
    assertThatThrownBy(() -> icons.delete(t.editor, i.id()))
        .isInstanceOf(PermissionDeniedException.class);
    assertThatThrownBy(() -> icons.delete(t.admin, i.id()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("Rail kits");
    cats.update(
        t.admin,
        new Category(
            c.id(),
            "Rail kits",
            null,
            "tag",
            "#6b7280",
            null,
            false,
            false,
            null,
            null,
            cats.get(c.id()).version()));
    icons.delete(t.admin, i.id());
    assertThat(icons.list()).extracting(IconService.CustomIcon::name).doesNotContain("rack-kit");
  }
}
