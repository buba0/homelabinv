package dev.homelabinv.core.print;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Job payload encodings (label_jobs.payload). {@code zpl}: UTF-8 ZPL, labels concatenated. {@code
 * dymo_raster}: per label a 4-byte line count, a 1-byte bytes-per-line, then the lines. {@code
 * png}: per label a 4-byte length and the PNG bytes.
 */
public final class Payloads {
  private Payloads() {}

  public static byte[] dymo(List<List<byte[]>> labels) {
    try {
      ByteArrayOutputStream bo = new ByteArrayOutputStream();
      DataOutputStream o = new DataOutputStream(bo);
      for (List<byte[]> lines : labels) {
        o.writeInt(lines.size());
        o.writeByte(lines.isEmpty() ? 0 : lines.get(0).length);
        for (byte[] l : lines) {
          o.write(l);
        }
      }
      return bo.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public static List<List<byte[]>> readDymo(byte[] payload) {
    try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
      List<List<byte[]>> out = new ArrayList<>();
      while (in.available() > 0) {
        int n = in.readInt();
        int bpl = in.readUnsignedByte();
        List<byte[]> lines = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
          byte[] l = new byte[bpl];
          in.readFully(l);
          lines.add(l);
        }
        out.add(lines);
      }
      return out;
    } catch (IOException e) {
      throw new IllegalArgumentException("bad dymo payload", e);
    }
  }

  public static byte[] png(List<BufferedImage> images) {
    try {
      ByteArrayOutputStream bo = new ByteArrayOutputStream();
      DataOutputStream o = new DataOutputStream(bo);
      for (BufferedImage img : images) {
        byte[] b = pngBytes(img);
        o.writeInt(b.length);
        o.write(b);
      }
      return bo.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public static List<BufferedImage> readPng(byte[] payload) {
    try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
      List<BufferedImage> out = new ArrayList<>();
      while (in.available() > 0) {
        byte[] b = new byte[in.readInt()];
        in.readFully(b);
        out.add(ImageIO.read(new ByteArrayInputStream(b)));
      }
      return out;
    } catch (IOException e) {
      throw new IllegalArgumentException("bad png payload", e);
    }
  }

  public static byte[] pngBytes(BufferedImage img) {
    try {
      ByteArrayOutputStream bo = new ByteArrayOutputStream();
      ImageIO.write(img, "png", bo);
      return bo.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
