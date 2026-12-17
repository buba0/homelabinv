-- FILTERS.md 5.6 "last used" column of Manage Views: when each user last opened each view (from
-- the sidebar, the Views menu, a shortcut, a dashboard card, …). Per user, because built-in and
-- shared views are opened by many users. Expand-only: a new table that older builds never read;
-- this build works on a V16 database too (it skips recording and shows no dates), so
-- Schema.MIN_VERSION and schema.min_client_schema stay where they are.
CREATE TABLE user_view_usage (
  user_id BINARY(16) NOT NULL,
  view_id BINARY(16) NOT NULL,
  last_used_at DATETIME(6) NOT NULL,
  PRIMARY KEY (user_id, view_id),
  FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE,
  FOREIGN KEY (view_id) REFERENCES saved_views(id) ON DELETE CASCADE
);
