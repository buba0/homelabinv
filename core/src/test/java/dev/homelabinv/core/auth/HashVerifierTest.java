package dev.homelabinv.core.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.password4j.Password;
import dev.homelabinv.core.auth.HashVerifier.Format;
import org.junit.jupiter.api.Test;

/** Every hash family from SPEC 14.2, with vectors made by other tools. */
class HashVerifierTest {
  // php -r 'echo password_hash("correct horse ąę", PASSWORD_DEFAULT);'
  static final String BCRYPT_2Y = "$2y$10$FoseCQfFPe1W.hmDA5oIAuwGJMFIbaJ5t9fD0Mr0rbFQrqOy2EQMC";
  // PHP 8.3 password_hash("pw-argon", PASSWORD_ARGON2ID) / ("pw-argon-i", PASSWORD_ARGON2I)
  static final String ARGON2ID =
      "$argon2id$v=19$m=65536,t=4,p=1$T2EwakY1ZFlCbzBlQm9QVA$ucwcADM0ap+pwkhAqv5e0psS7ys5fbRSY9DEHhtRB10";
  static final String ARGON2I =
      "$argon2i$v=19$m=65536,t=4,p=1$TWJQbHFyY3NDU1ZEVHNHTg$6lXg3iHXXEKP+A7KtEhmsoz1NnsGpj33jmt3KnvxtTk";
  // Python hashlib.pbkdf2_hmac / hashlib.scrypt, formatted as passlib / lambdaworks
  static final String PBKDF2 =
      "$pbkdf2-sha256$29000$MDEyMzQ1Njc4OWFiY2RlZg$JgKThdlnate0n6uxGup2PCPUhdgE.hNUksHzf3XDdvg";
  static final String SCRYPT_S0 =
      "$s0$e0801$MDEyMzQ1Njc4OWFiY2RlZg==$/lkE+lvLJIXKY8fg1nRLIwYETc648pFHV+q3cMiT/UE=";
  static final String SCRYPT_MCF =
      "$scrypt$ln=14,r=8,p=1$MDEyMzQ1Njc4OWFiY2RlZg$/lkE.lvLJIXKY8fg1nRLIwYETc648pFHV.q3cMiT/UE";

  @Test
  void bcryptAllPrefixes() {
    assertThat(HashVerifier.verify("correct horse ąę", BCRYPT_2Y)).isTrue();
    assertThat(HashVerifier.verify("correct horse", BCRYPT_2Y)).isFalse();
    String h2b = Password.hash("s3cret").withBcrypt().getResult();
    assertThat(h2b).startsWith("$2b$");
    assertThat(HashVerifier.verify("s3cret", h2b)).isTrue();
    String h2a = "$2a$" + h2b.substring(4);
    assertThat(HashVerifier.verify("s3cret", h2a)).isTrue();
  }

  @Test
  void argon2() {
    assertThat(HashVerifier.verify("pw-argon", ARGON2ID)).isTrue();
    assertThat(HashVerifier.verify("pw-argon-x", ARGON2ID)).isFalse();
    assertThat(HashVerifier.verify("pw-argon-i", ARGON2I)).isTrue();
  }

  @Test
  void pbkdf2AndScrypt() {
    assertThat(HashVerifier.verify("pw-pbkdf2", PBKDF2)).isTrue();
    assertThat(HashVerifier.verify("pw-pbkdf3", PBKDF2)).isFalse();
    assertThat(HashVerifier.verify("pw-scrypt", SCRYPT_S0)).isTrue();
    assertThat(HashVerifier.verify("pw-scrypt", SCRYPT_MCF)).isTrue();
    assertThat(HashVerifier.verify("pw-scrypx", SCRYPT_MCF)).isFalse();
  }

  @Test
  void neverComparesPlainTextOrUnknownFormats() {
    assertThat(HashVerifier.formatOf("hunter2")).isEqualTo(Format.UNSUPPORTED);
    assertThat(HashVerifier.verify("hunter2", "hunter2")).isFalse();
    assertThat(HashVerifier.verify("x", "$1$abc$def")).isFalse();
    assertThat(HashVerifier.verify("x", null)).isFalse();
    assertThat(HashVerifier.verify("x", "$2y$10$broken")).isFalse();
    assertThat(HashVerifier.verify("x", "$scrypt$ln=99,r=8,p=1$aa$bb")).isFalse();
  }

  @Test
  void bcryptLengthWarning() {
    assertThat(HashVerifier.exceedsBcryptLimit("a".repeat(72))).isFalse();
    assertThat(HashVerifier.exceedsBcryptLimit("ą".repeat(37))).isTrue(); // 74 bytes
  }
}
