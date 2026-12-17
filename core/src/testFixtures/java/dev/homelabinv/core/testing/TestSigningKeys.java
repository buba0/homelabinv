package dev.homelabinv.core.testing;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.PBEParameterSpec;

/**
 * Ed25519 update-signing keys made at test time (never committed, never read from disk), as PEM
 * text in the formats openssl writes.
 */
public final class TestSigningKeys {
  private TestSigningKeys() {}

  public static KeyPair ed25519() {
    try {
      return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String pem(String type, byte[] der) {
    return "-----BEGIN "
        + type
        + "-----\n"
        + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
        + "\n-----END "
        + type
        + "-----\n";
  }

  public static String privatePem(KeyPair kp) {
    return pem("PRIVATE KEY", kp.getPrivate().getEncoded());
  }

  public static String publicPem(KeyPair kp) {
    return pem("PUBLIC KEY", kp.getPublic().getEncoded());
  }

  /**
   * As {@code openssl pkey -aes256} writes it: PKCS#8 EncryptedPrivateKeyInfo with PBES2
   * (PBKDF2-HMAC-SHA256, AES-256-CBC). The JDK can read this but not write it, so the outer DER is
   * put together here.
   */
  public static String encryptedPrivatePem(KeyPair kp, char[] passphrase) throws Exception {
    String alg = "PBEWithHmacSHA256AndAES_256";
    byte[] salt = new byte[16];
    byte[] iv = new byte[16];
    SecureRandom rnd = new SecureRandom();
    rnd.nextBytes(salt);
    rnd.nextBytes(iv);
    Cipher c = Cipher.getInstance(alg);
    c.init(
        Cipher.ENCRYPT_MODE,
        SecretKeyFactory.getInstance(alg).generateSecret(new PBEKeySpec(passphrase)),
        new PBEParameterSpec(salt, 2048, new IvParameterSpec(iv)));
    byte[] ct = c.doFinal(kp.getPrivate().getEncoded());
    byte[] pbes2Params = c.getParameters().getEncoded();
    // id-PBES2 1.2.840.113549.1.5.13
    byte[] oid = {
      0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x05, 0x0d
    };
    byte[] algId = tlv(0x30, concat(oid, pbes2Params));
    byte[] info = tlv(0x30, concat(algId, tlv(0x04, ct)));
    return pem("ENCRYPTED PRIVATE KEY", info);
  }

  private static byte[] concat(byte[] a, byte[] b) {
    byte[] r = new byte[a.length + b.length];
    System.arraycopy(a, 0, r, 0, a.length);
    System.arraycopy(b, 0, r, a.length, b.length);
    return r;
  }

  private static byte[] tlv(int tag, byte[] value) {
    ByteArrayOutputStream o = new ByteArrayOutputStream();
    o.write(tag);
    int n = value.length;
    if (n < 0x80) {
      o.write(n);
    } else if (n < 0x100) {
      o.write(0x81);
      o.write(n);
    } else {
      o.write(0x82);
      o.write(n >> 8);
      o.write(n & 0xff);
    }
    o.writeBytes(value);
    return o.toByteArray();
  }
}
