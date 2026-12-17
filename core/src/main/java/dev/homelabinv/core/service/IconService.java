package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;

/**
 * Your own icons (stored in the database, so every device has them). A category uses one through
 * its icon name {@code custom:<name>}. Pictures are scaled to fit {@value #SIZE} px and stored as
 * PNG. Adding needs the editor role (like creating categories); deleting needs the admin role and
 * is refused while a category still uses the icon.
 */
public final class IconService {
  /** Prefix of a category icon name that refers to a custom icon. */
  public static final String PREFIX = "custom:";

  /** Stored pictures fit in a square of this many pixels. */
  public static final int SIZE = 128;

  /** Largest file accepted (before scaling). */
  public static final int MAX_BYTES = 2 * 1024 * 1024;

  /** One custom icon. {@code png} is the stored, scaled picture. */
  public record CustomIcon(UUID id, String name, byte[] png, int width, int height, int version) {
    /** The name a category stores in its icon field. */
    public String ref() {
      return PREFIX + name;
    }
  }

  /** A cheap change marker for syncing caches: count and last change. */
  public record Stamp(int count, String lastChange) {}

  private final Database db;

  public IconService(Database db) {
    this.db = db;
  }

  /** Lower case, spaces to dashes; null when nothing usable is left. */
  public static String normalise(String name) {
    if (name == null) {
      return null;
    }
    String n =
        name.strip()
            .toLowerCase(Locale.ROOT)
            .replaceAll("\\s+", "-")
            .replaceAll("[^a-z0-9_-]", "")
            .replaceAll("^[-_]+", "");
    if (n.length() > 30) {
      n = n.substring(0, 30);
    }
    return n.isEmpty() ? null : n;
  }

  /** The custom icon name inside a category icon value, or null for a built-in icon. */
  public static String customName(String iconValue) {
    return iconValue != null && iconValue.startsWith(PREFIX)
        ? iconValue.substring(PREFIX.length())
        : null;
  }

  public List<CustomIcon> list() {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT id, name, png, width, height, version FROM custom_icons ORDER BY name")
                    .map(
                        (rs, c) ->
                            new CustomIcon(
                                UuidArgumentFactory.fromBytes(rs.getBytes(1)),
                                rs.getString(2),
                                rs.getBytes(3),
                                rs.getInt(4),
                                rs.getInt(5),
                                rs.getInt(6)))
                    .list());
  }

  public Stamp stamp() {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery("SELECT COUNT(*), CAST(MAX(updated_at) AS CHAR) FROM custom_icons")
                    .map((rs, c) -> new Stamp(rs.getInt(1), rs.getString(2)))
                    .one());
  }

  /** Adds a picture (PNG, JPEG, GIF or BMP) under a name; returns the stored icon. */
  public CustomIcon add(Actor actor, String name, byte[] picture) {
    Permissions.require(actor, Action.EDIT_CATEGORIES);
    String n = normalise(name);
    if (n == null) {
      throw new ValidationException(
          "icon_name", "name", "Give the icon a name: letters, digits, - or _.");
    }
    if (picture == null || picture.length == 0) {
      throw new ValidationException("icon_file", "The file is empty.");
    }
    if (picture.length > MAX_BYTES) {
      throw new ValidationException("icon_file", "The picture is larger than 2 MB.");
    }
    if (!dev.homelabinv.core.util.ImageLimits.decodable(picture)) {
      // decompression bomb guard (RELEASE-PREP 5.4)
      throw new ValidationException("icon_file", "The picture is too large (over 100 megapixels).");
    }
    BufferedImage img;
    try {
      img = ImageIO.read(new ByteArrayInputStream(picture));
    } catch (IOException e) {
      img = null;
    }
    if (img == null) {
      throw new ValidationException(
          "icon_file", "That isn't a picture HomelabInv can read. Use PNG, JPEG, GIF or BMP.");
    }
    BufferedImage scaled = fit(img, SIZE);
    byte[] png = png(scaled);
    UUID id = Ids.newId();
    return db.tx(
        h -> {
          boolean taken =
              h.createQuery("SELECT COUNT(*) FROM custom_icons WHERE name = :n")
                      .bind("n", n)
                      .mapTo(Integer.class)
                      .one()
                  > 0;
          if (taken) {
            throw new ValidationException(
                "icon_name", "name", "There is already an icon called " + n + ".");
          }
          h.createUpdate(
                  "INSERT INTO custom_icons (id, name, png, width, height, created_by, updated_by)"
                      + " VALUES (:id, :n, :png, :w, :h, :by, :by)")
              .bind("id", id)
              .bind("n", n)
              .bind("png", png)
              .bind("w", scaled.getWidth())
              .bind("h", scaled.getHeight())
              .bind("by", actor.userId())
              .execute();
          HistoryRecorder.record(h, actor, "icon", id, "create", Map.of("name", n));
          return new CustomIcon(id, n, png, scaled.getWidth(), scaled.getHeight(), 0);
        });
  }

  /** Names of the categories that use this icon. */
  public List<String> usedBy(String name) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT name FROM categories WHERE icon = :ref AND deleted_at IS NULL"
                            + " ORDER BY name")
                    .bind("ref", PREFIX + name)
                    .mapTo(String.class)
                    .list());
  }

  /** Deletes an icon no category uses (admin). */
  public void delete(Actor actor, UUID id) {
    Permissions.require(actor, Action.MANAGE_CATEGORIES);
    db.tx(
        h -> {
          String name =
              h.createQuery("SELECT name FROM custom_icons WHERE id = :id")
                  .bind("id", id)
                  .mapTo(String.class)
                  .findOne()
                  .orElseThrow(() -> new NotFoundException("Icon not found."));
          List<String> users =
              h.createQuery(
                      "SELECT name FROM categories WHERE icon = :ref AND deleted_at IS NULL"
                          + " ORDER BY name")
                  .bind("ref", PREFIX + name)
                  .mapTo(String.class)
                  .list();
          if (!users.isEmpty()) {
            throw new ValidationException(
                "icon_in_use",
                "The icon "
                    + name
                    + " is still used by "
                    + String.join(", ", users.subList(0, Math.min(5, users.size())))
                    + (users.size() > 5 ? " and " + (users.size() - 5) + " more" : "")
                    + ". Pick another icon for those categories first.");
          }
          h.createUpdate("DELETE FROM custom_icons WHERE id = :id").bind("id", id).execute();
          HistoryRecorder.record(h, actor, "icon", id, "delete", Map.of("name", name));
          return null;
        });
  }

  /** Scales down (never up) to fit a square of {@code max} pixels, keeping the aspect ratio. */
  static BufferedImage fit(BufferedImage src, int max) {
    double k = Math.min(1.0, (double) max / Math.max(src.getWidth(), src.getHeight()));
    int w = Math.max(1, (int) Math.round(src.getWidth() * k));
    int h = Math.max(1, (int) Math.round(src.getHeight() * k));
    BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = out.createGraphics();
    g.setRenderingHint(
        RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
    g.drawImage(src, 0, 0, w, h, null);
    g.dispose();
    return out;
  }

  private static byte[] png(BufferedImage img) {
    try {
      ByteArrayOutputStream o = new ByteArrayOutputStream();
      ImageIO.write(img, "png", o);
      return o.toByteArray();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
