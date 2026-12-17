package dev.homelabinv.core.config.secrets;

import java.util.Optional;

/**
 * Where passwords live (RELEASE-PREP 3.3): the OS keychain, or a mode-600 file when there is none.
 * Keys are config keys such as {@code db.password}; values never go to logs.
 */
public interface SecretStore {
  Optional<String> get(String key);

  /** Stores {@code value}; throws {@link SecretStoreException} if this store can't. */
  void put(String key, String value);

  void delete(String key);

  /** Short name shown to the user ("macOS Keychain", "file …"). */
  String describe();
}
