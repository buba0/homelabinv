package dev.homelabinv.core.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** RELEASE-PREP 5.4 "Files": a picture's size is checked before it is decoded. */
class ImageLimitsTest {
  /** A PNG whose header claims {@code w × h} pixels; only a few dozen bytes long. */
  static byte[] pngHeader(int w, int h) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'});
    ByteBuffer ihdr = ByteBuffer.allocate(13).putInt(w).putInt(h);
    ihdr.put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
    chunk(out, "IHDR", ihdr.array());
    chunk(out, "IEND", new byte[0]);
    return out.toByteArray();
  }

  static void chunk(ByteArrayOutputStream out, String type, byte[] data) {
    byte[] t = type.getBytes(StandardCharsets.US_ASCII);
    out.writeBytes(ByteBuffer.allocate(4).putInt(data.length).array());
    out.writeBytes(t);
    out.writeBytes(data);
    CRC32 crc = new CRC32();
    crc.update(t);
    crc.update(data);
    out.writeBytes(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
  }

  @Test
  void hugeDeclaredSizeIsRefusedWithoutDecoding() throws Exception {
    byte[] bomb = pngHeader(50_000, 50_000);
    assertThat(bomb.length).isLessThan(100);
    assertThat(ImageLimits.pixels(bomb)).isEqualTo(2_500_000_000L);
    assertThat(ImageLimits.decodable(bomb)).isFalse();
  }

  @Test
  void ordinaryPicturesAndNonPicturesPass() throws Exception {
    ByteArrayOutputStream png = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB), "png", png);
    assertThat(ImageLimits.pixels(png.toByteArray())).isEqualTo(640L * 480);
    assertThat(ImageLimits.decodable(png.toByteArray())).isTrue();
    assertThat(ImageLimits.decodable(pngHeader(10_000, 10_000))).isTrue();
    assertThat(ImageLimits.pixels("%PDF-1.7".getBytes(StandardCharsets.US_ASCII))).isEqualTo(-1);
  }
}
