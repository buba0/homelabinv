package dev.homelabinv.core.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.testing.TestDb;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** RELEASE-PREP 4.2: update.repo / update.public_key / update.enabled from config.toml. */
class UpdateSourceTest {
  @TempDir Path dir;

  @AfterEach
  void reset() {
    UpdateSource.reset();
  }

  @Test
  void defaultsAreTheOfficialRepoAndBundledKey() {
    UpdateSource.Local l = UpdateSource.from(AppConfig.ofValues(Map.of()));
    assertThat(l).isEqualTo(UpdateSource.Local.NONE);
    assertThat(UpdateChecker.DEFAULT_REPO).isEqualTo(Upstream.REPO);
    assertThat(UpdateSource.verifier(l)).isNotNull();
  }

  @Test
  void configValuesAndBadRepo() {
    UpdateSource.Local l =
        UpdateSource.from(
            AppConfig.ofValues(Map.of("update.repo", "someone/fork", "update.enabled", "false")));
    assertThat(l.repo()).contains("someone/fork");
    assertThat(l.enabled()).contains(false);
    assertThatThrownBy(
            () -> UpdateSource.from(AppConfig.ofValues(Map.of("update.repo", "not a repo"))))
        .isInstanceOf(UpdateException.class);
  }

  @Test
  void ownKeyFromAFileVerifiesOwnSignatures() throws Exception {
    KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    String pem =
        "-----BEGIN PUBLIC KEY-----\n"
            + Base64.getMimeEncoder().encodeToString(kp.getPublic().getEncoded())
            + "\n-----END PUBLIC KEY-----\n";
    Path key = dir.resolve("fork-pub.pem");
    Files.writeString(key, pem);
    byte[] data = "{\"format\":1}".getBytes(StandardCharsets.UTF_8);
    Signature s = Signature.getInstance("Ed25519");
    s.initSign(kp.getPrivate());
    s.update(data);
    byte[] sig = Base64.getEncoder().encode(s.sign());
    ManifestVerifier fork =
        UpdateSource.verifier(
            new UpdateSource.Local(
                Optional.empty(), Optional.empty(), Optional.of(key.toString())));
    assertThat(fork.verify(data, sig)).isTrue();
    assertThat(ManifestVerifier.bundled().verify(data, sig)).isFalse();
    ManifestVerifier inline =
        UpdateSource.verifier(
            new UpdateSource.Local(Optional.empty(), Optional.empty(), Optional.of(pem)));
    assertThat(inline.verify(data, sig)).isTrue();
  }

  @Test
  void configWinsOverSharedSettingsAndTokenStillWorks() {
    try (TestDb t = TestDb.fresh("updsrc")) {
      t.sql(
          "INSERT INTO settings (setting_key, value) VALUES"
              + " ('update.repo', CAST('\"team/private-inv\"' AS JSON)),"
              + " ('update.github_token', CAST('\"tok-for-tests\"' AS JSON))"
              + " ON DUPLICATE KEY UPDATE value = VALUES(value)");
      UpdateChecker.Settings shared = t.db.jdbi().withHandle(UpdateChecker::settings);
      assertThat(shared.repo()).isEqualTo("team/private-inv");
      assertThat(shared.token()).isEqualTo("tok-for-tests");
      UpdateSource.configure(
          AppConfig.ofValues(Map.of("update.repo", "me/fork", "update.enabled", "false")));
      UpdateChecker.Settings local = t.db.jdbi().withHandle(UpdateChecker::settings);
      assertThat(local.repo()).isEqualTo("me/fork");
      assertThat(local.enabled()).isFalse();
      assertThat(local.token()).isEqualTo("tok-for-tests");
    }
  }
}
