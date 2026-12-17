package dev.homelabinv.core.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.password4j.Password;
import org.junit.jupiter.api.Test;

/**
 * SPEC 14.2: auth.users holds PHP password_hash() bcrypt hashes with the $2y$ prefix, cost 10.
 * password4j must verify them (jBCrypt would reject $2y$).
 */
class BcryptCompatTest {
  /** Made with: php -r 'echo password_hash("correct horse ąę", PASSWORD_DEFAULT);' (PHP 8.3). */
  private static final String PHP_HASH =
      "$2y$10$FoseCQfFPe1W.hmDA5oIAuwGJMFIbaJ5t9fD0Mr0rbFQrqOy2EQMC";

  @Test
  void verifiesPhp2yHash() {
    assertThat(Password.check("correct horse ąę", PHP_HASH).withBcrypt()).isTrue();
  }

  @Test
  void rejectsWrongPassword() {
    assertThat(Password.check("correct horse ae", PHP_HASH).withBcrypt()).isFalse();
    assertThat(Password.check("", PHP_HASH).withBcrypt()).isFalse();
  }
}
