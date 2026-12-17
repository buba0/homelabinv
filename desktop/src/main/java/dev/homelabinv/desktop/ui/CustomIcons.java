package dev.homelabinv.desktop.ui;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.service.IconService;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import javax.swing.Icon;
import javax.swing.ImageIcon;
import javax.swing.SwingUtilities;

/**
 * Your own icons, loaded from the database (so every device has the same set) and cached here.
 * {@link #refreshIfChanged} compares a cheap stamp (count and last change) and reloads only when
 * someone added or deleted an icon; the main window calls it every minute and the icon windows call
 * it when they open. {@link Icons#get} draws {@code custom:<name>} from this cache.
 */
public final class CustomIcons {
  private static final Map<String, BufferedImage> IMAGES = new ConcurrentHashMap<>();
  private static final Map<String, ImageIcon> SCALED = new ConcurrentHashMap<>();
  private static final List<Runnable> LISTENERS = new java.util.concurrent.CopyOnWriteArrayList<>();
  private static volatile IconService.Stamp stamp;

  private CustomIcons() {}

  /** Names of the loaded custom icons, sorted. */
  public static List<String> names() {
    List<String> out = new ArrayList<>(IMAGES.keySet());
    out.sort(null);
    return out;
  }

  public static boolean has(String name) {
    return IMAGES.containsKey(name);
  }

  /** Called on the event thread after the set changed. */
  public static void onChange(Runnable r) {
    LISTENERS.add(r);
  }

  /** Reloads everything now (background thread or start-up). */
  public static void load(Database db) {
    IconService s = new IconService(db);
    IconService.Stamp st = s.stamp();
    Map<String, BufferedImage> fresh = new java.util.HashMap<>();
    for (IconService.CustomIcon i : s.list()) {
      try {
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(i.png()));
        if (img != null) {
          fresh.put(i.name(), img);
        }
      } catch (java.io.IOException e) {
        // a broken picture: left out, the fallback icon is drawn
      }
    }
    IMAGES.clear();
    IMAGES.putAll(fresh);
    SCALED.clear();
    stamp = st;
    SwingUtilities.invokeLater(
        () -> {
          LISTENERS.forEach(Runnable::run);
          for (java.awt.Window w : java.awt.Window.getWindows()) {
            w.repaint();
          }
        });
  }

  /** Reloads when the database's icons changed since the last load (background thread). */
  public static void refreshIfChanged(Database db) {
    try {
      IconService.Stamp now = new IconService(db).stamp();
      if (!Objects.equals(now, stamp)) {
        load(db);
      }
    } catch (RuntimeException e) {
      // offline: keep what we have
    }
  }

  /** The icon at a size (square, centred), or null when no such custom icon is loaded. */
  public static Icon get(String name, int size) {
    BufferedImage src = IMAGES.get(name);
    if (src == null) {
      return null;
    }
    return SCALED.computeIfAbsent(name + "@" + size, k -> new ImageIcon(square(src, size)));
  }

  static BufferedImage square(BufferedImage src, int size) {
    double k = Math.min((double) size / src.getWidth(), (double) size / src.getHeight());
    int w = Math.max(1, (int) Math.round(src.getWidth() * k));
    int h = Math.max(1, (int) Math.round(src.getHeight() * k));
    BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = out.createGraphics();
    g.setRenderingHint(
        RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
    g.drawImage(src, (size - w) / 2, (size - h) / 2, w, h, null);
    g.dispose();
    return out;
  }
}
