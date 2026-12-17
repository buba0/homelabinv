package dev.homelabinv.core.service;

import dev.homelabinv.core.db.Database;
import dev.homelabinv.core.domain.Action;
import dev.homelabinv.core.error.NotFoundException;
import dev.homelabinv.core.error.ValidationException;
import dev.homelabinv.core.repo.Ids;
import dev.homelabinv.core.repo.mapper.UuidArgumentFactory;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import net.coobird.thumbnailator.Thumbnails;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.jdbi.v3.core.Handle;

/**
 * Attachments in MySQL (SPEC 9.2): bytes in {@code attachment_blobs} keyed by SHA-256 (stored
 * once), 256 / 1024 px JPEG thumbnails, EXIF orientation applied and GPS stripped by re-encoding.
 */
public final class AttachmentService {
  public static final List<String> KINDS =
      List.of("photo", "invoice", "manual", "datasheet", "config_backup", "other");
  public static final List<String> OWNERS =
      List.of("item", "location", "purchase", "note", "maintenance_log", "model", "pending_label");
  static final Map<String, String> TYPES = new LinkedHashMap<>();

  static {
    TYPES.put("jpg", "image/jpeg");
    TYPES.put("jpeg", "image/jpeg");
    TYPES.put("png", "image/png");
    TYPES.put("webp", "image/webp");
    TYPES.put("gif", "image/gif");
    TYPES.put("pdf", "application/pdf");
    TYPES.put("txt", "text/plain");
    TYPES.put("md", "text/markdown");
    TYPES.put("json", "application/json");
    TYPES.put("yaml", "application/yaml");
    TYPES.put("yml", "application/yaml");
    TYPES.put("conf", "text/plain");
    TYPES.put("cfg", "text/plain");
    TYPES.put("xml", "application/xml");
    TYPES.put("csv", "text/csv");
    TYPES.put("zip", "application/zip");
    TYPES.put("tar.gz", "application/gzip");
    TYPES.put("tgz", "application/gzip");
  }

  static final Set<String> IMAGES = Set.of("image/jpeg", "image/png", "image/gif", "image/webp");

  /** An attachment row (without the bytes). */
  public record Attachment(
      UUID id,
      String ownerType,
      UUID ownerId,
      String filename,
      String mime,
      long size,
      String sha256,
      String kind,
      String caption,
      Instant createdAt,
      String author) {
    public boolean image() {
      return IMAGES.contains(mime);
    }
  }

  private final Database db;

  public AttachmentService(Database db) {
    this.db = db;
  }

  /** The MIME type for a file name, or a validation error for types that aren't allowed. */
  public static String mimeFor(String filename) {
    String f = filename.toLowerCase(Locale.ROOT);
    if (f.endsWith(".heic") || f.endsWith(".heif")) {
      throw new ValidationException(
          "heic",
          "file",
          "HEIC photos aren't supported: convert to JPEG first (e.g. export from Photos).");
    }
    if (f.endsWith(".tar.gz")) {
      return TYPES.get("tar.gz");
    }
    int dot = f.lastIndexOf('.');
    String ext = dot < 0 ? "" : f.substring(dot + 1);
    String m = TYPES.get(ext);
    if (m == null) {
      throw new ValidationException(
          "type_not_allowed", "file", "Files of type ." + ext + " can't be attached.");
    }
    return m;
  }

