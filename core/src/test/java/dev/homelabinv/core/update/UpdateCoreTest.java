package dev.homelabinv.core.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Phase 11 unit tests: signature, versions, platform, SafeHttp, Downloader, JarInstaller. */
class UpdateCoreTest {
  @TempDir static Path dir;
  static FakeGitHub gh;
  static KeyPair key;

  @BeforeAll
  static void setUp() throws Exception {
    gh = new FakeGitHub(dir);
    key = FakeGitHub.keyPair();
  }

  @AfterAll
  static void tearDown() {
    gh.close();
  }

  static String manifest(String version, String sha, long size) {
    return """
        {"format":1,"version":"%s","channel":"stable","released_at":"2026-12-06T10:15:00Z",
         "schema_version":3,"min_schema_version":3,"min_update_from":"1.2.0","critical":false,
         "agent_auto_update":true,"notes_markdown":"### Fixed\\n- things",
         "assets":[{"name":"homelabinv-cli-%s.jar","kind":"cli_jar","os":"any","arch":"any",
                    "size":%d,"sha256":"%s"},
                   {"name":"homelabinv-desktop-%s-linux-x64.tar.gz","kind":"desktop_image",
                    "os":"linux","arch":"x64","size":10,"sha256":"%s"}]}
        """
        .formatted(version, version, size, sha, version, "0".repeat(64));
  }

  @Test
  void signatureChecks() throws Exception {
    byte[] m = manifest("1.4.2", "a".repeat(64), 100).getBytes(StandardCharsets.UTF_8);
    byte[] sig = FakeGitHub.sign(key.getPrivate(), m);
    ManifestVerifier v = new ManifestVerifier(List.of(key.getPublic()));
    assertThat(v.verified(m, sig, "v1.4.2").version()).isEqualTo("1.4.2");
    byte[] changed = m.clone();
    changed[20] ^= 1;
    assertThat(v.verify(changed, sig)).isFalse();
    KeyPair other = FakeGitHub.keyPair();
    assertThat(v.verify(m, FakeGitHub.sign(other.getPrivate(), m))).isFalse();
    assertThatThrownBy(() -> v.verified(m, sig, "v1.4.3")).hasMessageContaining("doesn't match");
    assertThatThrownBy(() -> v.verified(m, "garbage!".getBytes(), "v1.4.2"))
        .hasMessageContaining("not a valid signed release");
    // rotation: either key in the list may sign
    ManifestVerifier two = new ManifestVerifier(List.of(other.getPublic(), key.getPublic()));
    assertThat(two.verify(m, sig)).isTrue();
    // PEM round trip
    String pem =
        "-----BEGIN PUBLIC KEY-----\n"
            + java.util.Base64.getMimeEncoder().encodeToString(key.getPublic().getEncoded())
            + "\n-----END PUBLIC KEY-----\n";
    assertThat(new ManifestVerifier(ManifestVerifier.parsePem(pem)).verify(m, sig)).isTrue();
    // the bundled key loads
    assertThat(ManifestVerifier.bundled()).isNotNull();
  }

  @Test
  void manifestFormatAndAssets() {
    assertThatThrownBy(
            () ->
                ReleaseManifest.parse(
                    "{\"format\":2,\"version\":\"1.0.0\",\"assets\":[]}".getBytes()))
        .hasMessageContaining("Unknown manifest format");
    assertThatThrownBy(
            () ->
                ReleaseManifest.parse(
                    manifest("1.4.2", "a".repeat(64), 1)
                        .replace("homelabinv-cli-1.4.2.jar", "../evil.jar")
                        .getBytes()))
        .hasMessageContaining("invalid");
    ReleaseManifest m = ReleaseManifest.parse(manifest("1.4.2", "a".repeat(64), 1).getBytes());
    assertThat(m.cliJar()).isPresent();
    assertThat(m.desktopImage(Platform.of("Linux", "amd64"))).isPresent();
    assertThat(m.desktopImage(Platform.of("Windows 11", "amd64"))).isEmpty();
  }

  @Test
  void versionsAndPlatforms() {
    assertThat(AppVersion.parseVersion("1.10.0").isGreaterThan(AppVersion.parseVersion("1.9.3")))
        .isTrue();
    assertThat(
            AppVersion.parseVersion("1.5.0").isGreaterThan(AppVersion.parseVersion("1.5.0-rc.1")))
        .isTrue();
    assertThat(
            AppVersion.parseVersion("1.5.0-rc.1")
                .isGreaterThan(AppVersion.parseVersion("1.5.0-beta.2")))
        .isTrue();
    assertThat(AppVersion.parseVersion("v1.4.2").getMajor()).isEqualTo(1);
    assertThat(Platform.of("Linux", "amd64")).isEqualTo(new Platform("linux", "x64"));
    assertThat(Platform.of("Mac OS X", "aarch64")).isEqualTo(new Platform("macos", "aarch64"));
    assertThat(Platform.of("Windows 10", "x86_64")).isEqualTo(new Platform("windows", "x64"));
    assertThat(Platform.of("Linux", "arm64").arch()).isEqualTo("aarch64");
    assertThat(AppVersion.current().schemaVersion())
        .isEqualTo(dev.homelabinv.core.db.Schema.EXPECTED_VERSION);
  }

