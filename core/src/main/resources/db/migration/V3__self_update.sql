-- Phase 11, SPEC-UPDATE 5.4 and 6.1: agent update state, and the oldest client schema that may
-- still write. Expand-only: schema-2 clients keep working, so min_client_schema stays 2.
ALTER TABLE agents
  MODIFY COLUMN version VARCHAR(40) NULL,
  ADD COLUMN update_requested BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN update_state VARCHAR(40) NULL;

INSERT INTO settings (setting_key, value) VALUES ('schema.min_client_schema', CAST('2' AS JSON))
  ON DUPLICATE KEY UPDATE value = CAST('2' AS JSON);
