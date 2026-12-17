-- Built-in logins (RELEASE-PREP 4.2, auth.mode = "builtin", the default for new installs).
-- Expand-only: nothing existing changes meaning, so schema.min_client_schema stays where it is.
-- (V17 is left to another change on a parallel branch; Flyway allows the gap.)
--
-- local_users holds the username and bcrypt hash of each built-in login. It is read through the
-- same code path as an external users table (auth.mode = "external-table"), so app_users keeps
-- the roles for both: app_users.auth_user_id = local_users.id for built-in logins.
-- Ids start at 10^12 so they can never meet an external table's ids in app_users.auth_user_id
-- (UNIQUE) when a database switches modes; auth_source says which kind a row belongs to, and
-- a login only matches rows of the configured mode.
CREATE TABLE local_users (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
  username VARCHAR(80) NOT NULL,
  password_hash VARCHAR(255) NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  UNIQUE KEY uq_local_users_username (username)
) AUTO_INCREMENT = 1000000000000;

-- 'external' for rows linked to an external users table (every row before this migration, and
-- rows older programs create), 'builtin' for local_users.
ALTER TABLE app_users
  ADD COLUMN auth_source VARCHAR(16) NOT NULL DEFAULT 'external' AFTER auth_user_id;
