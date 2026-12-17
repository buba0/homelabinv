package dev.homelabinv.core.update;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

/**
 * Unpacks a verified desktop app-image into {@code app.new}, checks it, and starts the swap script
 * (SPEC-UPDATE 4.3, 4.4).
 */
public final class DesktopInstaller {
  private DesktopInstaller() {}

  /** 4.3 step 1: free space ≥ 3 × the asset. */
  public static void checkSpace(Path base, long assetSize) {
    try {
      FileStore fs = Files.getFileStore(base);
      long need = 3 * assetSize;
      if (fs.getUsableSpace() < need) {
        throw new UpdateException(
            "Not enough disk space (need "
                + (need / 1024 / 1024 + 1)
                + " MB free in "
                + base
                + ")");
      }
    } catch (IOException e) {
      throw new UpdateException("Can't check free space in " + base + ": " + e.getMessage(), e);
    }
  }

  /** Unpacks into a fresh {@code app.new}, then checks launcher and version (4.3 steps 4–6). */
  public static void unpack(
      InstallLayout l, Path archive, String from, String expectedVersion, String os) {
    Path target = l.appNew();
    try {
      deleteTree(target);
      Path tmp = l.base().resolve(l.appName() + ".unpack");
      deleteTree(tmp);
      Files.createDirectories(tmp);
      String n = archive.getFileName().toString();
      if (n.endsWith(".tar.gz") || n.endsWith(".tgz")) {
        untar(archive, tmp);
      } else if (n.endsWith(".zip")) {
        unzip(archive, tmp, "macos".equals(os));
      } else {
        throw new UpdateException("Unknown archive type: " + n);
      }
      // the archive holds the app folder (app/ or HomelabInv.app/), maybe next to install scripts
      Path inner = tmp.resolve(l.appName());
      if (!Files.isDirectory(inner)) {
        throw new UpdateException("The archive has no " + l.appName() + " folder");
      }
      Files.move(inner, target);
      deleteTree(tmp);
      sanityCheck(l, target, expectedVersion, os);
      new UpdateStatus("ready", from, expectedVersion, null, Instant.now().toString(), null)
          .write(l.base());
    } catch (IOException e) {
      throw new UpdateException("Unpacking failed: " + e.getMessage(), e);
    }
  }

  /** Zip-slip guard: the resolved entry must stay inside {@code root}. */
  static Path safe(Path root, String name) {
    Path p = root.resolve(name).normalize();
    if (!p.startsWith(root.normalize()) || name.contains("\0")) {
      throw new UpdateException("Refusing archive entry outside the target folder: " + name);
    }
    return p;
  }

  static void untar(Path archive, Path root) throws IOException {
    try (InputStream in = new GZIPInputStream(Files.newInputStream(archive));
        TarArchiveInputStream tar = new TarArchiveInputStream(in)) {
      TarArchiveEntry e;
      while ((e = tar.getNextEntry()) != null) {
        Path p = safe(root, e.getName());
        if (e.isDirectory()) {
          Files.createDirectories(p);
        } else if (e.isSymbolicLink()) {
          Path link = p.getParent().resolve(e.getLinkName()).normalize();
          if (!link.startsWith(root.normalize()) || Path.of(e.getLinkName()).isAbsolute()) {
            throw new UpdateException(
                "Refusing a symlink that points outside the app: " + e.getName());
          }
          Files.createDirectories(p.getParent());
          Files.createSymbolicLink(p, Path.of(e.getLinkName()));
        } else if (e.isFile()) {
          Files.createDirectories(p.getParent());
          Files.copy(tar, p, StandardCopyOption.REPLACE_EXISTING);
          setMode(p, e.getMode());
        }
      }
    }
  }

  static void setMode(Path p, int mode) {
    try {
      Set<PosixFilePermission> s = EnumSet.noneOf(PosixFilePermission.class);
      PosixFilePermission[] all = {
        PosixFilePermission.OTHERS_EXECUTE, PosixFilePermission.OTHERS_WRITE,
            PosixFilePermission.OTHERS_READ,
        PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.GROUP_WRITE,
            PosixFilePermission.GROUP_READ,
        PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_READ
      };
      for (int i = 0; i < 9; i++) {
        if ((mode & (1 << i)) != 0) {
          s.add(all[i]);
        }
      }
      s.add(PosixFilePermission.OWNER_READ);
      s.add(PosixFilePermission.OWNER_WRITE);
      Files.setPosixFilePermissions(p, s);
    } catch (UnsupportedOperationException | IOException e) {
      // Windows: no Unix modes
    }
  }

