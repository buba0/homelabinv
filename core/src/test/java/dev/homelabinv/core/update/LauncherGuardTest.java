package dev.homelabinv.core.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** packaging/cli/inv and update-guard.sh (SPEC-UPDATE 5.1, 5.4) against fake jars. */
class LauncherGuardTest {
  @TempDir Path dir;

  static String run(Path base, String... args) throws Exception {
    String[] cmd = new String[args.length + 1];
    cmd[0] = base.resolve("inv").toString();
    System.arraycopy(args, 0, cmd, 1, args.length);
    ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
    pb.environment().put("JAVA_HOME", System.getProperty("java.home"));
    Process p = pb.start();
    String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
    p.waitFor();
    return out;
  }

  @Test
  void launcherReadsCurrentAndGuardRollsBackAfterThreeFailedStarts() throws Exception {
    assumeTrue(!System.getProperty("os.name").startsWith("Windows"));
    Path base = dir.resolve("opt");
    Path pkg = Path.of("../packaging/cli");
    Files.createDirectories(base.resolve("lib"));
    for (String f : new String[] {"inv", "update-guard.sh"}) {
      Files.copy(pkg.resolve(f), base.resolve(f), StandardCopyOption.COPY_ATTRIBUTES);
    }
    FakeJars.make(base.resolve("lib"), "homelabinv-cli-1.4.1.jar", "1.4.1", 0);
    FakeJars.make(base.resolve("lib"), "homelabinv-cli-1.4.2.jar", "1.4.2", 1); // "crashes"
    Files.writeString(base.resolve("current.txt"), "homelabinv-cli-1.4.2.jar\n");
    Files.writeString(base.resolve("previous.txt"), "homelabinv-cli-1.4.1.jar\n");
    assertThat(run(base, "--version")).isEqualTo("1.4.2");
    // a symlink to the launcher (like ~/.local/bin/inv) finds its base
    Path link = dir.resolve("bin-inv");
    Files.createSymbolicLink(link, base.resolve("inv"));
    ProcessBuilder pb = new ProcessBuilder(link.toString(), "--version").redirectErrorStream(true);
    pb.environment().put("JAVA_HOME", System.getProperty("java.home"));
    Process lp = pb.start();
    assertThat(new String(lp.getInputStream().readAllBytes()).trim()).isEqualTo("1.4.2");

    new UpdateStatus("switched", "1.4.1", "1.4.2", 0, null, null).write(base);
    for (int i = 1; i <= 3; i++) {
      assertThat(run(base, "agent")).isEqualTo("1.4.2");
      assertThat(UpdateStatus.read(base).orElseThrow().attempts()).isEqualTo(i);
    }
    // 4th start: rolled back to 1.4.1
    assertThat(run(base, "agent")).isEqualTo("1.4.1");
    UpdateStatus s = UpdateStatus.read(base).orElseThrow();
    assertThat(s.phase()).isEqualTo("rolled_back");
    assertThat(s.to()).isEqualTo("1.4.2");
    assertThat(Files.readString(base.resolve("current.txt")).trim())
        .isEqualTo("homelabinv-cli-1.4.1.jar");
    assertThat(Files.readString(base.resolve("previous.txt")).trim())
        .isEqualTo("homelabinv-cli-1.4.2.jar");
    assertThat(Files.readString(base.resolve("update.log"))).contains("rolled back 1.4.2 -> 1.4.1");
    // phase ok: the guard leaves everything alone
    new UpdateStatus("ok", "1.4.1", "1.4.2", 1, null, null).write(base);
    assertThat(run(base, "agent")).isEqualTo("1.4.1");
    assertThat(UpdateStatus.read(base).orElseThrow().phase()).isEqualTo("ok");
  }
}
