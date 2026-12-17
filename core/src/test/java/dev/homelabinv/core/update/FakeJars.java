package dev.homelabinv.core.update;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import javax.tools.ToolProvider;

/** Tiny runnable jars standing in for homelabinv-cli: print a version, or fail. */
final class FakeJars {
  private FakeJars() {}

  /** A jar whose {@code --version} prints {@code printed} and exits with {@code exit}. */
  static Path make(Path dir, String name, String printed, int exit) throws Exception {
    Path src = Files.createTempDirectory("fakejar");
    Path java = src.resolve("Main.java");
    Files.writeString(
        java,
        "public class Main { public static void main(String[] a) { System.out.println(\""
            + printed
            + "\"); System.exit("
            + exit
            + "); } }");
    int rc =
        ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, "-d", src.toString(), java.toString());
    if (rc != 0) {
      throw new IllegalStateException("javac failed");
    }
    Manifest mf = new Manifest();
    mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    mf.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "Main");
    Files.createDirectories(dir);
    Path jar = dir.resolve(name);
    try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), mf)) {
      out.putNextEntry(new JarEntry("Main.class"));
      out.write(Files.readAllBytes(src.resolve("Main.class")));
      out.closeEntry();
      out.putNextEntry(new JarEntry("version.properties"));
      out.write(("version=" + printed + "\n").getBytes(StandardCharsets.UTF_8));
      out.closeEntry();
    }
    return jar;
  }
}