  static void unzip(Path archive, Path root, boolean mac) throws IOException {
    try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(archive))) {
      ZipEntry e;
      while ((e = zin.getNextEntry()) != null) {
        Path p = safe(root, e.getName());
        if (e.isDirectory()) {
          Files.createDirectories(p);
        } else {
          Files.createDirectories(p.getParent());
          Files.copy(zin, p, StandardCopyOption.REPLACE_EXISTING);
          String rel = root.relativize(p).toString().replace('\\', '/');
          if (mac
              && (rel.contains("/Contents/MacOS/")
                  || rel.contains("/Contents/runtime/Contents/Home/bin/")
                  || rel.contains("/Contents/runtime/Contents/Home/lib/jspawnhelper"))) {
            setMode(p, 0755);
          }
        }
      }
    }
  }

  /** The launcher inside an app folder. */
  public static Path launcher(Path app, String os) {
    return switch (os) {
      case "windows" -> app.resolve("HomelabInv.exe");
      case "macos" -> app.resolve("Contents/MacOS/HomelabInv");
      default -> app.resolve("bin/HomelabInv");
    };
  }

  static Path appJarDir(Path app, String os) {
    return switch (os) {
      case "windows" -> app.resolve("app");
      case "macos" -> app.resolve("Contents/app");
      default -> app.resolve("lib/app");
    };
  }

  /** 4.3 step 5: the launcher exists (and is executable), and the app jar says the version. */
  static void sanityCheck(InstallLayout l, Path app, String expected, String os)
      throws IOException {
    Path launcher = launcher(app, os);
    if (!Files.isRegularFile(launcher)
        || (!"windows".equals(os) && !Files.isExecutable(launcher))) {
      throw new UpdateException(
          "The new version has no runnable launcher (" + app.relativize(launcher) + ")");
    }
    Optional<String> v = appVersion(app, os);
    if (v.isEmpty() || !v.get().equals(expected)) {
      throw new UpdateException(
          "The new app says version " + v.orElse("?") + ", expected " + expected);
    }
  }

  /** Reads version.properties from the app's jars without starting it. */
  public static Optional<String> appVersion(Path app, String os) throws IOException {
    Path dir = appJarDir(app, os);
    if (!Files.isDirectory(dir)) {
      return Optional.empty();
    }
    try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.jar")) {
      for (Path jar : ds) {
        try (ZipFile z = new ZipFile(jar.toFile())) {
          ZipEntry e = z.getEntry("version.properties");
          if (e != null) {
            try (InputStream in = z.getInputStream(e)) {
              return Optional.of(AppVersion.parse(in).version());
            }
          }
        }
      }
    }
    return Optional.empty();
  }

  public static void deleteTree(Path p) throws IOException {
    if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
      return;
    }
    try (Stream<Path> s = Files.walk(p)) {
      for (Path x : s.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(x);
      }
    }
  }

  /**
   * Copies the swap script to a temp file and starts it detached (4.4). The caller exits right
   * after. {@code verifyOnly} = "When I close the app": the new version only runs its checks.
   */
  public static Process startSwap(
      InstallLayout l, String newVersion, boolean verifyOnly, boolean rollback, String os)
      throws IOException {
    long pid = ProcessHandle.current().pid();
    boolean win = "windows".equals(os);
    String res = win ? "/update/swap.ps1" : "/update/swap.sh";
    Path script = Files.createTempFile("homelabinv-swap", win ? ".ps1" : ".sh");
    try (InputStream in = DesktopInstaller.class.getResourceAsStream(res)) {
      if (in == null) {
        throw new UpdateException("Swap script missing from this build");
      }
      Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
    }
    List<String> cmd =
        win
            ? List.of(
                "powershell.exe",
                "-NoProfile",
                "-ExecutionPolicy",
                "Bypass",
                "-WindowStyle",
                "Hidden",
                "-File",
                script.toString(),
                l.base().toString(),
                String.valueOf(pid),
                newVersion,
                verifyOnly ? "verify" : rollback ? "rollback" : "start")
            : List.of(
                "/bin/sh",
                script.toString(),
                l.base().toString(),
                String.valueOf(pid),
                newVersion,
                l.appName(),
                verifyOnly ? "verify" : rollback ? "rollback" : "start");
    Files.createDirectories(l.base());
    return new ProcessBuilder(cmd)
        .redirectOutput(ProcessBuilder.Redirect.appendTo(l.log().toFile()))
        .redirectErrorStream(true)
        .redirectInput(
            ProcessBuilder.Redirect.from(
                win ? new java.io.File("NUL") : new java.io.File("/dev/null")))
        .start();
  }

  /** The last {@code n} lines of update.log, for the "update failed" message. */
  public static String tail(Path log, int n) {
    try {
      List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
      return String.join("\n", lines.subList(Math.max(0, lines.size() - n), lines.size()));
    } catch (IOException e) {
      return "";
    }
  }
}
