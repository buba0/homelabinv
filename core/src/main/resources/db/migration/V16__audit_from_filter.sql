-- FILTERS.md 7.2 "New audit from filter": the expected items are a filter's result instead of a
-- location's contents. Expand-only: location audits are unchanged; a filter audit may have no
-- location (it is then not tied to a place: "Move it here" is not offered). Older builds read
-- audit_sessions with an inner join on locations, so they simply don't list filter audits;
-- schema.min_client_schema stays where it is.
--   name          the audit's title ("Lost track", "Overdue · status:broken")
--   filter_spec   the FilterSpec (FILTERS 8.1) the audit was started from, for reference
--   expected_ids  the matching item ids at the start (a snapshot: scanning an item changes its
--                 "last seen", so re-running a "Lost track" filter would drop items as they are
--                 scanned)
ALTER TABLE audit_sessions
  MODIFY COLUMN location_id BINARY(16) NULL,
  ADD COLUMN name VARCHAR(160) NULL,
  ADD COLUMN filter_spec JSON NULL,
  ADD COLUMN expected_ids JSON NULL;
