package dev.homelabinv.desktop.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * The app icon (FIXES F-18a), drawn as vectors: a rounded blue square with a white rack. {@link
 * #images()} gives the window icons; {@link #main} writes the PNG set, {@code .ico} and {@code
 * .icns} for packaging.
 */
public final class AppIcon {
  /** Sizes of the PNG set. */
  public static final int[] SIZES = {16, 20, 24, 32, 48, 64, 128, 256, 512, 1024};

  private AppIcon() {}

  public static BufferedImage render(int size) {
    BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = img.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    double s = size / 64.0;
    g.scale(s, s);
    g.setPaint(new GradientPaint(0, 0, new Color(0x3b82f6), 0, 64, new Color(0x1d4ed8)));
    g.fill(new RoundRectangle2D.Double(2, 2, 60, 60, 16, 16));
    g.setColor(Color.WHITE);
    g.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
    g.draw(new RoundRectangle2D.Double(17, 12, 30, 40, 5, 5));
    g.drawLine(17, 25, 47, 25);
    g.drawLine(17, 38, 47, 38);
    for (int y : new int[] {18, 31, 44}) {
      g.fillOval(22, y + 1, 4, 4);
      g.drawLine(32, y + 3, 41, y + 3);
    }
    g.dispose();
    return img;
  }

  /** The icon at one size for About, login and the connect wizard (FIXES F-19: 128 px). */
  public static javax.swing.ImageIcon icon(int size) {
    return new javax.swing.ImageIcon(render(size));
  }

  /**
   * FIXES F-19: every window gets the icon set when it opens (dialogs without an owner, viewers,
   * Add Item windows), so no window shows the Java cup.
   */
  public static void installForAllWindows() {
    List<Image> set = images();
    java.awt.Toolkit.getDefaultToolkit()
        .addAWTEventListener(
            e -> {
              if (e.getID() == java.awt.event.WindowEvent.WINDOW_OPENED
                  && e.getSource() instanceof java.awt.Window w
                  && w.getIconImages().isEmpty()) {
                w.setIconImages(set);
              }
            },
            java.awt.AWTEvent.WINDOW_EVENT_MASK);
  }

  /** Window icons (every OS picks the size it needs). */
  public static List<Image> images() {
    List<Image> out = new ArrayList<>();
    for (int s : new int[] {16, 20, 24, 32, 48, 64, 128, 256}) {
      out.add(render(s));
    }
    return out;
  }

  static byte[] png(int size) throws IOException {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    ImageIO.write(render(size), "png", b);
    return b.toByteArray();
  }

  /** A Windows .ico with PNG-compressed entries 16–256. */
  public static void writeIco(OutputStream out) throws IOException {
    int[] sizes = {16, 20, 24, 32, 48, 64, 128, 256};
    List<byte[]> pngs = new ArrayList<>();
    for (int s : sizes) {
      pngs.add(png(s));
    }
    ByteBuffer h = ByteBuffer.allocate(6 + 16 * sizes.length).order(ByteOrder.LITTLE_ENDIAN);
    h.putShort((short) 0).putShort((short) 1).putShort((short) sizes.length);
    int offset = 6 + 16 * sizes.length;
    for (int i = 0; i < sizes.length; i++) {
      int s = sizes[i];
      h.put((byte) (s >= 256 ? 0 : s)).put((byte) (s >= 256 ? 0 : s));
      h.put((byte) 0).put((byte) 0).putShort((short) 1).putShort((short) 32);
      h.putInt(pngs.get(i).length).putInt(offset);
      offset += pngs.get(i).length;
    }
    out.write(h.array());
    for (byte[] p : pngs) {
      out.write(p);
    }
  }

  /** A macOS .icns with PNG entries (ic07 128 … ic10 1024, plus the @2x variants). */
  public static void writeIcns(OutputStream out) throws IOException {
    String[] types = {
      "icp4", "icp5", "icp6", "ic07", "ic08", "ic09", "ic10", "ic11", "ic12", "ic13", "ic14"
    };
    int[] sizes = {16, 32, 64, 128, 256, 512, 1024, 32, 64, 256, 512};
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    DataOutputStream d = new DataOutputStream(body);
    for (int i = 0; i < types.length; i++) {
      byte[] p = png(sizes[i]);
      d.writeBytes(types[i]);
      d.writeInt(p.length + 8);
      d.write(p);
    }
    DataOutputStream o = new DataOutputStream(out);
    o.writeBytes("icns");
    o.writeInt(body.size() + 8);
    body.writeTo(o);
    o.flush();
  }

  /**
   * {@code AppIcon <out-dir>}: writes png/homelabinv-<size>.png, homelabinv.ico, homelabinv.icns.
   */
  public static void main(String[] args) throws IOException {
    Path dir = Path.of(args.length > 0 ? args[0] : "build/icons");
    Files.createDirectories(dir.resolve("png"));
    for (int s : SIZES) {
      Files.write(dir.resolve("png/homelabinv-" + s + ".png"), png(s));
    }
    try (OutputStream o = Files.newOutputStream(dir.resolve("homelabinv.ico"))) {
      writeIco(o);
    }
    try (OutputStream o = Files.newOutputStream(dir.resolve("homelabinv.icns"))) {
      writeIcns(o);
    }
  }
}
