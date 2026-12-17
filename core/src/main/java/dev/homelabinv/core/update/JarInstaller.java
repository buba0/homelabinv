package dev.homelabinv.core.update;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * The CLI/agent jar layout and switch (SPEC-UPDATE 5.1, 5.3, 7.4): {@code lib/<jar>}, one-line
 * pointer files {@code current.txt} / {@code previous.txt}, a smoke test before switching.
 */
public final class JarInstaller {
  public static final String CURRENT = "current.txt";
  public static final String PREVIOUS = "previous.txt";

  /** A base folder with the jar layout. */
  public record Layout(Path base) {
    public Path lib() {
      return base.resolve("lib");
    }

    public String currentJar() {
      return readLine(base.resolve(CURRENT));
    }

    public String previousJar() {
      return readLine(base.resolve(PREVIOUS));
    }

    /** "1.4.1" from "homelabinv-cli-1.4.1.jar". */
    public static String versionOf(String jar) {
      if (jar == null) {
        return null;
      }
      return jar.replaceFirst("^homelabinv-cli-", "").replaceFirst("\\.jar$", "");
    }
  }

  static String readLine(Path p) {
    try {
      return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8).trim() : null;
    } catch (IOException e) {
      return null;
    }
  }

  /** The layout this jar runs from, if it is {@code <base>/lib/<jar>} with a current.txt. */
  public static Optional<Layout> detect() {
    try {
      var src = JarInstaller.class.getProtectionDomain().getCodeSource();
      if (src == null) {
        return Optional.empty();
      }
      Path jar = Path.of(src.getLocation().toURI());
      return detect(jar);
    } catch (Exception e) {
      return Optional.empty();
    }
  }

  static Optional<Layout> detect(Path jar) {
    Path lib = jar.getParent();
    if (lib == null || !lib.getFileName().toString().equals("lib") || !Files.isRegularFile(jar)) {
      return Optional.empty();
    }
    Path base = lib.getParent();
    if (base == null || !Files.isRegularFile(base.resolve(CURRENT))) {
      return Optional.empty();
    }
    return Optional.of(new Layout(base));
  }

  public static String jarName(String version) {
    return "homelabinv-cli-" + version + ".jar";
  }

  /** This JVM's java executable (used for the smoke test). */
  public static String javaExe() {
    return ProcessHandle.current()
        .info()
        .command()
        .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
  }

  /**
   * Runs {@code java -jar <jar> --version}: must exit 0 within 30 s and print exactly the version.
   */
  public static void smokeTest(String java, Path jar, String expected) {
    try {
      Process p =
          new ProcessBuilder(java, "-jar", jar.toString(), "--version")
              .redirectErrorStream(true)
              .start();
      boolean done = p.waitFor(30, TimeUnit.SECONDS);
      if (!done) {
        p.destroyForcibly();
        throw new UpdateException("The new version didn't answer within 30 s; not installed");
      }
      String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
      if (p.exitValue() != 0 || !out.equals(expected)) {
        throw new UpdateException(
            "The new version failed its start test (exit "
                + p.exitValue()
                + ", printed \""
                + (out.length() > 200 ? out.substring(0, 200) + "…" : out)
                + "\"); not installed");
      }
    } catch (IOException e) {
      throw new UpdateException("Couldn't start the new version: " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new UpdateException("Interrupted", e);
    }
  }

  /** Write tmp, then an atomic move over the target (5.1). */
  public static void writeAtomic(Path target, String content) throws IOException {
    Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
    Files.writeString(tmp, content, StandardCharsets.UTF_8);
    try {
      Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
    }
  }

  /**
   * Smoke-tests {@code lib/<new jar>} and switches to it; the old one becomes previous. Older jars
   * are deleted. Returns the old jar name.
   */
  public static String install(Layout l, String version, String java) {
    String jar = jarName(version);
    Path p = l.lib().resolve(jar);
    if (!Files.isRegularFile(p)) {
      throw new UpdateException("Missing " + p);
    }
    smokeTest(java, p, version);
    String old = l.currentJar();
    try {
      if (old != null && !old.equals(jar)) {
        writeAtomic(l.base().resolve(PREVIOUS), old + "\n");
      }
      writeAtomic(l.base().resolve(CURRENT), jar + "\n");
      cleanup(l);
    } catch (IOException e) {
      throw new UpdateException("Couldn't switch to " + jar + ": " + e.getMessage(), e);
    }
    return old;
  }

  /** Keeps only the current and previous jars (and in-progress downloads). */
  static void cleanup(Layout l) throws IOException {
    String cur = l.currentJar();
    String prev = l.previousJar();
    try (DirectoryStream<Path> ds = Files.newDirectoryStream(l.lib(), "homelabinv-cli-*.jar")) {
      for (Path p : ds) {
        String n = p.getFileName().toString();
        if (!n.equals(cur) && !n.equals(prev)) {
          Files.deleteIfExists(p);
        }
      }
    }
  }

  /**
   * {@code inv update rollback}: swap current.txt and previous.txt. Returns the jar now current.
   */
  public static String rollback(Layout l) {
    String cur = l.currentJar();
    String prev = l.previousJar();
    if (prev == null || prev.isEmpty() || !Files.isRegularFile(l.lib().resolve(prev))) {
      throw new UpdateException("No previous version to go back to");
    }
    try {
      writeAtomic(l.base().resolve(PREVIOUS), cur + "\n");
      writeAtomic(l.base().resolve(CURRENT), prev + "\n");
    } catch (IOException e) {
      throw new UpdateException("Rollback failed: " + e.getMessage(), e);
    }
    return prev;
  }
}