  @Test
  void safeHttpRules() {
    SafeHttp http = gh.http("tok-123");
    gh.routes.put("/hello", ex -> FakeGitHub.send(ex, 200, "hi".getBytes(), Map.of()));
    gh.routes.put(
        "/to-other",
        ex -> FakeGitHub.send(ex, 302, new byte[0], Map.of("Location", gh.otherBase() + "/hello")));
    gh.routes.put(
        "/to-evil",
        ex -> FakeGitHub.send(ex, 302, new byte[0], Map.of("Location", "https://evil.example/x")));
    gh.routes.put(
        "/to-http",
        ex ->
            FakeGitHub.send(
                ex,
                302,
                new byte[0],
                Map.of("Location", "http://localhost:" + gh.port() + "/hello")));
    gh.routes.put(
        "/loop", ex -> FakeGitHub.send(ex, 302, new byte[0], Map.of("Location", "/loop")));
    gh.routes.put("/big", ex -> FakeGitHub.send(ex, 200, new byte[5000], Map.of()));
    gh.authSeen.clear();
    assertThat(new String(http.get(URI.create(gh.base() + "/hello"), Map.of(), 100).body()))
        .isEqualTo("hi");
    assertThat(gh.authSeen).hasSize(1); // the token goes to the API host
    gh.authSeen.clear();
    assertThat(http.get(URI.create(gh.base() + "/to-other"), Map.of(), 100).status())
        .isEqualTo(200);
    assertThat(gh.authSeen).hasSize(1).allMatch(s -> s.startsWith("localhost")); // not forwarded
    assertThatThrownBy(() -> http.get(URI.create(gh.base() + "/to-evil"), Map.of(), 100))
        .hasMessageContaining("evil.example");
    assertThatThrownBy(() -> http.get(URI.create(gh.base() + "/to-http"), Map.of(), 100))
        .hasMessageContaining("non-HTTPS");
    assertThatThrownBy(() -> http.get(URI.create(gh.base() + "/loop"), Map.of(), 100))
        .hasMessageContaining("Too many redirects");
    assertThatThrownBy(() -> http.get(URI.create(gh.base() + "/big"), Map.of(), 1000))
        .hasMessageContaining("larger than");
    assertThatThrownBy(() -> http.get(URI.create("http://localhost:1/x"), Map.of(), 10))
        .hasMessageContaining("non-HTTPS");
    // production allow-list refuses anything but GitHub
    assertThatThrownBy(
            () -> SafeHttp.github(null, null, "t").check(URI.create("https://example.com/")))
        .hasMessageContaining("not a GitHub host");
  }

