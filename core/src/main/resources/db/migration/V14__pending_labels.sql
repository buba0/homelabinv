-- PENDING-LABELS.md 8.1 / 8.4 (FIXES F-21): pre-printed labels as their own records.
-- Expand-only. Older clients keep writing tag_pool's flags (claimed_item_id, voided,
-- voided_reason, printed_at); `state` is a STORED generated column computed from those flags, so
-- it can never disagree with them, whoever wrote the row (DECISIONS.md 2026-12-12).
-- Translated to this schema: codes are `asset_tag`, actors are app_users ids (BINARY(16)),
-- times are DATETIME(6) UTC, and every prefix shares the one `sequences` row (SPEC 6.1).

CREATE TABLE tag_batches (
  id BINARY(16) PRIMARY KEY,
  prefix VARCHAR(8) NOT NULL,
  first_tag VARCHAR(20) NOT NULL,
  last_tag VARCHAR(20) NOT NULL,
  label_count SMALLINT UNSIGNED NOT NULL,
  copies TINYINT UNSIGNED NOT NULL DEFAULT 1,
  printer_id BINARY(16) NULL,
  template_id BINARY(16) NULL,
  draft JSON NULL,
  note VARCHAR(255) NULL,
  created_by BINARY(16) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  cancelled_at DATETIME(6) NULL,
  KEY ix_batch_created (created_at),
  FOREIGN KEY (printer_id) REFERENCES printers(id) ON DELETE SET NULL,
  FOREIGN KEY (template_id) REFERENCES label_templates(id) ON DELETE SET NULL
);

-- One batch row per existing batch (8.4: "migrated"). No FK from tag_pool.batch_id: a 1.x client
-- generating blank tags inserts pool rows with a batch id it never writes to tag_batches.
INSERT INTO tag_batches (id, prefix, first_tag, last_tag, label_count, note, created_at)
SELECT batch_id,
       SUBSTRING_INDEX(MIN(asset_tag), '-', 1),
       MIN(asset_tag), MAX(asset_tag), COUNT(*), 'migrated',
       COALESCE(MIN(printed_at), MIN(claimed_at), UTC_TIMESTAMP(6))
  FROM tag_pool
 WHERE batch_id IS NOT NULL
 GROUP BY batch_id;

ALTER TABLE tag_pool
  MODIFY voided_reason ENUM('damaged','lost','retired','other','misprinted') NULL,
  ADD COLUMN state VARCHAR(10) GENERATED ALWAYS AS (
    CASE
      WHEN claimed_item_id IS NOT NULL THEN 'filled'
      WHEN voided AND voided_reason = 'retired' THEN 'retired'
      WHEN voided THEN 'voided'
      WHEN printed_at IS NOT NULL THEN 'pending'
      ELSE 'reserved'
    END) STORED AFTER asset_tag,
  ADD COLUMN draft JSON NULL,
  ADD COLUMN draft_location_id BINARY(16) NULL,
  ADD COLUMN draft_updated_at DATETIME(6) NULL,
  ADD COLUMN draft_updated_by BINARY(16) NULL,
  ADD COLUMN printer_id BINARY(16) NULL,
  ADD COLUMN last_printed_at DATETIME(6) NULL,
  ADD COLUMN print_count SMALLINT UNSIGNED NOT NULL DEFAULT 0,
  ADD COLUMN filled_by BINARY(16) NULL,
  ADD COLUMN voided_note VARCHAR(255) NULL,
  ADD COLUMN created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  ADD KEY ix_pool_state (state, asset_tag),
  ADD KEY ix_pool_batch (batch_id),
  ADD KEY ix_pool_draft_loc (draft_location_id),
  ADD CONSTRAINT fk_pool_draft_loc FOREIGN KEY (draft_location_id)
    REFERENCES locations(id) ON DELETE SET NULL,
  ADD CONSTRAINT fk_pool_printer FOREIGN KEY (printer_id)
    REFERENCES printers(id) ON DELETE SET NULL,
  ADD CONSTRAINT fk_pool_template FOREIGN KEY (template_id)
    REFERENCES label_templates(id) ON DELETE SET NULL;

UPDATE tag_pool SET print_count = 1, last_printed_at = printed_at WHERE printed_at IS NOT NULL;
UPDATE tag_pool p JOIN tag_batches b ON b.id = p.batch_id SET p.created_at = b.created_at;

-- The label's own history (4.2 "Filled and voided", 8.1)
CREATE TABLE tag_pool_events (
  id BINARY(16) PRIMARY KEY,
  asset_tag VARCHAR(20) NOT NULL,
  from_state VARCHAR(10) NULL,
  to_state VARCHAR(10) NOT NULL,
  reason VARCHAR(40) NOT NULL,
  item_id BINARY(16) NULL,
  detail JSON NULL,
  actor_id BINARY(16) NULL,
  occurred_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  KEY ix_tpe_tag (asset_tag, occurred_at),
  KEY ix_tpe_time (occurred_at)
);

INSERT INTO tag_pool_events (id, asset_tag, from_state, to_state, reason, item_id, occurred_at)
SELECT UUID_TO_BIN(UUID()), asset_tag, NULL, state, 'migration', claimed_item_id,
       COALESCE(claimed_at, voided_at, printed_at, created_at)
  FROM tag_pool;

-- Draft photos live on the label until it is filled (8.1)
ALTER TABLE attachments
  MODIFY owner_type ENUM('item','location','purchase','note','maintenance_log','model',
                         'pending_label') NOT NULL;
