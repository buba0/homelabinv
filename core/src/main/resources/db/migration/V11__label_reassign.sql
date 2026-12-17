-- LABEL-REASSIGN.md 7.1 / 7.2: label state, code history, reassignments, pool returns, note
-- mentions. Expand-only: older programs keep working (they just don't write the new tables).

-- Label state on items (2.3)
ALTER TABLE items
  ADD label_state ENUM('none','printed','outdated') NOT NULL DEFAULT 'none',
  ADD label_template_id BINARY(16) NULL,
  ADD label_printed_at DATETIME(6) NULL,
  ADD CONSTRAINT fk_items_label_tpl FOREIGN KEY (label_template_id)
      REFERENCES label_templates(id) ON DELETE SET NULL;

-- Every owner a code ever had. No FK to items: history must outlive a purged item.
CREATE TABLE asset_tag_history (
  id BINARY(16) PRIMARY KEY,
  asset_tag VARCHAR(20) NOT NULL,
  item_id BINARY(16) NOT NULL,
  item_name VARCHAR(120) NOT NULL,
  assigned_at DATETIME(6) NOT NULL,
  unassigned_at DATETIME(6) NULL,
  how_assigned ENUM('created','claimed','reassigned','swapped','claimed_existing',
                    'adopted','reused','new_code','migration') NOT NULL,
  how_unassigned ENUM('reassigned','swapped','claimed_existing','undone') NULL,
  reassignment_id BINARY(16) NULL,
  open_tag VARCHAR(20) GENERATED ALWAYS AS (IF(unassigned_at IS NULL, asset_tag, NULL)) STORED,
  UNIQUE KEY uq_open_tag (open_tag),
  KEY ix_tag_time (asset_tag, assigned_at),
  KEY ix_item (item_id)
);

-- One row per reassignment (what was asked and done)
CREATE TABLE tag_reassignments (
  id BINARY(16) PRIMARY KEY,
  mode ENUM('move','swap','claim_existing','adopt','reuse') NOT NULL,
  code VARCHAR(20) NOT NULL,
  from_item_id BINARY(16) NULL,
  from_item_new_code VARCHAR(20) NULL,
  to_item_id BINARY(16) NOT NULL,
  to_item_old_code VARCHAR(20) NULL,
  to_item_old_code_fate ENUM('retired','pool','swapped') NULL,
  to_item_was_new BOOLEAN NOT NULL DEFAULT FALSE,
  reason VARCHAR(200) NULL,
  actor_id BINARY(16) NULL,
  source ENUM('desktop','cli','agent','import','system') NOT NULL,
  host VARCHAR(80) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  undone_at DATETIME(6) NULL,
  undone_by BINARY(16) NULL,
  before_state JSON NOT NULL,
  KEY ix_code (code), KEY ix_from (from_item_id), KEY ix_to (to_item_id)
);

-- Blank-tag pool: room for returned and retired stickers
ALTER TABLE tag_pool
  MODIFY batch_id BINARY(16) NULL,
  ADD template_id BINARY(16) NULL,
  ADD returned_from_item_id BINARY(16) NULL,
  ADD returned_at DATETIME(6) NULL,
  ADD voided_at DATETIME(6) NULL,
  ADD voided_reason ENUM('damaged','lost','retired','other') NULL;

-- Note mentions by item, not by code text (6.1); filled by V12
CREATE TABLE note_mentions (
  note_id BINARY(16) NOT NULL,
  item_id BINARY(16) NOT NULL,
  code_at_save VARCHAR(20) NOT NULL,
  PRIMARY KEY (note_id, item_id, code_at_save),
  KEY ix_item (item_id),
  FOREIGN KEY (note_id) REFERENCES notes(id) ON DELETE CASCADE
);

-- 7.2 step 1: one open history row per existing item (soft-deleted included)
INSERT INTO asset_tag_history (id, asset_tag, item_id, item_name, assigned_at, how_assigned)
  SELECT UUID_TO_BIN(UUID()), asset_tag, id, LEFT(name, 120), created_at, 'migration' FROM items;

-- 7.2 step 2: label state from finished print jobs (newest job wins)
UPDATE items i
  JOIN (
    SELECT t.item_id, j.template_id, j.finished_at,
           ROW_NUMBER() OVER (PARTITION BY t.item_id ORDER BY j.finished_at DESC, j.id) AS rn
      FROM label_jobs j,
           JSON_TABLE(j.target_ids, '$[*]' COLUMNS (v VARCHAR(64) PATH '$')) jt,
           LATERAL (SELECT IF(IS_UUID(jt.v), UUID_TO_BIN(jt.v), NULL) AS item_id) t
     WHERE j.status = 'printed' AND j.finished_at IS NOT NULL AND t.item_id IS NOT NULL
  ) p ON p.item_id = i.id AND p.rn = 1
   SET i.label_state = 'printed', i.label_template_id = p.template_id,
       i.label_printed_at = p.finished_at;

-- 7.2 step 4: pool templates from the job that printed each tag, where it can be found
UPDATE tag_pool tp
  JOIN (
    SELECT jt.v AS tag, j.template_id,
           ROW_NUMBER() OVER (PARTITION BY jt.v ORDER BY j.created_at DESC, j.id) AS rn
      FROM label_jobs j,
           JSON_TABLE(j.target_ids, '$[*]' COLUMNS (v VARCHAR(64) PATH '$')) jt
     WHERE NOT IS_UUID(jt.v)
  ) p ON p.tag = tp.asset_tag AND p.rn = 1
   SET tp.template_id = p.template_id;

-- Readable seeded view (2.3); the label: filter is handled by the search service
INSERT INTO saved_views (id, user_id, name, query, is_pinned)
  SELECT UUID_TO_BIN(UUID()), NULL, 'Needs a label', 'label:needed', FALSE
   WHERE NOT EXISTS (SELECT 1 FROM saved_views WHERE user_id IS NULL AND name = 'Needs a label');
