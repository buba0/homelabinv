-- FILTERS.md 8.4 / 8.5 (FIXES F-22): saved views grow into per-screen, shareable views with a
-- stored filter tree; per-user pins, shortcuts and screen preferences.
-- Expand-only. The existing table is extended, not replaced: 1.x clients keep reading `query`
-- (the filter as text) and `is_pinned`, so every save writes `query` as well as `spec`.
-- `spec` NULL means "parse `query`" (all views saved before V15, and views whose text a label
-- reassignment rewrote). User ids are app_users ids (BINARY(16)), as everywhere in this schema.

ALTER TABLE saved_views
  ADD COLUMN screen VARCHAR(32) NOT NULL DEFAULT 'items' AFTER user_id,
  ADD COLUMN spec JSON NULL AFTER query,
  ADD COLUMN shared BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN is_builtin BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN is_default_for_all BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN group_by VARCHAR(64) NULL,
  ADD COLUMN warn_when_not_empty BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN notify BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN colour VARCHAR(16) NULL,
  ADD KEY ix_views_screen (screen, user_id);

-- Views without an owner: shipped with the app (no creator) → built in, read-only (5.5);
-- made by an admin as "shared" → shared, owned by its creator. user_id stays NULL for those so
-- 1.x clients keep listing them.
UPDATE saved_views SET is_builtin = TRUE WHERE user_id IS NULL AND created_by IS NULL;
UPDATE saved_views SET shared = TRUE WHERE user_id IS NULL AND created_by IS NOT NULL;

-- 5.5 built-in views not shipped before (names unique among built-ins)
INSERT INTO saved_views (id, user_id, screen, name, query, is_pinned, is_builtin)
SELECT UUID_TO_BIN(v.id), NULL, 'items', v.name, v.q, FALSE, TRUE
  FROM (SELECT '0193c000-0000-7000-8000-000000000001' AS id, 'Warranty ending soon' AS name, 'warranty:next90d' AS q
        UNION ALL SELECT '0193c000-0000-7000-8000-000000000002', 'Out of warranty', 'warranty:expired'
        UNION ALL SELECT '0193c000-0000-7000-8000-000000000003', 'Checked out', 'out:yes'
        UNION ALL SELECT '0193c000-0000-7000-8000-000000000004', 'Overdue', 'due:<today'
        UNION ALL SELECT '0193c000-0000-7000-8000-000000000005', 'Broken or needs repair', 'cond:faulty OR status:in_repair'
        UNION ALL SELECT '0193c000-0000-7000-8000-000000000006', 'No location', 'no:location'
        UNION ALL SELECT '0193c000-0000-7000-8000-000000000007', 'Lost track', 'seen:>180d OR (seen:none added:>180d)'
        UNION ALL SELECT '0193c000-0000-7000-8000-000000000008', 'Recently added', 'added:last7d'
        UNION ALL SELECT '0193c000-0000-7000-8000-000000000009', 'Low stock', 'low:yes') v
 WHERE NOT EXISTS (SELECT 1 FROM saved_views s WHERE s.user_id IS NULL AND s.name = v.name);

-- Per user, per view: pinned in the sidebar, order, shortcut 1–9 (5.2, 5.3)
CREATE TABLE user_view_pins (
  user_id BINARY(16) NOT NULL,
  view_id BINARY(16) NOT NULL,
  position SMALLINT NOT NULL DEFAULT 0,
  shortcut TINYINT NULL,
  PRIMARY KEY (user_id, view_id),
  UNIQUE KEY uq_pin_shortcut (user_id, shortcut),
  FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE,
  FOREIGN KEY (view_id) REFERENCES saved_views(id) ON DELETE CASCADE
);

-- Per user, per screen: last filter/sort/columns, quick chips, own default view (2.4, 7.3)
CREATE TABLE user_screen_prefs (
  user_id BINARY(16) NOT NULL,
  screen VARCHAR(32) NOT NULL,
  default_view_id BINARY(16) NULL,
  last_state JSON NULL,
  quick_chips JSON NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (user_id, screen),
  FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE,
  FOREIGN KEY (default_view_id) REFERENCES saved_views(id) ON DELETE SET NULL
);

-- Today's pinned views stay pinned for everyone who already uses the app
INSERT INTO user_view_pins (user_id, view_id, position)
SELECT u.id, v.id, ROW_NUMBER() OVER (PARTITION BY u.id ORDER BY v.name)
  FROM app_users u
  JOIN saved_views v ON v.is_pinned AND v.deleted_at IS NULL
                    AND (v.user_id IS NULL OR v.user_id = u.id);
