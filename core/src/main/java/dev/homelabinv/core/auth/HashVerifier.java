package dev.homelabinv.core.auth;

import com.password4j.Argon2Function;
import com.password4j.BcryptFunction;
import com.password4j.ScryptFunction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Verifies a password against a stored hash, picking the algorithm from the prefix (SPEC 14.2).
 * Never compares plain text, never rehashes, never writes back.
 */
public final class HashVerifier {
  private static final Logger log = LoggerFactory.getLogger(HashVerifier.class);

  /** Hash families this verifier understands. */
  public enum Format {
    BCRYPT,
    ARGON2,
    PBKDF2_SHA256,
    SCRYPT_S0,
    SCRYPT_MCF,
    UNSUPPORTED
  }

  private HashVerifier() {}

  public static Format formatOf(String hash) {
    if (hash == null) {
      return Format.UNSUPPORTED;
    }
    if (hash.startsWith("$2a$") || hash.startsWith("$2b$") || hash.startsWith("$2y$")) {
      return Format.BCRYPT;
    }
    if (hash.startsWith("$argon2id$") || hash.startsWith("$argon2i$")) {
      return Format.ARGON2;
    }
    if (hash.startsWith("$pbkdf2-sha256$")) {
      return Format.PBKDF2_SHA256;
    }
    if (hash.startsWith("$s0$")) {
      return Format.SCRYPT_S0;
    }
    if (hash.startsWith("$scrypt$")) {
      return Format.SCRYPT_MCF;
    }
    return Format.UNSUPPORTED;
  }

  /** True only when {@code password} matches {@code hash}. Unknown formats return false. */
  public static boolean verify(String password, String hash) {
    Format f = formatOf(hash);
    try {
      return switch (f) {
        // getInstanceFromHash: use the cost parameters stored in the hash, not psw4j defaults
        case BCRYPT -> BcryptFunction.getInstanceFromHash(hash).check(password, hash);
        case ARGON2 -> Argon2Function.getInstanceFromHash(hash).check(password, hash);
        case SCRYPT_S0 -> scryptS0(password, hash);
        case PBKDF2_SHA256 -> pbkdf2Sha256(password, hash);
        case SCRYPT_MCF -> scryptMcf(password, hash);
        case UNSUPPORTED -> {
          log.warn("unsupported hash format");
          yield false;
        }
      };
    } catch (RuntimeException | GeneralSecurityException e) {
      log.warn("hash check failed for format {}: {}", f, e.getClass().getSimpleName());
      return false;
    }
  }

  /** bcrypt ignores bytes after the 72nd (SPEC 14.2: warn in the login dialog). */
  public static boolean exceedsBcryptLimit(String password) {
    return password != null && password.getBytes(StandardCharsets.UTF_8).length > 72;
  }

  /** passlib format: {@code $pbkdf2-sha256$<rounds>$<salt ab64>$<hash ab64>}. */
  private static boolean pbkdf2Sha256(String password, String hash)
      throws GeneralSecurityException {
    String[] p = hash.split("\\$");
    if (p.length != 5) {
      return false;
    }
    int rounds = Integer.parseInt(p[2]);
    byte[] salt = ab64(p[3]);
    byte[] expected = ab64(p[4]);
    SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
    byte[] actual =
        f.generateSecret(new PBEKeySpec(password.toCharArray(), salt, rounds, expected.length * 8))
            .getEncoded();
    return MessageDigest.isEqual(expected, actual);
  }

  /**
   * lambdaworks format: {@code $s0$<hex: log2N<<16 | r<<8 | p>$<salt b64>$<hash b64>}. Parsed here
   * because password4j 1.8.4 rejects hashes made by other libraries.
   */
  private static boolean scryptS0(String password, String hash) throws GeneralSecurityException {
    String[] p = hash.split("\\$");
    if (p.length != 5) {
      return false;
    }
    long params = Long.parseLong(p[2], 16);
    int ln = (int) (params >> 16 & 0xffff);
    int r = (int) (params >> 8 & 0xff);
    int par = (int) (params & 0xff);
    return scrypt(
        password, ln, r, par, Base64.getDecoder().decode(p[3]), Base64.getDecoder().decode(p[4]));
  }

  private static boolean scrypt(
      String password, int ln, int r, int par, byte[] salt, byte[] expected)
      throws GeneralSecurityException {
    if (ln < 1 || ln > 24 || r < 1 || par < 1 || expected.length < 16) {
      return false;
    }
    ScryptFunction fn = ScryptFunction.getInstance(1 << ln, r, par, expected.length);
    byte[] actual = fn.scrypt(password.getBytes(StandardCharsets.UTF_8), salt, expected.length);
    return MessageDigest.isEqual(expected, actual);
  }

  /** passlib format: {@code $scrypt$ln=<log2 N>,r=<r>,p=<p>$<salt ab64>$<hash ab64>}. */
  private static boolean scryptMcf(String password, String hash) throws GeneralSecurityException {
    String[] p = hash.split("\\$");
    if (p.length != 5) {
      return false;
    }
    int ln = 0;
    int r = 0;
    int par = 0;
    for (String kv : p[2].split(",")) {
      String[] e = kv.split("=", 2);
      int v = Integer.parseInt(e[1]);
      switch (e[0]) {
        case "ln" -> ln = v;
        case "r" -> r = v;
        case "p" -> par = v;
        default -> {
          return false;
        }
      }
    }
    return scrypt(password, ln, r, par, ab64(p[3]), ab64(p[4]));
  }

  /** passlib "adapted base64": '.' instead of '+', no padding. */
  static byte[] ab64(String s) {
    String std = s.replace('.', '+');
    int pad = (4 - std.length() % 4) % 4;
    return Base64.getDecoder().decode(std + "=".repeat(pad));
  }
}
