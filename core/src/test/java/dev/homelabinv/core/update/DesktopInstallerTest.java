package dev.homelabinv.core.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * SPEC-UPDATE 4.2–4.4: layout detection, unpacking (modes, zip-slip, symlinks), the swap script.
 */
class DesktopInstallerTest {
  @TempDir Path dir;

  static byte[] appJar(String version) throws Exception {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    try (JarOutputStream j = new JarOutputStream(b)) {
      j.putNextEntry(new JarEntry("version.properties"));
      j.write(("version=" + version + "\nschema_version=3\n").getBytes(StandardCharsets.UTF_8));
      j.closeEntry();
    }
    return b.toByteArray();
  }

  interface TarBody {
    void add(TarArchiveOutputStream t) throws Exception;
  }

  static Path tgz(Path f, TarBody body) throws Exception {
    try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(f));
        TarArchiveOutputStream t = new TarArchiveOutputStream(o)) {
      t.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
      body.add(t);
    }
    return f;
  }

  static void file(TarArchiveOutputStream t, String name, byte[] data, int mode) throws Exception {
    TarArchiveEntry e = new TarArchiveEntry(name);
    e.setSize(data.length);
    e.setMode(mode);
    t.putArchiveEntry(e);
    t.write(data);
    t.closeArchiveEntry();
  }

  @Test
  void detectsManagedAndUnmanagedInstalls() throws Exception {
    Path base = dir.resolve("share/homelabinv");
    Files.createDirectories(base.resolve("app/bin"));
    InstallLayout l = InstallLayout.detect(base.resolve("app/bin/HomelabInv").toString(), "linux");
    assertThat(l.managed()).isTrue();
    assertThat(l.base()).isEqualTo(base.toAbsolutePath());
    assertThat(InstallLayout.detect(null, "linux").kind()).isEqualTo(InstallLayout.Kind.JAR);
    assertThat(InstallLayout.detect("/opt/homelabinv/bin/homelabinv", "linux").kind())
        .isEqualTo(InstallLayout.Kind.DEB);
    assertThat(
            InstallLayout.detect("C:\\Program Files\\HomelabInv\\HomelabInv.exe", "windows").kind())
        .isEqualTo(InstallLayout.Kind.MSI);
    Path mac = dir.resolve("Applications/HomelabInv/HomelabInv.app/Contents/MacOS");
    Files.createDirectories(mac);
    InstallLayout m = InstallLayout.detect(mac.resolve("HomelabInv").toString(), "macos");
    assertThat(m.managed()).isTrue();
    assertThat(m.appNew().getFileName().toString()).isEqualTo("HomelabInv.app.new");
  }

  @Test
  void unpacksKeepingModesAndChecksTheVersion() throws Exception {
    assumeTrue(!System.getProperty("os.name").startsWith("Windows"));
    Path base = dir.resolve("base");
    Files.createDirectories(base.resolve("app/bin"));
    InstallLayout l = InstallLayout.detect(base.resolve("app/bin/HomelabInv").toString(), "linux");
    Path a =
        tgz(
            dir.resolve("good.tar.gz"),
            t -> {
              file(t, "app/bin/HomelabInv", "#!/bin/sh\necho hi\n".getBytes(), 0755);
              file(t, "app/lib/runtime/bin/java", "x".getBytes(), 0755);
              file(t, "app/lib/app/homelabinv-desktop.jar", appJar("1.4.2"), 0644);
              file(t, "install.sh", "#!/bin/sh\n".getBytes(), 0755);
            });
    DesktopInstaller.unpack(l, a, "1.4.1", "1.4.2", "linux");
    assertThat(Files.isExecutable(l.appNew().resolve("bin/HomelabInv"))).isTrue();
    assertThat(Files.isExecutable(l.appNew().resolve("lib/runtime/bin/java"))).isTrue();
    assertThat(
            PosixFilePermissions.toString(
                Files.getPosixFilePermissions(
                    l.appNew().resolve("lib/app/homelabinv-desktop.jar"))))
        .isEqualTo("rw-r--r--");
    assertThat(UpdateStatus.read(base).orElseThrow().phase()).isEqualTo("ready");
    // wrong version inside → refused
    Path wrong =
        tgz(
            dir.resolve("wrong.tar.gz"),
            t -> {
              file(t, "app/bin/HomelabInv", "#!/bin/sh\n".getBytes(), 0755);
              file(t, "app/lib/app/homelabinv-desktop.jar", appJar("1.4.0"), 0644);
            });
    assertThatThrownBy(() -> DesktopInstaller.unpack(l, wrong, "1.4.1", "1.4.2", "linux"))
        .hasMessageContaining("expected 1.4.2");
    // zip-slip
    Path slip =
        tgz(dir.resolve("slip.tar.gz"), t -> file(t, "app/../../evil.sh", "x".getBytes(), 0755));
    assertThatThrownBy(() -> DesktopInstaller.unpack(l, slip, "1.4.1", "1.4.2", "linux"))
        .hasMessageContaining("outside");
    assertThat(Files.exists(dir.resolve("evil.sh"))).isFalse();
    // symlink escaping the app
    Path link =
        tgz(
            dir.resolve("link.tar.gz"),
            t -> {
              TarArchiveEntry e = new TarArchiveEntry("app/lib/x", TarArchiveEntry.LF_SYMLINK);
              e.setLinkName("../../../../etc/passwd");
              t.putArchiveEntry(e);
              t.closeArchiveEntry();
            });
    assertThatThrownBy(() -> DesktopInstaller.unpack(l, link, "1.4.1", "1.4.2", "linux"))
        .hasMessageContaining("symlink");
    // zip-slip in a zip too
    Path z = dir.resolve("slip.zip");
    try (ZipOutputStream zo = new ZipOutputStream(Files.newOutputStream(z))) {
      zo.putNextEntry(new ZipEntry("app/../../../evil2"));
      zo.write(1);
      zo.closeEntry();
    }
    assertThatThrownBy(() -> DesktopInstaller.unpack(l, z, "1.4.1", "1.4.2", "linux"))
        .hasMessageContaining("outside");
  }

  // ---- the swap script ----

  static void launcher(Path app, String body) throws Exception {
    Path f = app.resolve("bin/HomelabInv");
    Files.createDirectories(f.getParent());
    Files.writeString(
        f, "#!/bin/sh\nBASE=\"$(cd \"$(dirname \"$0\")/../..\" && pwd)\"\n" + body + "\n");
    f.toFile().setExecutable(true);
  }

  Path fakeInstall(String newBody) throws Exception {
    Path base = Files.createTempDirectory(dir, "inst");
    launcher(base.resolve("app"), "echo \"old $*\" >> \"$BASE/started\"");
    launcher(base.resolve("app.new"), newBody);
    return base;
  }

  static int swap(Path base, long pid, String mode, int timeout) throws Exception {
    Path script = Files.createTempFile("swap", ".sh");
    try (InputStream in = DesktopInstaller.class.getResourceAsStream("/update/swap.sh")) {
      Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
    }
    ProcessBuilder pb =
        new ProcessBuilder(
                "/bin/sh",
                script.toString(),
                base.toString(),
                String.valueOf(pid),
                "1.4.2",
                "app",
                mode)
            .redirectErrorStream(true)
            .redirectOutput(base.resolve("update.log").toFile());
    pb.environment().put("HLINV_SWAP_TIMEOUT", String.valueOf(timeout));
    pb.environment().put("HLINV_SWAP_WAITS", "6");
    Process p = pb.start();
    return p.waitFor();
  }

  static long deadPid() throws Exception {
    Process p = new ProcessBuilder("true").start();
    p.waitFor();
    return p.pid();
  }

  @Test
  void swapScriptSuccessFailureAndStuckOldApp() throws Exception {
    assumeTrue(!System.getProperty("os.name").startsWith("Windows"));
    // success: the new app reports ok
    Path ok =
        fakeInstall(
            "echo \"new $*\" >> \"$BASE/started\"; printf '{\"phase\":\"ok\"}' > \"$BASE/update-status.json\"");
    assertThat(swap(ok, deadPid(), "start", 10)).isZero();
    assertThat(Files.readString(ok.resolve("started"))).contains("new --post-update 1.4.2");
    assertThat(Files.exists(ok.resolve("app.old/bin/HomelabInv"))).isTrue();
    assertThat(Files.exists(ok.resolve("app.new"))).isFalse();

    // the new app exits before "ok": rolled back, old app started with --update-failed
    Path bad = fakeInstall("exit 3");
    assertThat(swap(bad, deadPid(), "start", 10)).isEqualTo(12);
    Thread.sleep(500);
    assertThat(Files.readString(bad.resolve("started"))).contains("old --update-failed 1.4.2");
    assertThat(Files.exists(bad.resolve("app.failed/bin/HomelabInv"))).isTrue();
    assertThat(UpdateStatus.read(bad).orElseThrow().phase()).isEqualTo("rolled_back");
    assertThat(Files.readString(bad.resolve("update.log"))).contains("exited before it was ready");

    // the old app never exits: nothing changes
    Process stuck = new ProcessBuilder("sleep", "30").start();
    try {
      Path s = fakeInstall("true");
      assertThat(swap(s, stuck.pid(), "start", 10)).isEqualTo(10);
      assertThat(Files.exists(s.resolve("app.new/bin/HomelabInv"))).isTrue();
      assertThat(Files.exists(s.resolve("app.old"))).isFalse();
    } finally {
      stuck.destroy();
    }

    // verify-only mode passes the flag; rollback mode swaps back
    Path v =
        fakeInstall(
            "echo \"new $*\" >> \"$BASE/started\"; printf '{\"phase\":\"ok\"}' > \"$BASE/update-status.json\"");
    assertThat(swap(v, deadPid(), "verify", 10)).isZero();
    assertThat(Files.readString(v.resolve("started"))).contains("--verify-only");
    assertThat(swap(v, deadPid(), "rollback", 10)).isZero();
    Thread.sleep(300);
    assertThat(Files.readString(v.resolve("started"))).contains("old");
    assertThat(Files.readString(v.resolve("app.old/bin/HomelabInv"))).contains("new");
  }
}
