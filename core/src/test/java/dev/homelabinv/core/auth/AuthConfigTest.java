package dev.homelabinv.core.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.homelabinv.core.config.AppConfig;
import dev.homelabinv.core.error.ConfigException;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AuthConfigTest {
  @Test
  void builtinIsTheDefault() {
    AuthConfig c = AuthConfig.from(AppConfig.ofValues(Map.of("db.name", "inv")));
    assertThat(c.builtin()).isTrue();
    assertThat(c.qualifiedTable()).isEqualTo("`inv`.`local_users`");
    assertThat(c.colActive()).contains("active");
    assertThat(c.mode().source()).isEqualTo("builtin");
  }

  @Test
  void externalTableNamesComeFromConfig() {
    AuthConfig c =
        AuthConfig.from(
            AppConfig.ofValues(
                Map.of(
                    "auth.mode", "external-table",
                    "auth.db", "people",
                    "auth.table", "accounts",
                    "auth.col_username", "login",
                    "auth.col_hash", "pw_hash",
                    "auth.col_active", "enabled")));
    assertThat(c.builtin()).isFalse();
    assertThat(c.qualifiedTable()).isEqualTo("`people`.`accounts`");
    assertThat(c.colUsername()).isEqualTo("login");
    assertThat(c.colPasswordHash()).isEqualTo("pw_hash");
    assertThat(c.colId()).isEqualTo("id");
    assertThat(c.colActive()).contains("enabled");
    assertThat(c.mode().source()).isEqualTo("external");
    assertThat(AuthConfig.from(AppConfig.ofValues(c.toConfig()))).isEqualTo(c);
  }

  @Test
  void externalTableNeedsDbAndTableNoDefaults() {
    assertThatThrownBy(
            () -> AuthConfig.from(AppConfig.ofValues(Map.of("auth.mode", "external-table"))))
        .isInstanceOf(ConfigException.class)
        .hasMessageContaining("auth.db");
    assertThatThrownBy(() -> AuthConfig.from(AppConfig.ofValues(Map.of("auth.mode", "ldap"))))
        .isInstanceOf(ConfigException.class);
  }

  @Test
  void rejectsIdentifiersThatCouldInjectSql() {
    assertThatThrownBy(
            () ->
                AuthConfig.external(
                    "people`; DROP", "users", "username", "h", "id", Optional.empty()))
        .isInstanceOf(ConfigException.class);
    assertThatThrownBy(
            () ->
                AuthConfig.from(
                    AppConfig.ofValues(
                        Map.of(
                            "auth.mode", "external-table",
                            "auth.db", "people",
                            "auth.table", "users",
                            "auth.col_username", "user name"))))
        .isInstanceOf(ConfigException.class);
    assertThatThrownBy(
            () -> AuthConfig.external("a".repeat(65), "users", "id", "u", "h", Optional.empty()))
        .isInstanceOf(ConfigException.class);
  }
}
