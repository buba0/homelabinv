package dev.homelabinv.core.update;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Downloads one manifest asset to {@code <dir>/<name>}: streams into {@code .part} while hashing,
 * resumes with a Range header, then checks size and SHA-256 before renaming (SPEC-UPDATE 4.3).
 */
public final class Downloader {
  private final SafeHttp http;

  public Downloader(SafeHttp http) {
    this.http = http;
  }

  /** Progress callback: bytes so far of total. */
  public interface Progress {
    void update(long done, long total);
  }

  public Path fetch(
      URI uri, Map<String, String> headers, ReleaseManifest.Asset a, Path dir, Progress progress) {
    try {
      Files.createDirectories(dir);
      Path done = dir.resolve(a.name());
      if (Files.exists(done) && Files.size(done) == a.size() && sha256(done).equals(a.sha256())) {
        return done;
      }
      Path part = dir.resolve(a.name() + ".part");
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      long have = Files.exists(part) ? Files.size(part) : 0;
      if (have > a.size()) {
        Files.delete(part);
        have = 0;
      }
      Map<String, String> h = new LinkedHashMap<>(headers);
      if (have > 0) {
        try (InputStream in = Files.newInputStream(part)) {
          byte[] buf = new byte[64 * 1024];
          int n;
          while ((n = in.read(buf)) > 0) {
            md.update(buf, 0, n);
          }
        }
        h.put("Range", "bytes=" + have + "-");
      }
      long start = have;
      SafeHttp.Response r;
      try (OutputStream out =
          new ProgressStream(
              Files.newOutputStream(
                  part,
                  StandardOpenOption.CREATE,
                  StandardOpenOption.WRITE,
                  StandardOpenOption.APPEND),
              start,
              a.size(),
              progress)) {
        r = http.download(uri, h, out, md, a.size() - start + 1024);
      }
      if (r.status() == 200 && start > 0) {
        // the server ignored the Range: start over from this full body
        Files.delete(part);
        return fetch(uri, headers, a, dir, progress);
      }
      if (r.status() != 200 && r.status() != 206) {
        throw new UpdateException("Download of " + a.name() + " failed: HTTP " + r.status());
      }
      String got = HexFormat.of().formatHex(md.digest());
      if (Files.size(part) != a.size() || !got.equals(a.sha256())) {
        Files.deleteIfExists(part);
        throw new UpdateException("Download corrupted, try again (" + a.name() + ")");
      }
      Files.move(part, done, StandardCopyOption.REPLACE_EXISTING);
      return done;
    } catch (IOException e) {
      throw new UpdateException("Download of " + a.name() + " failed: " + e.getMessage(), e);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String sha256(Path p) throws IOException {
    try (InputStream in = Files.newInputStream(p)) {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] buf = new byte[64 * 1024];
      int n;
      while ((n = in.read(buf)) > 0) {
        md.update(buf, 0, n);
      }
      return HexFormat.of().formatHex(md.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Verifies a local file against its manifest entry (offline install, 3.5). */
  public static void verifyLocal(Path p, ReleaseManifest.Asset a) {
    try {
      if (!Files.isRegularFile(p) || Files.size(p) != a.size() || !sha256(p).equals(a.sha256())) {
        throw new UpdateException(
            p.getFileName() + " doesn't match the manifest (size or SHA-256)");
      }
    } catch (IOException e) {
      throw new UpdateException("Can't read " + p + ": " + e.getMessage(), e);
    }
  }

  private static final class ProgressStream extends java.io.FilterOutputStream {
    private long done;
    private final long total;
    private final Progress p;

    ProgressStream(OutputStream out, long start, long total, Progress p) {
      super(out);
      this.done = start;
      this.total = total;
      this.p = p;
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      out.write(b, off, len);
      done += len;
      if (p != null) {
        p.update(done, total);
      }
    }
  }
}