  public static String sha256(byte[] b) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Adds a file. Images are re-encoded upright without metadata (GPS stripped) before storing. */
  public Attachment add(
      Actor actor,
      String ownerType,
      UUID ownerId,
      String filename,
      byte[] data,
      String kind,
      String caption) {
    Permissions.require(actor, Action.EDIT_FILES);
    if (!OWNERS.contains(ownerType)) {
      throw new ValidationException("owner_invalid", "owner_type", "Unknown owner " + ownerType);
    }
    String k = kind == null || kind.isBlank() ? null : kind;
    if (k != null && !KINDS.contains(k)) {
      throw new ValidationException(
          "kind_invalid", "kind", "Kind: " + String.join(", ", KINDS) + ".");
    }
    String mime = mimeFor(filename);
    int maxMb =
        db.jdbi()
            .withHandle(
                h -> SettingsService.get(h, "attachments.max_mb").map(n -> n.asInt(50)).orElse(50));
    if (data.length > (long) maxMb * 1024 * 1024) {
      throw new ValidationException(
          "file_too_big", "file", "Files can be at most " + maxMb + " MB.");
    }
    if (IMAGES.contains(mime) && !dev.homelabinv.core.util.ImageLimits.decodable(data)) {
      // decompression bomb guard (RELEASE-PREP 5.4): refused before anything decodes it
      throw new ValidationException(
          "image_too_big", "file", "Pictures can be at most 100 megapixels.");
    }
    byte[] stored = data;
    BufferedImage upright = null;
    if (IMAGES.contains(mime) && !"image/gif".equals(mime)) {
      upright = readUpright(data);
      if (upright != null && "image/jpeg".equals(mime)) {
        stored = jpeg(upright, 0.92f);
      } else if (upright != null && "image/png".equals(mime)) {
        stored = png(upright);
      }
    } else if ("image/gif".equals(mime)) {
      upright = readUpright(data);
    }
    String sha = sha256(stored);
    String kd =
        k != null
            ? k
            : IMAGES.contains(mime) ? "photo" : "application/pdf".equals(mime) ? "manual" : "other";
    byte[] bytes = stored;
    BufferedImage thumbSrc =
        upright != null ? upright : "application/pdf".equals(mime) ? pdfFirstPage(stored) : null;
    byte[] t256 = thumbSrc == null ? null : thumb(thumbSrc, 256);
    byte[] t1024 = thumbSrc == null ? null : thumb(thumbSrc, 1024);
    return db.tx(
        h -> {
          h.createUpdate(
                  "INSERT IGNORE INTO attachment_blobs (sha256, data, size_bytes) VALUES (:s, :d, :n)")
              .bind("s", sha)
              .bindBinaryStream("d", new ByteArrayInputStream(bytes), bytes.length)
              .bind("n", (long) bytes.length)
              .execute();
          UUID id = Ids.newId();
          h.createUpdate(
                  "INSERT INTO attachments (id, owner_type, owner_id, filename, mime, size_bytes, sha256, kind, caption, created_by, updated_by)"
                      + " VALUES (:id, :ot, :oi, :f, :m, :n, :s, :k, :c, :by, :by)")
              .bind("id", id)
              .bind("ot", ownerType)
              .bind("oi", ownerId)
              .bind(
                  "f",
                  filename.length() > 255 ? filename.substring(filename.length() - 255) : filename)
              .bind("m", mime)
              .bind("n", (long) bytes.length)
              .bind("s", sha)
              .bind("k", kd)
              .bind("c", caption)
              .bind("by", actor.userId())
              .execute();
          if (t256 != null) {
            putThumb(h, id, 256, t256);
            putThumb(h, id, 1024, t1024);
          }
          Map<String, Object> ch = new LinkedHashMap<>();
          ch.put("file", filename);
          ch.put("kind", kd);
          ch.put("size", bytes.length);
          HistoryRecorder.record(h, actor, "attachment", id, "create", ch);
          if ("item".equals(ownerType)) {
            HistoryRecorder.record(
                h, actor, "item", ownerId, "update", Map.of("attachment", filename));
          }
          return get(h, id);
        });
  }

  static void putThumb(Handle h, UUID id, int px, byte[] jpg) {
    h.createUpdate(
            "INSERT INTO attachment_thumbs (attachment_id, size_px, jpeg) VALUES (:a, :p, :j)")
        .bind("a", id)
        .bind("p", px)
        .bind("j", jpg)
        .execute();
  }

  static final String SQL =
      "SELECT a.id, a.owner_type, a.owner_id, a.filename, a.mime, a.size_bytes, a.sha256, a.kind, a.caption, a.created_at, u.username"
          + " FROM attachments a LEFT JOIN app_users u ON u.id = a.created_by WHERE a.deleted_at IS NULL ";

  static Attachment map(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new Attachment(
        UuidArgumentFactory.fromBytes(rs.getBytes(1)),
        rs.getString(2),
        UuidArgumentFactory.fromBytes(rs.getBytes(3)),
        rs.getString(4),
        rs.getString(5),
        rs.getLong(6),
        rs.getString(7),
        rs.getString(8),
        rs.getString(9),
        rs.getTimestamp(10).toInstant(),
        rs.getString(11));
  }

  static Attachment get(Handle h, UUID id) {
    return h.createQuery(SQL + "AND a.id = :id")
        .bind("id", id)
        .map((rs, c) -> map(rs))
        .findOne()
        .orElseThrow(() -> new NotFoundException("File not found."));
  }

  public Attachment get(UUID id) {
    return db.jdbi().withHandle(h -> get(h, id));
  }

