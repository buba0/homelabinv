package dev.homelabinv.core.util;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

/**
 * Guards against decompression bombs (RELEASE-PREP 5.4 "Files"): a small file can declare a huge
 * picture that takes gigabytes once decoded. The size is read from the header, without decoding.
 */
public final class ImageLimits {
  /** 100 megapixels: far above any camera photo, far below what fills a desktop's heap. */
  public static final long MAX_PIXELS = 100_000_000L;

  private ImageLimits() {}

  /**
   * Width × height from the image header, or -1 when no installed reader knows the format (the
   * caller then can't decode it either).
   */
  public static long pixels(byte[] data) {
    try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
      if (in == null) {
        return -1;
      }
      Iterator<ImageReader> it = ImageIO.getImageReaders(in);
      if (!it.hasNext()) {
        return -1;
      }
      ImageReader r = it.next();
      try {
        r.setInput(in, true, true);
        return (long) r.getWidth(0) * r.getHeight(0);
      } finally {
        r.dispose();
      }
    } catch (IOException | RuntimeException e) {
      return -1;
    }
  }

  /** True when the picture may be decoded: unknown formats pass (ImageIO won't read them). */
  public static boolean decodable(byte[] data) {
    return pixels(data) <= MAX_PIXELS;
  }
}
