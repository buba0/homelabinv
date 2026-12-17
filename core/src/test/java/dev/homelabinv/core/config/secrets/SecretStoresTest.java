package dev.homelabinv.core.config.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SecretStoresTest {
  @TempDir Path dir;

  /** Records commands; answers like a keychain holding {@code stored}. */
  static final class Fake implements CommandRunner {
    final List<List<String>> commands = new ArrayList<>();
    final List<String> stdins = new ArrayList<>();
    final Map<String, String> stored = new HashMap<>();
    boolean broken;

    @Override
    public Result run(List<String> command, String stdin) {
      commands.add(command);
      stdins.add(stdin);
      if (broken) {
        throw new SecretStoreException("no D-Bus session");
      }
      String joined = String.join(" ", command);
      if (joined.contains("lookup") || joined.contains("find-generic-password")) {
        String acct = command.get(command.size() - (joined.contains("lookup") ? 1 : 2));
        String v = stored.get(acct);
        return v == null ? new Result(1, "") : new Result(0, v + "\n");
      }
      if (joined.contains("secret-tool store")) {
        stored.put(command.get(command.size() - 1), stdin);
      }
      return new Result(0, "");
    }
  }

  @Test
  void fileStoreIsMode600AndRoundTrips() throws Exception {
    FileSecretStore s = new FileSecretStore(dir.resolve("x/secrets.properties"));
    assertThat(s.get("db.password")).isEmpty();
    s.put("db.password", "pä$$ wörd=1");
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(s.file())))
        .isEqualTo("rw-------");
    assertThat(s.get("db.password")).contains("pä$$ wörd=1");
    s.delete("db.password");
    assertThat(s.get("db.password")).isEmpty();
  }

  @Test
  void noKeychainToolMeansFileFallback() {
    SecretStore s =
        SecretStores.forConfig(dir.resolve("config.toml"), "auto", "Linux", "", new Fake());
    assertThat(s).isInstanceOf(FileSecretStore.class);
    assertThat(((FileSecretStore) s).file()).isEqualTo(dir.resolve("secrets.properties"));
    assertThatThrownBy(
            () -> SecretStores.forConfig(dir.resolve("config.toml"), "keychain", "Linux", "", null))
        .isInstanceOf(SecretStoreException.class);
  }

  @Test
  void fileModeNeverTouchesKeychain() throws Exception {
    Path bin = fakeTool("secret-tool");
    Fake fake = new Fake();
    SecretStore s =
        SecretStores.forConfig(dir.resolve("config.toml"), "file", "Linux", bin.toString(), fake);
    s.put("db.password", "x");
    assertThat(fake.commands).isEmpty();
    assertThat(s.get("db.password")).contains("x");
  }

  @Test
  void linuxSecretToolGetsPasswordOnStdinOnly() throws Exception {
    Path bin = fakeTool("secret-tool");
    Fake fake = new Fake();
    SecretStore s =
        SecretStores.forConfig(dir.resolve("config.toml"), "auto", "Linux", bin.toString(), fake);
    s.put("db.password", "s3cret");
    assertThat(fake.commands.get(0)).startsWith("secret-tool", "store");
    assertThat(String.join(" ", fake.commands.get(0))).doesNotContain("s3cret");
    assertThat(fake.stdins.get(0)).isEqualTo("s3cret");
    assertThat(s.get("db.password")).contains("s3cret");
    assertThat(Files.exists(dir.resolve("secrets.properties"))).isFalse();
  }

  @Test
  void brokenKeychainFallsBackToFile() throws Exception {
    Path bin = fakeTool("secret-tool");
    Fake fake = new Fake();
    fake.broken = true;
    SecretStore s =
        SecretStores.forConfig(dir.resolve("config.toml"), "auto", "Linux", bin.toString(), fake);
    s.put("db.password", "fallback-pw");
    assertThat(s.describe()).contains("secrets.properties");
    assertThat(s.get("db.password")).contains("fallback-pw");
    assertThat(Files.readString(dir.resolve("secrets.properties"))).contains("fallback-pw");
  }

  @Test
  void macosWritesHexThroughSecurityInteractive() {
    Fake fake = new Fake();
    OsKeychain k = new OsKeychain(OsKeychain.Kind.MACOS, "abc123", fake);
    k.put("db.password", "pw \"1\"");
    assertThat(fake.commands.get(0)).containsExactly("security", "-i");
    String hex = HexFormat.of().formatHex("pw \"1\"".getBytes(StandardCharsets.UTF_8));
    assertThat(fake.stdins.get(0))
        .isEqualTo("add-generic-password -U -s HomelabInv -a db.password@abc123 -X " + hex + "\n");
    fake.stored.put("db.password@abc123", "pw \"1\"");
    assertThat(k.get("db.password")).contains("pw \"1\"");
    assertThat(fake.commands.get(1))
        .containsExactly(
            "security",
            "find-generic-password",
            "-s",
            "HomelabInv",
            "-a",
            "db.password@abc123",
            "-w");
  }

  @Test
  void windowsKeepsPasswordOutOfArguments() {
    List<List<String>> seen = new ArrayList<>();
    List<String> in = new ArrayList<>();
    CommandRunner r =
        (c, stdin) -> {
          seen.add(c);
          in.add(stdin);
          return new CommandRunner.Result(
              0, Base64.getEncoder().encodeToString("wïn-pw".getBytes(StandardCharsets.UTF_8)));
        };
    OsKeychain k = new OsKeychain(OsKeychain.Kind.WINDOWS, "abc", r);
    k.put("db.password", "wïn-pw");
    assertThat(seen.get(0).get(0)).isEqualTo("powershell.exe");
    String script =
        new String(
            Base64.getDecoder().decode(seen.get(0).get(seen.get(0).size() - 1)),
            StandardCharsets.UTF_16LE);
    assertThat(script).contains("CredWrite").contains("HomelabInv:db.password@abc");
    assertThat(script).doesNotContain("wïn-pw");
    assertThat(in.get(0).strip())
        .isEqualTo(Base64.getEncoder().encodeToString("wïn-pw".getBytes(StandardCharsets.UTF_8)));
    assertThat(k.get("db.password")).contains("wïn-pw");
  }

  @Test
  void scopeDiffersPerConfigFile() {
    assertThat(SecretStores.scope(Path.of("/a/config.toml")))
        .hasSize(12)
        .isNotEqualTo(SecretStores.scope(Path.of("/b/config.toml")));
  }

  private Path fakeTool(String name) throws Exception {
    Path bin = Files.createDirectories(dir.resolve("bin"));
    Path tool = bin.resolve(name);
    Files.writeString(tool, "#!/bin/sh\nexit 1\n");
    Files.setPosixFilePermissions(tool, PosixFilePermissions.fromString("rwx------"));
    return bin;
  }
}