  public List<Attachment> list(String ownerType, UUID ownerId) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        SQL
                            + "AND a.owner_type = :t AND a.owner_id = :o ORDER BY a.created_at DESC")
                    .bind("t", ownerType)
                    .bind("o", ownerId)
                    .map((rs, c) -> map(rs))
                    .list());
  }

  /** Manuals for a model (SHOULD): owner id derived from manufacturer + model. */
  public static UUID modelOwner(UUID manufacturerId, String model) {
    return UUID.nameUUIDFromBytes(
        (manufacturerId + "|" + model).getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  public byte[] data(UUID id) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT b.data FROM attachments a JOIN attachment_blobs b ON b.sha256 = a.sha256 WHERE a.id = :id")
                    .bind("id", id)
                    .map((rs, c) -> rs.getBytes(1))
                    .findOne()
                    .orElseThrow(() -> new NotFoundException("File not found.")));
  }

  /** A JPEG thumbnail (256 or 1024 px), or null when the file has none. */
  public byte[] thumb(UUID id, int px) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createQuery(
                        "SELECT jpeg FROM attachment_thumbs WHERE attachment_id = :id AND size_px = :p")
                    .bind("id", id)
                    .bind("p", px)
                    .map((rs, c) -> rs.getBytes(1))
                    .findOne()
                    .orElse(null));
  }

  public void delete(Actor actor, UUID id) {
    Permissions.require(actor, Action.EDIT_FILES);
    db.useTransaction(
        h -> {
          Attachment a = get(h, id);
          h.createUpdate(
                  "UPDATE attachments SET deleted_at = UTC_TIMESTAMP(6), updated_by = :by, version = version + 1 WHERE id = :id")
              .bind("id", id)
              .bind("by", actor.userId())
              .execute();
          h.createUpdate("UPDATE items SET photo_id = NULL WHERE photo_id = :id")
              .bind("id", id)
              .execute();
          HistoryRecorder.record(
              h, actor, "attachment", id, "delete", Map.of("file", a.filename()));
        });
  }

  /** "Set as main photo". */
  public void setMainPhoto(Actor actor, UUID itemId, UUID attachmentId) {
    Permissions.require(actor, Action.EDIT_ITEMS);
    db.useTransaction(
        h -> {
          Attachment a = get(h, attachmentId);
          if (!a.image()) {
            throw new ValidationException(
                "not_image", "file", "Only a photo can be the main photo.");
          }
          h.createUpdate(
                  "UPDATE items SET photo_id = :a, version = version + 1, updated_by = :by WHERE id = :i")
              .bind("a", attachmentId)
              .bind("by", actor.userId())
              .bind("i", itemId)
              .execute();
          HistoryRecorder.record(h, actor, "item", itemId, "update", Map.of("photo", a.filename()));
        });
  }

  /** Nightly: blobs no attachment references any more. Returns how many were deleted. */
  public static int purgeOrphanBlobs(Database db) {
    return db.jdbi()
        .withHandle(
            h ->
                h.createUpdate(
                        "DELETE b FROM attachment_blobs b LEFT JOIN attachments a ON a.sha256 = b.sha256 AND a.deleted_at IS NULL"
                            + " WHERE a.id IS NULL AND NOT EXISTS (SELECT 1 FROM attachments x WHERE x.sha256 = b.sha256)")
                    .execute());
  }

  // ---------- images ----------

  /**
   * Reads an image with its EXIF orientation applied (Thumbnailator does that); null if unreadable.
   */
  static BufferedImage readUpright(byte[] data) {
    try {
      BufferedImage probe = ImageIO.read(new ByteArrayInputStream(data));
      if (probe == null) {
        return null;
      }
      return Thumbnails.of(new ByteArrayInputStream(data))
          .scale(1.0)
          .useExifOrientation(true)
          .asBufferedImage();
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  static byte[] thumb(BufferedImage src, int px) {
    try {
      BufferedImage rgb = toRgb(src);
      ByteArrayOutputStream bo = new ByteArrayOutputStream();
      Thumbnails.of(rgb)
          .size(px, px)
          .keepAspectRatio(true)
          .outputFormat("jpg")
          .outputQuality(0.85)
          .toOutputStream(bo);
      return bo.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static BufferedImage toRgb(BufferedImage src) {
    if (src.getType() == BufferedImage.TYPE_INT_RGB) {
      return src;
    }
    BufferedImage rgb =
        new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = rgb.createGraphics();
    g.setColor(java.awt.Color.WHITE);
    g.fillRect(0, 0, rgb.getWidth(), rgb.getHeight());
    g.drawImage(src, 0, 0, null);
    g.dispose();
    return rgb;
  }

  /** Re-encodes as JPEG with no metadata (this is what strips EXIF GPS). */
  static byte[] jpeg(BufferedImage img, float quality) {
    try {
      ImageWriter w = ImageIO.getImageWritersByFormatName("jpg").next();
      ByteArrayOutputStream bo = new ByteArrayOutputStream();
      try (ImageOutputStream out = ImageIO.createImageOutputStream(bo)) {
        w.setOutput(out);
        ImageWriteParam p = w.getDefaultWriteParam();
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        p.setCompressionQuality(quality);
        w.write(null, new IIOImage(toRgb(img), null, null), p);
      } finally {
        w.dispose();
      }
      return bo.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static byte[] png(BufferedImage img) {
    try {
      ByteArrayOutputStream bo = new ByteArrayOutputStream();
      ImageIO.write(img, "png", bo);
      return bo.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static BufferedImage pdfFirstPage(byte[] pdf) {
    try (PDDocument doc = Loader.loadPDF(pdf)) {
      return doc.getNumberOfPages() == 0 ? null : new PDFRenderer(doc).renderImageWithDPI(0, 50);
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }
}
