-- FIXES F-01: the category decides which fields an item has. Expand-only (SPEC-UPDATE 6.2):
-- schema-3 clients keep working, so schema.min_client_schema stays where it is.
-- builtin_fields: {"serial_number": "required", "hostname": "hidden", ...}; a missing key means
-- "inherit from the parent", and "shown" at the top level. requires_serial stays the source of
-- truth for a required serial number, because older clients still write it.
ALTER TABLE custom_field_defs
  ADD COLUMN default_value JSON NULL,
  ADD COLUMN group_name VARCHAR(40) NULL,
  ADD COLUMN help_text VARCHAR(200) NULL,
  ADD COLUMN show_on_create BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE categories
  ADD COLUMN builtin_fields JSON NOT NULL DEFAULT (JSON_OBJECT());

UPDATE categories SET builtin_fields = JSON_OBJECT('serial_number', 'required')
  WHERE requires_serial = 1;
