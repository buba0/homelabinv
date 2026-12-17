package dev.homelabinv.core.update;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ed25519 check of the manifest bytes against the public key(s) compiled into the app (SPEC-UPDATE
 * 2.4, 7.1 rule 1). A file may hold several PEM blocks for key rotation; any one may sign.
 */
public final class ManifestVerifier {
  static final String RESOURCE = "/update/update-signing-pub.pem";
  private static final Pattern PEM =
      Pattern.compile("-----BEGIN PUBLIC KEY-----(.*?)-----END PUBLIC KEY-----", Pattern.DOTALL);

  private final List<PublicKey> keys;

  public ManifestVerifier(List<PublicKey> keys) {
    if (keys.isEmpty()) {
      throw new UpdateException("No update signing key in this build");
    }
    this.keys = List.copyOf(keys);
  }

  /** The keys bundled with this build. */
  public static ManifestVerifier bundled() {
    try (InputStream in = ManifestVerifier.class.getResourceAsStream(RESOURCE)) {
      if (in == null) {
        throw new UpdateException("No update signing key in this build");
      }
      return new ManifestVerifier(
          parsePem(new String(in.readAllBytes(), StandardCharsets.US_ASCII)));
    } catch (IOException e) {
      throw new UpdateException("Can't read the update signing key", e);
    }
  }

  public static List<PublicKey> parsePem(String pem) {
    List<PublicKey> out = new ArrayList<>();
    Matcher m = PEM.matcher(pem);
    try {
      KeyFactory kf = KeyFactory.getInstance("Ed25519");
      while (m.find()) {
        byte[] der = Base64.getMimeDecoder().decode(m.group(1).trim());
        out.add(kf.generatePublic(new X509EncodedKeySpec(der)));
      }
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new UpdateException("Bad update signing key: " + e.getMessage(), e);
    }
    return out;
  }

  /** True when any trusted key signed exactly these bytes. {@code sigFile} is base64 text. */
  public boolean verify(byte[] manifest, byte[] sigFile) {
    byte[] sig;
    try {
      sig = Base64.getMimeDecoder().decode(new String(sigFile, StandardCharsets.US_ASCII).trim());
    } catch (IllegalArgumentException e) {
      return false;
    }
    for (PublicKey k : keys) {
      try {
        Signature s = Signature.getInstance("Ed25519");
        s.initVerify(k);
        s.update(manifest);
        if (s.verify(sig)) {
          return true;
        }
      } catch (GeneralSecurityException e) {
        // try the next key
      }
    }
    return false;
  }

  /**
   * Verifies and parses; also checks the manifest's version equals the release tag (7.1 rule 2).
   */
  public ReleaseManifest verified(byte[] manifest, byte[] sigFile, String tag) {
    if (!verify(manifest, sigFile)) {
      throw new UpdateException(
          (tag == null ? "The release" : tag) + " is not a valid signed release");
    }
    ReleaseManifest m = ReleaseManifest.parse(manifest);
    if (tag != null) {
      String t = tag.startsWith("v") ? tag.substring(1) : tag;
      if (!t.equals(m.version())) {
        throw new UpdateException(
            "Manifest version " + m.version() + " doesn't match the release tag " + tag);
      }
    }
    return m;
  }
}