  @Test
  void rateLimitAnd304() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    gh.routes.put(
        "/repos/o/r/releases/latest",
        ex -> {
          int n = calls.incrementAndGet();
          if (n == 1) {
            FakeGitHub.send(
                ex,
                200,
                "{\"tag_name\":\"v1.0.0\",\"assets\":[]}".getBytes(),
                Map.of("ETag", "\"e1\""));
          } else if ("\"e1\"".equals(ex.getRequestHeaders().getFirst("If-None-Match")) && n == 2) {
            FakeGitHub.send(ex, 304, new byte[0], Map.of());
          } else {
            FakeGitHub.send(
                ex,
                403,
                "{}".getBytes(),
                Map.of("X-RateLimit-Remaining", "0", "X-RateLimit-Reset", "2000000000"));
          }
        });
    GitHubReleases r = new GitHubReleases(gh.http(null), gh.base(), "o/r");
    var f1 = r.latest("stable", null);
    assertThat(f1.release().tag()).isEqualTo("v1.0.0");
    assertThat(f1.etag()).isEqualTo("\"e1\"");
    assertThat(r.latest("stable", "\"e1\"").notModified()).isTrue();
    var f3 = r.latest("stable", "\"e1\"");
    assertThat(f3.rateLimitReset()).isEqualTo(java.time.Instant.ofEpochSecond(2_000_000_000L));
  }

  @Test
  void downloaderResumesAndVerifies() throws Exception {
    byte[] data = new byte[200_000];
    new java.util.Random(1).nextBytes(data);
    String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    AtomicInteger hits = new AtomicInteger();
    gh.routes.put(
        "/asset",
        ex -> {
          String range = ex.getRequestHeaders().getFirst("Range");
          if (hits.incrementAndGet() == 1) {
            // cut the connection half way
            ex.sendResponseHeaders(200, data.length);
            ex.getResponseBody().write(data, 0, 80_000);
            ex.getResponseBody().flush();
            ex.getHttpContext().getServer();
            ex.close();
            return;
          }
          int from = range == null ? 0 : Integer.parseInt(range.replaceAll("\\D+(\\d+)-.*", "$1"));
          byte[] rest = java.util.Arrays.copyOfRange(data, from, data.length);
          FakeGitHub.send(ex, range == null ? 200 : 206, rest, Map.of());
        });
    ReleaseManifest.Asset a =
        new ReleaseManifest.Asset("x.bin", "cli_jar", "any", "any", data.length, sha);
    Downloader d = new Downloader(gh.http(null));
    Path out = dir.resolve("dl");
    assertThatThrownBy(() -> d.fetch(URI.create(gh.base() + "/asset"), Map.of(), a, out, null))
        .isInstanceOf(UpdateException.class);
    assertThat(Files.size(out.resolve("x.bin.part"))).isPositive().isLessThan(data.length);
    Path got = d.fetch(URI.create(gh.base() + "/asset"), Map.of(), a, out, null);
    assertThat(Files.readAllBytes(got)).isEqualTo(data);
    assertThat(Files.exists(out.resolve("x.bin.part"))).isFalse();
    // hash mismatch deletes the file
    ReleaseManifest.Asset bad =
        new ReleaseManifest.Asset("y.bin", "cli_jar", "any", "any", data.length, "b".repeat(64));
    assertThatThrownBy(() -> d.fetch(URI.create(gh.base() + "/asset"), Map.of(), bad, out, null))
        .hasMessageContaining("corrupted");
    assertThat(Files.exists(out.resolve("y.bin.part"))).isFalse();
    // a body larger than the manifest size is cut off
    ReleaseManifest.Asset small =
        new ReleaseManifest.Asset("z.bin", "cli_jar", "any", "any", 1000, sha);
    assertThatThrownBy(() -> d.fetch(URI.create(gh.base() + "/asset"), Map.of(), small, out, null))
        .hasMessageContaining("larger");
    ByteArrayOutputStream sink = new ByteArrayOutputStream();
    assertThat(sink.size()).isZero();
  }

  @Test
  void jarInstallerSmokeTestSwitchAndRollback() throws Exception {
    Path base = dir.resolve("cli");
    Path lib = base.resolve("lib");
    FakeJars.make(lib, "homelabinv-cli-1.4.1.jar", "1.4.1", 0);
    Files.writeString(base.resolve("current.txt"), "homelabinv-cli-1.4.1.jar\n");
    JarInstaller.Layout l =
        JarInstaller.detect(lib.resolve("homelabinv-cli-1.4.1.jar")).orElseThrow();
    String java = JarInstaller.javaExe();
    // a broken new jar keeps the old one
    FakeJars.make(lib, "homelabinv-cli-1.4.2.jar", "boom", 1);
    assertThatThrownBy(() -> JarInstaller.install(l, "1.4.2", java))
        .hasMessageContaining("start test");
    assertThat(l.currentJar()).isEqualTo("homelabinv-cli-1.4.1.jar");
    // a good one switches; the old one becomes previous
    FakeJars.make(lib, "homelabinv-cli-1.4.2.jar", "1.4.2", 0);
    assertThat(JarInstaller.install(l, "1.4.2", java)).isEqualTo("homelabinv-cli-1.4.1.jar");
    assertThat(l.currentJar()).isEqualTo("homelabinv-cli-1.4.2.jar");
    assertThat(l.previousJar()).isEqualTo("homelabinv-cli-1.4.1.jar");
    // a third version: only current and previous jars remain
    FakeJars.make(lib, "homelabinv-cli-1.4.3.jar", "1.4.3", 0);
    JarInstaller.install(l, "1.4.3", java);
    assertThat(Files.exists(lib.resolve("homelabinv-cli-1.4.1.jar"))).isFalse();
    assertThat(JarInstaller.rollback(l)).isEqualTo("homelabinv-cli-1.4.2.jar");
    assertThat(l.currentJar()).isEqualTo("homelabinv-cli-1.4.2.jar");
    assertThat(l.previousJar()).isEqualTo("homelabinv-cli-1.4.3.jar");
    assertThat(Files.exists(base.resolve("current.txt.tmp"))).isFalse();
  }
}
