package dev.homelabinv.core.update;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.EncryptedPrivateKeyInfo;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Signs an update manifest offline with the Ed25519 private key (RELEASE-PREP 6.2 option A, {@code
 * inv release sign}). The output is what {@link ManifestVerifier} reads: one line of base64.
 *
 * <p>Keys are PKCS#8 PEM as written by {@code openssl genpkey -algorithm ed25519}, plain ({@code
 * BEGIN PRIVATE KEY}) or passphrase-protected ({@code BEGIN ENCRYPTED PRIVATE KEY}, e.g. {@code
 * openssl pkey -aes256}).
 */
public final class ManifestSigner {
  private static final Pattern PEM =
      Pattern.compile(
          "-----BEGIN (ENCRYPTED )?PRIVATE KEY-----(.*?)-----END (?:ENCRYPTED )?PRIVATE KEY-----",
          Pattern.DOTALL);

  private final PrivateKey key;

  public ManifestSigner(PrivateKey key) {
    if (!"Ed25519".equals(key.getAlgorithm()) && !"EdDSA".equals(key.getAlgorithm())) {
      throw new UpdateException("The update signing key must be Ed25519");
    }
    this.key = key;
  }

  /** True when the PEM text holds a passphrase-protected key. */
  public static boolean isEncrypted(String pem) {
    Matcher m = PEM.matcher(pem);
    return m.find() && m.group(1) != null;
  }

  /**
   * Reads an Ed25519 private key from PEM text. {@code passphrase} is needed only for an encrypted
   * key and is cleared afterwards by the caller.
   */
  public static PrivateKey readPrivateKey(String pem, char[] passphrase) {
    Matcher m = PEM.matcher(pem);
    if (!m.find()) {
      throw new UpdateException(
          "No PKCS#8 private key in the key file (expected -----BEGIN PRIVATE KEY-----)");
    }
    byte[] der;
    try {
      der = Base64.getMimeDecoder().decode(m.group(2).trim());
    } catch (IllegalArgumentException e) {
      throw new UpdateException("The key file is not valid PEM");
    }
    try {
      PKCS8EncodedKeySpec spec;
      if (m.group(1) != null) {
        if (passphrase == null || passphrase.length == 0) {
          throw new UpdateException("The key is encrypted: a passphrase is needed");
        }
        EncryptedPrivateKeyInfo info = new EncryptedPrivateKeyInfo(der);
        PBEKeySpec pbe = new PBEKeySpec(passphrase);
        try {
          SecretKey sk = SecretKeyFactory.getInstance(info.getAlgName()).generateSecret(pbe);
          Cipher c = Cipher.getInstance(info.getAlgName());
          c.init(Cipher.DECRYPT_MODE, sk, info.getAlgParameters());
          spec = info.getKeySpec(c);
        } finally {
          pbe.clearPassword();
        }
      } else {
        spec = new PKCS8EncodedKeySpec(der);
      }
      return KeyFactory.getInstance("Ed25519").generatePrivate(spec);
    } catch (GeneralSecurityException | java.io.IOException e) {
      // no key material in the message
      throw new UpdateException(
          m.group(1) != null
              ? "Can't decrypt the key (wrong passphrase or unsupported encryption)"
              : "The key file doesn't hold an Ed25519 private key");
    } finally {
      Arrays.fill(der, (byte) 0);
    }
  }

  /** The Ed25519 signature of exactly these bytes, as base64 text without a line break. */
  public String sign(byte[] manifest) {
    try {
      Signature s = Signature.getInstance("Ed25519");
      s.initSign(key);
      s.update(manifest);
      return Base64.getEncoder().encodeToString(s.sign());
    } catch (GeneralSecurityException e) {
      throw new UpdateException("Signing failed: " + e.getMessage(), e);
    }
  }

  /** {@link #sign} as the bytes of a {@code .sig} file. */
  public byte[] signatureFile(byte[] manifest) {
    return sign(manifest).getBytes(StandardCharsets.US_ASCII);
  }
}
