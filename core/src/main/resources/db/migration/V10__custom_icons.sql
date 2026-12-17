-- Your own icons for categories, shared by every device through the database. A category's
-- `icon` refers to one as "custom:<name>". Expand-only: older clients ignore the table and draw
-- their fallback icon for names they don't know.
CREATE TABLE custom_icons (
  id BINARY(16) PRIMARY KEY,
  name VARCHAR(30) NOT NULL,
  png MEDIUMBLOB NOT NULL,
  width SMALLINT NOT NULL,
  height SMALLINT NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  created_by BINARY(16) NULL,
  updated_by BINARY(16) NULL,
  version INT NOT NULL DEFAULT 0,
  UNIQUE KEY uq_custom_icon_name (name),
  CONSTRAINT custom_icon_name_fmt CHECK (REGEXP_LIKE(name, '^[a-z0-9][a-z0-9_-]{0,29}$', 'c'))
);
