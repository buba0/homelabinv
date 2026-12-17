package dev.homelabinv.core.update;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.testing.TestSigningKeys;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@code inv release sign}'s core: keys are generated here, never read from disk. */
class ManifestSignerTest {
  static final byte[] MANIFEST =
      "{\"format\":1,\"version\":\"1.2.0\"}\n".getBytes(StandardCharsets.UTF_8);

  static KeyPair keyPair() {
    return TestSigningKeys.ed25519();
  }

  static String pem(String type, byte[] der) {
    return TestSigningKeys.pem(type, der);
  }

  static String encryptedPem(KeyPair kp, char[] pass) throws Exception {
    return TestSigningKeys.encryptedPrivatePem(kp, pass);
  }

  @Test
  void signatureVerifiesWithTheMatchingPublicKeyOnly() throws Exception {
    KeyPair kp = keyPair();
    String priv = pem("PRIVATE KEY", kp.getPrivate().getEncoded());
    byte[] sig =
        new ManifestSigner(ManifestSigner.readPrivateKey(priv, null)).signatureFile(MANIFEST);

    assertThat(new String(sig, StandardCharsets.US_ASCII)).doesNotContain("\n");
    assertThat(new ManifestVerifier(List.of(kp.getPublic())).verify(MANIFEST, sig)).isTrue();
    // through the same PEM parsing the app uses for its bundled key
    String pub = pem("PUBLIC KEY", kp.getPublic().getEncoded());
    assertThat(new ManifestVerifier(ManifestVerifier.parsePem(pub)).verify(MANIFEST, sig)).isTrue();
    // a changed manifest, or another key, doesn't verify
    byte[] changed = MANIFEST.clone();
    changed[changed.length - 3] = '1';
    assertThat(new ManifestVerifier(List.of(kp.getPublic())).verify(changed, sig)).isFalse();
    assertThat(new ManifestVerifier(List.of(keyPair().getPublic())).verify(MANIFEST, sig))
        .isFalse();
    // the key built into the app is not this test key
    assertThat(ManifestVerifier.bundled().verify(MANIFEST, sig)).isFalse();
  }

  @Test
  void encryptedKeyNeedsTheRightPassphrase() throws Exception {
    KeyPair kp = keyPair();
    String enc = encryptedPem(kp, "s3cret phrase".toCharArray());
    assertThat(ManifestSigner.isEncrypted(enc)).isTrue();

    byte[] sig =
        new ManifestSigner(ManifestSigner.readPrivateKey(enc, "s3cret phrase".toCharArray()))
            .signatureFile(MANIFEST);
    assertThat(new ManifestVerifier(List.of(kp.getPublic())).verify(MANIFEST, sig)).isTrue();

    assertThatThrownBy(() -> ManifestSigner.readPrivateKey(enc, "wrong".toCharArray()))
        .isInstanceOf(UpdateException.class)
        .hasMessageContaining("passphrase");
    assertThatThrownBy(() -> ManifestSigner.readPrivateKey(enc, null))
        .isInstanceOf(UpdateException.class)
        .hasMessageContaining("passphrase is needed");
  }

  @Test
  void rejectsWhatIsNotAnEd25519PrivateKey() throws Exception {
    String pub = pem("PUBLIC KEY", keyPair().getPublic().getEncoded());
    assertThatThrownBy(() -> ManifestSigner.readPrivateKey(pub, null))
        .isInstanceOf(UpdateException.class)
        .hasMessageContaining("No PKCS#8 private key");

    KeyPair rsa = KeyPairGenerator.getInstance("RSA").generateKeyPair();
    String rsaPem = pem("PRIVATE KEY", rsa.getPrivate().getEncoded());
    assertThatThrownBy(() -> ManifestSigner.readPrivateKey(rsaPem, null))
        .isInstanceOf(UpdateException.class)
        .hasMessageContaining("Ed25519");
    assertThatThrownBy(() -> new ManifestSigner(rsa.getPrivate()))
        .isInstanceOf(UpdateException.class);
  }
}
